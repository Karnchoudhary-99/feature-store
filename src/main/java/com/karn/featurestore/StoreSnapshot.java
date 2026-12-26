package com.karn.featurestore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Persistence for the whole store: a snapshot is one flat JSON object
 * per line (the same shape batch ingestion already speaks), so it is
 * diffable, greppable, and streamable, and needs no runtime
 * dependency to read or write.
 *
 * <pre>
 * {"kind":"header","format":"feature-store-snapshot","version":1}
 * {"kind":"feature","name":"plan","type":"CATEGORICAL","default":"free","ttl":null}
 * {"kind":"feature","name":"score","type":"NUMERIC","default":0,"ttl":null,"min":0,"max":1}
 * {"kind":"feature","name":"tier","type":"CATEGORICAL","default":"free","ttl":null,"allowed":"free\npro"}
 * {"kind":"derived","name":"avg_txn_value","type":"NUMERIC","default":0,"ttl":null,"inputs":"spend_7d,txn_count_7d"}
 * {"kind":"view","name":"churn","version":1,"features":"plan,is_active","description":"…"}
 * {"kind":"value","entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-11T00:00:00Z"}
 * {"kind":"deprecation","feature":"txn_count_7d","reason":"superseded","replacement":"txn_count_28d","deprecated_at":"2026-12-20T00:00:00Z"}
 * {"kind":"audit","sequence":1,"action":"FEATURE_REGISTERED","subject":"plan","detail":"type=CATEGORICAL default=free ttl=none"}
 * {"kind":"end","features":1,"derived":1,"views":1,"values":1,"entities":1,"deprecated":1,"audit":1}
 * </pre>
 *
 * <p>Definitions are written in registration order (a derived
 * feature's inputs are therefore always defined before it), views in
 * publication order, and values sorted by entity, feature, and event
 * time — capturing the same store twice produces byte-identical
 * output. The closing line carries the counts, so truncation is
 * detected on load rather than restoring half a store.
 *
 * <p>One thing a snapshot deliberately does not carry: a derived
 * feature's {@link Transformation} is code (often a lambda), and code
 * does not serialize. The snapshot records the derived definition and
 * its inputs; restoring asks the caller to supply the transformations
 * again by name, and refuses — naming what is missing — rather than
 * inventing a computation or silently dropping the feature.
 *
 * <p>The audit log rides along as {@code audit} lines after the
 * deprecations, restored verbatim (replaying the snapshot writes no
 * fresh events), so sequences continue across a save/restore
 * instead of restarting at 1 and colliding with history. A snapshot
 * taken before audit lines existed — or of a store where nothing
 * has happened yet — has none and loads with an empty log, exactly
 * like deprecations and constraints before it.
 *
 * <p>Declared value constraints ride along as optional
 * {@code min}/{@code max} (numeric) or {@code allowed} (categorical,
 * newline-joined — the format stays flat) fields, written only when
 * a feature declares them, so snapshots taken before constraints
 * existed load unchanged and unconstrained features keep their exact
 * old shape.
 */
public final class StoreSnapshot {

    static final String FORMAT = "feature-store-snapshot";
    static final int VERSION = 1;

    private StoreSnapshot() {
    }

    /**
     * Counts of what {@code store} holds, as a snapshot records them.
     * Taken under the store's read lock, so the counts describe one
     * instant even while other threads ingest.
     */
    public static SnapshotStats stats(FeatureStore store) {
        Objects.requireNonNull(store, "store");
        return store.inReadLock(() -> statsLocked(store));
    }

    private static SnapshotStats statsLocked(FeatureStore store) {
        int views = 0;
        for (String viewName : store.viewNames()) {
            views += store.views(viewName).size();
        }
        int values = 0;
        for (Map<String, NavigableMap<Instant, Object>> byFeature
                : store.historyByEntity().values()) {
            for (NavigableMap<Instant, Object> history : byFeature.values()) {
                values += history.size();
            }
        }
        int derived = store.derivedNames().size();
        return new SnapshotStats(
                store.featureNames().size() - derived,
                derived,
                views,
                values,
                store.entityIds().size());
    }

    /**
     * Captures the whole store as snapshot text (see class docs).
     * The whole capture runs under the store's read lock: definitions,
     * history, deprecations, audit log and the closing counts all
     * describe the same instant, so a snapshot taken mid-ingestion is
     * still a store that could have existed — never definitions from
     * before a registration with values from after it. Writers wait
     * for the capture; readers do not.
     */
    public static String capture(FeatureStore store) {
        Objects.requireNonNull(store, "store");
        return store.inReadLock(() -> captureLocked(store));
    }

    private static String captureLocked(FeatureStore store) {
        List<String> lines = new ArrayList<>();
        lines.add(Json.object(
                Json.field("kind", Json.string("header")),
                Json.field("format", Json.string(FORMAT)),
                Json.field("version", Integer.toString(VERSION))));

        for (String name : store.featureNames()) {
            FeatureDef def = store.definition(name).orElseThrow();
            List<String> fields = new ArrayList<>(List.of(
                    Json.field("kind", Json.string(store.isDerived(name) ? "derived" : "feature")),
                    Json.field("name", Json.string(def.name())),
                    Json.field("type", Json.string(def.type().name())),
                    Json.field("default", Json.value(def.defaultValue())),
                    Json.field("ttl", ttl(def))));
            fields.addAll(constraintFields(def));
            if (store.isDerived(name)) {
                DerivedFeature derived = store.derivedFeature(name).orElseThrow();
                fields.add(Json.field("inputs",
                        Json.string(String.join(",", derived.inputs()))));
            }
            lines.add(Json.object(fields.toArray(new String[0])));
        }

        for (String viewName : store.viewNames()) {
            for (FeatureView view : store.views(viewName)) {
                lines.add(Json.object(
                        Json.field("kind", Json.string("view")),
                        Json.field("name", Json.string(view.name())),
                        Json.field("version", Integer.toString(view.version())),
                        Json.field("features", Json.string(String.join(",", view.features()))),
                        Json.field("description", Json.string(view.description()))));
            }
        }

        Map<String, Map<String, NavigableMap<Instant, Object>>> history = store.historyByEntity();
        List<String> entityIds = new ArrayList<>(history.keySet());
        entityIds.sort(null);
        for (String entityId : entityIds) {
            List<String> featureNames = new ArrayList<>(history.get(entityId).keySet());
            featureNames.sort(null);
            for (String featureName : featureNames) {
                for (Map.Entry<Instant, Object> entry
                        : history.get(entityId).get(featureName).entrySet()) {
                    lines.add(Json.object(
                            Json.field("kind", Json.string("value")),
                            Json.field("entity_id", Json.string(entityId)),
                            Json.field("feature", Json.string(featureName)),
                            Json.field("value", Json.value(entry.getValue())),
                            Json.field("event_time", Json.string(entry.getKey().toString()))));
                }
            }
        }

        for (FeatureDeprecation deprecation : store.deprecatedFeatures()) {
            lines.add(Json.object(
                    Json.field("kind", Json.string("deprecation")),
                    Json.field("feature", Json.string(deprecation.feature())),
                    Json.field("reason", Json.string(deprecation.reason())),
                    Json.field("replacement", deprecation.replacement() == null
                            ? "null" : Json.string(deprecation.replacement())),
                    Json.field("deprecated_at",
                            Json.string(deprecation.deprecatedAt().toString()))));
        }

        for (AuditEvent event : store.auditLog()) {
            lines.add(Json.object(
                    Json.field("kind", Json.string("audit")),
                    Json.field("sequence", Long.toString(event.sequence())),
                    Json.field("action", Json.string(event.action().name())),
                    Json.field("subject", event.subject() == null
                            ? "null" : Json.string(event.subject())),
                    Json.field("detail", Json.string(event.detail()))));
        }

        SnapshotStats stats = stats(store);
        List<String> endFields = new ArrayList<>(List.of(
                Json.field("kind", Json.string("end")),
                Json.field("features", Integer.toString(stats.features())),
                Json.field("derived", Integer.toString(stats.derived())),
                Json.field("views", Integer.toString(stats.views())),
                Json.field("values", Integer.toString(stats.values())),
                Json.field("entities", Integer.toString(stats.entities()))));
        if (!store.deprecatedFeatures().isEmpty()) {
            endFields.add(Json.field("deprecated",
                    Integer.toString(store.deprecatedFeatures().size())));
        }
        if (!store.auditLog().isEmpty()) {
            endFields.add(Json.field("audit",
                    Integer.toString(store.auditLog().size())));
        }
        lines.add(Json.object(endFields.toArray(new String[0])));
        return String.join("\n", lines) + "\n";
    }

    /**
     * Restores a store from snapshot text. All-or-nothing: the new
     * store is built on the side and only returned whole, so a corrupt
     * snapshot never leaves a half-restored store behind. Every
     * rejection names its 1-based line number.
     *
     * @param transformations the computation for each derived feature
     *                        in the snapshot, by name — code does not
     *                        serialize, so the caller supplies it again.
     *                        A missing one, or one the snapshot does not
     *                        declare (a typo, most likely), is refused.
     */
    public static FeatureStore restore(String snapshot, Map<String, Transformation> transformations) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(transformations, "transformations");
        FeatureStore store = new FeatureStore();
        // Replay under the write lock: the audit-suppression flag and
        // the half-built state are never visible to another thread,
        // and the store is only handed out whole.
        store.runInWriteLock(() -> restoreInto(store, snapshot, transformations));
        return store;
    }

    private static void restoreInto(
            FeatureStore store, String snapshot, Map<String, Transformation> transformations) {
        // Replaying the snapshot is not new history: the original
        // audit log is carried in the file and restored verbatim.
        store.suppressAuditRecording(true);
        List<AuditEvent> auditEvents = new ArrayList<>();
        Set<String> seenValues = new HashSet<>();
        Set<String> derivedInSnapshot = new TreeSet<>();
        int phase = 0; // 0 header, 1 definitions, 2 views, 3 values,
        // 4 deprecations, 5 audit, 6 end
        boolean ended = false;
        String[] lines = snapshot.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i].strip();
            if (line.isEmpty()) {
                continue;
            }
            if (ended) {
                throw corrupt(lineNo, "content after the closing 'end' line");
            }
            Map<String, Object> row;
            try {
                row = JsonLine.parseObject(line);
            } catch (IllegalArgumentException e) {
                throw corrupt(lineNo, e.getMessage());
            }
            String kind = stringField(row, "kind", lineNo);
            try {
                switch (kind) {
                    case "header" -> {
                        requirePhase(phase, 0, kind, lineNo);
                        phase = 1;
                        requireKeys(row, lineNo, "kind", "format", "version");
                        String format = stringField(row, "format", lineNo);
                        if (!FORMAT.equals(format)) {
                            throw corrupt(lineNo, "not a " + FORMAT + " (format is '" + format + "')");
                        }
                        int version = intField(row, "version", lineNo);
                        if (version != VERSION) {
                            throw corrupt(lineNo, "unsupported snapshot version " + version
                                    + "; this build reads version " + VERSION);
                        }
                    }
                    case "feature", "derived" -> {
                        requirePhase(phase, 1, kind, lineNo);
                        FeatureDef def = definition(row, kind.equals("derived"), lineNo);
                        if (kind.equals("feature")) {
                            store.register(def);
                        } else {
                            Transformation transformation = transformations.get(def.name());
                            if (transformation == null) {
                                throw corrupt(lineNo, "derived feature '" + def.name()
                                        + "' needs its transformation supplied by name on"
                                        + " restore; transformations are code and are not"
                                        + " stored in the snapshot");
                            }
                            derivedInSnapshot.add(def.name());
                            store.registerDerived(new DerivedFeature(def,
                                    nameList(row, "inputs", lineNo), transformation));
                        }
                    }
                    case "view" -> {
                        if (phase < 1 || phase > 2) {
                            throw corrupt(lineNo, "'view' line out of order; views follow"
                                    + " definitions and precede values");
                        }
                        phase = 2;
                        requireKeys(row, lineNo,
                                "kind", "name", "version", "features", "description");
                        store.registerView(new FeatureView(
                                stringField(row, "name", lineNo),
                                intField(row, "version", lineNo),
                                nameList(row, "features", lineNo),
                                stringField(row, "description", lineNo)));
                    }
                    case "value" -> {
                        if (phase < 1 || phase > 3) {
                            throw corrupt(lineNo, "'value' line out of order; values follow"
                                    + " definitions and views");
                        }
                        phase = 3;
                        requireKeys(row, lineNo,
                                "kind", "entity_id", "feature", "value", "event_time");
                        String entityId = stringField(row, "entity_id", lineNo);
                        String feature = stringField(row, "feature", lineNo);
                        Instant eventTime = instantField(row, "event_time", lineNo);
                        if (!seenValues.add(entityId + "\0" + feature + "\0" + eventTime)) {
                            throw corrupt(lineNo, "duplicate value for entity '" + entityId
                                    + "', feature '" + feature + "' at " + eventTime
                                    + "; a snapshot holds one value per instant");
                        }
                        store.ingest(entityId, feature, row.get("value"), eventTime);
                    }
                    case "deprecation" -> {
                        if (phase < 1 || phase > 4) {
                            throw corrupt(lineNo, "'deprecation' line out of order;"
                                    + " deprecations follow definitions, views and values");
                        }
                        phase = 4;
                        requireKeys(row, lineNo, "kind", "feature", "reason",
                                "replacement", "deprecated_at");
                        Object replacement = row.get("replacement");
                        if (replacement != null && !(replacement instanceof String)) {
                            throw corrupt(lineNo, "field 'replacement' must be a string"
                                    + " or null, got " + replacement);
                        }
                        store.deprecate(new FeatureDeprecation(
                                stringField(row, "feature", lineNo),
                                stringField(row, "reason", lineNo),
                                (String) replacement,
                                instantField(row, "deprecated_at", lineNo)));
                    }
                    case "audit" -> {
                        if (phase < 1 || phase > 5) {
                            throw corrupt(lineNo, "'audit' line out of order;"
                                    + " audit lines follow definitions, views,"
                                    + " values and deprecations");
                        }
                        phase = 5;
                        requireKeys(row, lineNo,
                                "kind", "sequence", "action", "subject", "detail");
                        Object subject = row.get("subject");
                        if (subject != null && !(subject instanceof String)) {
                            throw corrupt(lineNo, "field 'subject' must be a string"
                                    + " or null, got " + subject);
                        }
                        AuditAction action;
                        try {
                            action = AuditAction.valueOf(stringField(row, "action", lineNo));
                        } catch (IllegalArgumentException e) {
                            throw corrupt(lineNo, "unknown audit action '"
                                    + row.get("action") + "'");
                        }
                        auditEvents.add(new AuditEvent(
                                intField(row, "sequence", lineNo), action,
                                (String) subject, stringField(row, "detail", lineNo)));
                    }
                    case "end" -> {
                        if (phase < 1) {
                            throw corrupt(lineNo, "'end' line before the header");
                        }
                        phase = 6;
                        ended = true;
                        requireKeysWithOptional(row, lineNo,
                                Set.of("kind", "features", "derived",
                                        "views", "values", "entities"),
                                Set.of("deprecated", "audit"));
                        SnapshotStats declared = new SnapshotStats(
                                intField(row, "features", lineNo),
                                intField(row, "derived", lineNo),
                                intField(row, "views", lineNo),
                                intField(row, "values", lineNo),
                                intField(row, "entities", lineNo));
                        int declaredDeprecated = row.containsKey("deprecated")
                                ? intField(row, "deprecated", lineNo) : 0;
                        if (declaredDeprecated != store.deprecatedFeatures().size()) {
                            throw corrupt(lineNo, "closing deprecated count "
                                    + declaredDeprecated + " does not match the "
                                    + store.deprecatedFeatures().size()
                                    + " deprecation line(s) in the snapshot body"
                                    + "; the file is truncated or was edited");
                        }
                        int declaredAudit = row.containsKey("audit")
                                ? intField(row, "audit", lineNo) : 0;
                        if (declaredAudit != auditEvents.size()) {
                            throw corrupt(lineNo, "closing audit count "
                                    + declaredAudit + " does not match the "
                                    + auditEvents.size()
                                    + " audit line(s) in the snapshot body"
                                    + "; the file is truncated or was edited");
                        }
                        SnapshotStats actual = stats(store);
                        if (!declared.equals(actual)) {
                            throw corrupt(lineNo, "closing counts " + declared
                                    + " do not match the snapshot body " + actual
                                    + "; the file is truncated or was edited");
                        }
                    }
                    default -> throw corrupt(lineNo, "unknown line kind '" + kind + "'");
                }
            } catch (IllegalArgumentException | IllegalStateException e) {
                if (e.getMessage() != null && e.getMessage().startsWith("snapshot line ")) {
                    throw e;
                }
                throw corrupt(lineNo, e.getMessage());
            }
        }
        if (phase == 0) {
            throw new IllegalArgumentException("snapshot is empty; expected a header line");
        }
        if (!ended) {
            throw new IllegalArgumentException(
                    "snapshot has no closing 'end' line; it is truncated");
        }
        try {
            store.restoreAuditLog(auditEvents);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("snapshot audit log: " + e.getMessage());
        }
        store.suppressAuditRecording(false);
        Set<String> extra = new TreeSet<>(transformations.keySet());
        extra.removeAll(derivedInSnapshot);
        if (!extra.isEmpty()) {
            throw new IllegalArgumentException("transformations supplied for " + extra
                    + " but the snapshot declares no such derived feature");
        }
    }

    /** Restores a snapshot that declares no derived features. */
    public static FeatureStore restore(String snapshot) {
        return restore(snapshot, Map.of());
    }

    /**
     * Saves a snapshot to {@code path}, creating parent directories.
     * The write is atomic where the filesystem allows it: the snapshot
     * lands in a sibling temp file first and is moved over the target,
     * so a crash mid-save leaves the previous snapshot intact instead
     * of a truncated one. Returns what was written.
     */
    public static SnapshotStats save(FeatureStore store, Path path) throws IOException {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(path, "path");
        // Capture and counts under one read lock so the returned
        // stats describe the file actually written, even if ingestion
        // continues while the file lands; the IO itself holds no lock.
        record Captured(String text, SnapshotStats stats) {
        }
        Captured captured = store.inReadLock(
                () -> new Captured(captureLocked(store), statsLocked(store)));
        String text = captured.text();
        Path absolute = path.toAbsolutePath();
        Path parent = absolute.getParent();
        Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, absolute.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            try {
                Files.move(temp, absolute,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return captured.stats();
    }

    /** Loads a snapshot file; see {@link #restore(String, Map)}. */
    public static FeatureStore load(Path path, Map<String, Transformation> transformations)
            throws IOException {
        Objects.requireNonNull(path, "path");
        return restore(Files.readString(path, StandardCharsets.UTF_8), transformations);
    }

    /** Loads a snapshot file that declares no derived features. */
    public static FeatureStore load(Path path) throws IOException {
        return load(path, Map.of());
    }

    /** Optional constraint fields, only for features that declare them. */
    private static List<String> constraintFields(FeatureDef def) {
        ValueConstraints constraints = def.constraints();
        List<String> fields = new ArrayList<>();
        if (constraints.min() != null) {
            fields.add(Json.field("min", Json.value(constraints.min())));
        }
        if (constraints.max() != null) {
            fields.add(Json.field("max", Json.value(constraints.max())));
        }
        if (!constraints.allowedValues().isEmpty()) {
            fields.add(Json.field("allowed",
                    Json.string(String.join("\n", constraints.allowedValues()))));
        }
        return fields;
    }

    private static FeatureDef definition(Map<String, Object> row, boolean derived, int lineNo) {
        if (derived) {
            requireKeysWithOptional(row, lineNo,
                    Set.of("kind", "name", "type", "default", "ttl", "inputs"),
                    Set.of("min", "max", "allowed"));
        } else {
            requireKeysWithOptional(row, lineNo,
                    Set.of("kind", "name", "type", "default", "ttl"),
                    Set.of("min", "max", "allowed"));
        }
        String name = stringField(row, "name", lineNo);
        FeatureType type;
        try {
            type = FeatureType.valueOf(stringField(row, "type", lineNo));
        } catch (IllegalArgumentException e) {
            throw corrupt(lineNo, "feature '" + name + "' has unknown type '"
                    + row.get("type") + "'");
        }
        Object ttlValue = row.get("ttl");
        Duration ttl = null;
        if (ttlValue != null) {
            if (!(ttlValue instanceof String ttlText)) {
                throw corrupt(lineNo, "feature '" + name + "': ttl must be an ISO-8601"
                        + " duration string or null");
            }
            try {
                ttl = Duration.parse(ttlText);
            } catch (DateTimeParseException e) {
                throw corrupt(lineNo, "feature '" + name + "': unparseable ttl '" + ttlText + "'");
            }
        }
        ValueConstraints constraints = constraints(row, name, lineNo);
        try {
            return new FeatureDef(name, type, row.get("default"), ttl, constraints);
        } catch (IllegalArgumentException e) {
            throw corrupt(lineNo, e.getMessage());
        }
    }

    private static ValueConstraints constraints(
            Map<String, Object> row, String name, int lineNo) {
        Double min = boundField(row, "min", name, lineNo);
        Double max = boundField(row, "max", name, lineNo);
        Set<String> allowed = Set.of();
        if (row.containsKey("allowed")) {
            String text = stringField(row, "allowed", lineNo);
            if (text.isEmpty()) {
                throw corrupt(lineNo, "feature '" + name
                        + "': allowed must name at least one value");
            }
            allowed = Set.of(text.split("\n", -1));
        }
        try {
            return new ValueConstraints(min, max, allowed);
        } catch (IllegalArgumentException e) {
            throw corrupt(lineNo, "feature '" + name + "': " + e.getMessage());
        }
    }

    private static Double boundField(
            Map<String, Object> row, String field, String name, int lineNo) {
        if (!row.containsKey(field)) {
            return null;
        }
        if (row.get(field) instanceof Double value && Double.isFinite(value)) {
            return value;
        }
        throw corrupt(lineNo, "feature '" + name + "': " + field
                + " must be a finite number, got " + row.get(field));
    }

    private static void requireKeysWithOptional(
            Map<String, Object> row, int lineNo, Set<String> required, Set<String> optional) {
        Set<String> allowed = new HashSet<>(required);
        allowed.addAll(optional);
        if (!row.keySet().containsAll(required) || !allowed.containsAll(row.keySet())) {
            throw corrupt(lineNo, "expected the fields " + new TreeSet<>(required)
                    + " plus optionally " + new TreeSet<>(optional)
                    + ", got " + new TreeSet<>(row.keySet()));
        }
    }

    private static void requirePhase(int phase, int expected, String kind, int lineNo) {
        if (phase != expected) {
            throw corrupt(lineNo, "'" + kind + "' line out of order");
        }
    }

    private static void requireKeys(Map<String, Object> row, int lineNo, String... keys) {
        Set<String> expected = Set.of(keys);
        if (!row.keySet().equals(expected)) {
            throw corrupt(lineNo, "expected exactly the fields " + new TreeSet<>(expected)
                    + ", got " + new TreeSet<>(row.keySet()));
        }
    }

    private static String stringField(Map<String, Object> row, String field, int lineNo) {
        if (row.get(field) instanceof String value) {
            return value;
        }
        throw corrupt(lineNo, "field '" + field + "' must be a string, got " + row.get(field));
    }

    private static int intField(Map<String, Object> row, String field, int lineNo) {
        if (row.get(field) instanceof Double value
                && value == Math.rint(value) && Math.abs(value) <= Integer.MAX_VALUE) {
            return value.intValue();
        }
        throw corrupt(lineNo, "field '" + field + "' must be an integer, got " + row.get(field));
    }

    private static Instant instantField(Map<String, Object> row, String field, int lineNo) {
        String text = stringField(row, field, lineNo);
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            throw corrupt(lineNo, "field '" + field + "' is not an ISO-8601 instant: '" + text + "'");
        }
    }

    /** A comma-joined slug list, as written for view features and derived inputs. */
    private static List<String> nameList(Map<String, Object> row, String field, int lineNo) {
        String text = stringField(row, field, lineNo);
        if (text.isEmpty()) {
            throw corrupt(lineNo, "field '" + field + "' must name at least one feature");
        }
        return List.of(text.split(",", -1));
    }

    private static IllegalArgumentException corrupt(int lineNo, String message) {
        return new IllegalArgumentException("snapshot line " + lineNo + ": " + message);
    }

    /** TTL as an ISO-8601 duration string, or JSON null for never-stale. */
    private static String ttl(FeatureDef def) {
        return def.ttl() == null ? "null" : Json.string(def.ttl().toString());
    }
}
