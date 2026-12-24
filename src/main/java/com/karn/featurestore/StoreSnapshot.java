package com.karn.featurestore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;

/**
 * Persistence for the whole store: a snapshot is one flat JSON object
 * per line (the same shape batch ingestion already speaks), so it is
 * diffable, greppable, and streamable, and needs no runtime
 * dependency to read or write.
 *
 * <pre>
 * {"kind":"header","format":"feature-store-snapshot","version":1}
 * {"kind":"feature","name":"plan","type":"CATEGORICAL","default":"free","ttl":null}
 * {"kind":"derived","name":"avg_txn_value","type":"NUMERIC","default":0,"ttl":null,"inputs":"spend_7d,txn_count_7d"}
 * {"kind":"view","name":"churn","version":1,"features":"plan,is_active","description":"…"}
 * {"kind":"value","entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-11T00:00:00Z"}
 * {"kind":"end","features":1,"derived":1,"views":1,"values":1,"entities":1}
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
 */
public final class StoreSnapshot {

    static final String FORMAT = "feature-store-snapshot";
    static final int VERSION = 1;

    private StoreSnapshot() {
    }

    /** Counts of what {@code store} holds, as a snapshot records them. */
    public static SnapshotStats stats(FeatureStore store) {
        Objects.requireNonNull(store, "store");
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

    /** Captures the whole store as snapshot text (see class docs). */
    public static String capture(FeatureStore store) {
        Objects.requireNonNull(store, "store");
        List<String> lines = new ArrayList<>();
        lines.add(Json.object(
                Json.field("kind", Json.string("header")),
                Json.field("format", Json.string(FORMAT)),
                Json.field("version", Integer.toString(VERSION))));

        for (String name : store.featureNames()) {
            FeatureDef def = store.definition(name).orElseThrow();
            if (store.isDerived(name)) {
                DerivedFeature derived = store.derivedFeature(name).orElseThrow();
                lines.add(Json.object(
                        Json.field("kind", Json.string("derived")),
                        Json.field("name", Json.string(def.name())),
                        Json.field("type", Json.string(def.type().name())),
                        Json.field("default", Json.value(def.defaultValue())),
                        Json.field("ttl", ttl(def)),
                        Json.field("inputs", Json.string(String.join(",", derived.inputs())))));
            } else {
                lines.add(Json.object(
                        Json.field("kind", Json.string("feature")),
                        Json.field("name", Json.string(def.name())),
                        Json.field("type", Json.string(def.type().name())),
                        Json.field("default", Json.value(def.defaultValue())),
                        Json.field("ttl", ttl(def))));
            }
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

        SnapshotStats stats = stats(store);
        lines.add(Json.object(
                Json.field("kind", Json.string("end")),
                Json.field("features", Integer.toString(stats.features())),
                Json.field("derived", Integer.toString(stats.derived())),
                Json.field("views", Integer.toString(stats.views())),
                Json.field("values", Integer.toString(stats.values())),
                Json.field("entities", Integer.toString(stats.entities()))));
        return String.join("\n", lines) + "\n";
    }

    /** TTL as an ISO-8601 duration string, or JSON null for never-stale. */
    private static String ttl(FeatureDef def) {
        return def.ttl() == null ? "null" : Json.string(def.ttl().toString());
    }
}
