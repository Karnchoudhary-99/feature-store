package com.karn.featurestore;

import java.io.IOException;
import java.io.Reader;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * An in-memory ML feature store.
 *
 * <p>One append-only history per (entity, feature) backs both sides of
 * the store, so training and serving cannot skew:
 *
 * <ul>
 *   <li><b>Online serving</b> — {@link #online} returns the latest value
 *       that is still inside the feature's TTL.</li>
 *   <li><b>Point-in-time retrieval</b> — {@link #asOf} returns the value
 *       that was true at a past instant, never a future one, so a
 *       training set built from it cannot leak.</li>
 * </ul>
 *
 * <p>Timestamps are explicit everywhere; nothing reads the wall clock.
 * Ingestion may arrive out of order (late data lands in history at its
 * event time); a second value for the exact same instant replaces the
 * first.
 *
 * <p><b>Thread-safe.</b> One fair read-write lock guards the store:
 * serving and reporting reads run in parallel, mutations are exclusive,
 * and every public operation is atomic — a concurrent reader sees a
 * batch whole or not at all, and the audit sequence never has a hole.
 * Derived transformations run under the read lock, so they must be
 * pure, fast functions of their inputs: one that tries to mutate the
 * store is refused (and the derived value defaults visibly, like any
 * failing transformation) rather than deadlocking, and one that blocks
 * blocks the writers queued behind it. Batch ingestion from a
 * {@link Reader} reads the stream before taking the lock, so slow IO
 * never stalls serving.
 */
public final class FeatureStore {

    private final Map<String, FeatureDef> definitions = new LinkedHashMap<>();
    /** Derived features by name; their definitions also live in {@link #definitions}. */
    private final Map<String, DerivedFeature> derived = new LinkedHashMap<>();
    /** Retirement notices by feature name, in deprecation order. */
    private final Map<String, FeatureDeprecation> deprecations = new LinkedHashMap<>();
    /** viewName -> version -> view, versions ascending */
    private final Map<String, NavigableMap<Integer, FeatureView>> views = new LinkedHashMap<>();
    /** entityId -> featureName -> eventTime -> value */
    private final Map<String, Map<String, NavigableMap<Instant, Object>>> history =
            new LinkedHashMap<>();
    /** Every successful mutation, in the order it happened. See {@link AuditEvent}. */
    private final List<AuditEvent> auditLog = new ArrayList<>();
    /**
     * While a batch ingest runs, its rows do not each write an audit
     * event — the batch writes one summary event when it lands, so a
     * 100,000-row backfill is one line of history, not 100,000.
     */
    private boolean auditIngestRows = true;
    /**
     * While a snapshot restores, replaying its definitions, values
     * and deprecations must not write fresh audit events — the
     * snapshot carries the original log, which is restored verbatim
     * afterwards so sequences continue where they left off.
     */
    private boolean auditSuppressed = false;

    /**
     * Guards every field above. Reads (serving, reports, discovery)
     * run in parallel under the read lock; mutations (registration,
     * ingestion, erasure, compaction, view publication) are exclusive
     * under the write lock, so a reader always sees a whole operation
     * — never half a batch, half a registration, or an audit sequence
     * with a hole where a concurrent writer is mid-append. Fair, so a
     * steady stream of serving reads cannot starve ingestion: a queued
     * writer goes before readers that arrive after it. The lock is
     * reentrant — public methods compose (a view vector resolves
     * through the same assembly path as an ad-hoc one) without
     * self-deadlock. Private {@code *Locked} methods assume the caller
     * already holds the appropriate side.
     */
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    /** Runs {@code work} under the read lock; for snapshot/HTTP composition. */
    <T> T inReadLock(Supplier<T> work) {
        lock.readLock().lock();
        try {
            return work.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Runs {@code work} under the write lock; for snapshot/HTTP composition. */
    <T> T inWriteLock(Supplier<T> work) {
        acquireWriteLock();
        try {
            return work.get();
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void runInReadLock(Runnable work) {
        inReadLock(() -> {
            work.run();
            return null;
        });
    }

    /** Runs {@code work} under the write lock; for snapshot restore. */
    void runInWriteLock(Runnable work) {
        inWriteLock(() -> {
            work.run();
            return null;
        });
    }

    private void acquireWriteLock() {
        // A read-to-write upgrade can never be granted (the writer
        // would wait on its own read hold), so refuse it loudly
        // instead of deadlocking. This is reachable only from user
        // code running inside a read — a derived transformation that
        // tries to mutate the store it is being computed from.
        if (lock.getReadHoldCount() > 0 && !lock.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException(
                    "cannot mutate the feature store from inside a read"
                            + " (for example from a derived transformation);"
                            + " transformations must be pure functions of their inputs");
        }
        lock.writeLock().lock();
    }

    // ------------------------------------------------------------- registry

    /**
     * Registers a feature definition. Definitions are immutable: a name
     * may be registered once, so a model's features can never silently
     * change meaning under it.
     */
    public void register(FeatureDef def) {
        runInWriteLock(() -> registerLocked(def));
    }

    private void registerLocked(FeatureDef def) {
        Objects.requireNonNull(def, "def");
        if (definitions.putIfAbsent(def.name(), def) != null) {
            throw new IllegalStateException(
                    "feature '" + def.name() + "' is already registered; definitions are immutable");
        }
        recordAudit(AuditAction.FEATURE_REGISTERED, def.name(), definitionDetail(def));
    }

    public Optional<FeatureDef> definition(String featureName) {
        return inReadLock(() -> definitionLocked(featureName));
    }

    private Optional<FeatureDef> definitionLocked(String featureName) {
        return Optional.ofNullable(definitions.get(featureName));
    }

    /** Registered feature names, in registration order. */
    public List<String> featureNames() {
        return inReadLock(() -> featureNamesLocked());
    }

    private List<String> featureNamesLocked() {
        return List.copyOf(definitions.keySet());
    }

    /**
     * Registers a derived feature: a value computed from other
     * features at read time, never ingested. Every input must already
     * be registered (raw or derived), so a derived feature can build
     * on earlier derived features but cycles are impossible — nothing
     * can read a feature defined after it. The name joins the same
     * immutable registry as raw features: views may name it, and it
     * can never be redefined or later registered as raw.
     */
    public void registerDerived(DerivedFeature feature) {
        runInWriteLock(() -> registerDerivedLocked(feature));
    }

    private void registerDerivedLocked(DerivedFeature feature) {
        Objects.requireNonNull(feature, "feature");
        for (String input : feature.inputs()) {
            if (!definitions.containsKey(input)) {
                throw new IllegalArgumentException(
                        "derived feature '" + feature.name() + "' reads unknown input '"
                                + input + "'; register the input first");
            }
            FeatureDeprecation deprecation = deprecations.get(input);
            if (deprecation != null) {
                throw new IllegalArgumentException(
                        "derived feature '" + feature.name() + "' reads deprecated input '"
                                + input + "' (" + deprecation.summary()
                                + "); build on the replacement instead");
            }
        }
        if (definitions.putIfAbsent(feature.name(), feature.definition()) != null) {
            throw new IllegalStateException(
                    "feature '" + feature.name()
                            + "' is already registered; definitions are immutable");
        }
        derived.put(feature.name(), feature);
        recordAudit(AuditAction.DERIVED_FEATURE_REGISTERED, feature.name(),
                definitionDetail(feature.definition())
                        + " inputs=" + String.join(",", feature.inputs()));
    }

    /** Whether {@code featureName} is computed rather than ingested. */
    public boolean isDerived(String featureName) {
        return inReadLock(() -> isDerivedLocked(featureName));
    }

    private boolean isDerivedLocked(String featureName) {
        return derived.containsKey(featureName);
    }

    /** The derived feature registered under {@code featureName}, if any. */
    public Optional<DerivedFeature> derivedFeature(String featureName) {
        return inReadLock(() -> derivedFeatureLocked(featureName));
    }

    private Optional<DerivedFeature> derivedFeatureLocked(String featureName) {
        return Optional.ofNullable(derived.get(featureName));
    }

    /** Derived feature names, in registration order. */
    public List<String> derivedNames() {
        return inReadLock(() -> derivedNamesLocked());
    }

    private List<String> derivedNamesLocked() {
        return List.copyOf(derived.keySet());
    }

    // ---------------------------------------------------------- deprecation

    /**
     * Retires a feature: the definition and its history stay, so
     * pinned view versions keep serving and training rows keep
     * reproducing, but new dependence stops — ingestion is refused
     * and no new view version or derived feature may build on it.
     * The replacement, when named, must be registered and still
     * active: pointing consumers at another retired feature would
     * just move the problem. Deprecating twice is an error rather
     * than a silent rewrite of the original reason.
     */
    public FeatureDeprecation deprecate(FeatureDeprecation deprecation) {
        return inWriteLock(() -> deprecateLocked(deprecation));
    }

    private FeatureDeprecation deprecateLocked(FeatureDeprecation deprecation) {
        Objects.requireNonNull(deprecation, "deprecation");
        requireDefinition(deprecation.feature());
        FeatureDeprecation existing = deprecations.get(deprecation.feature());
        if (existing != null) {
            throw new IllegalStateException(
                    "feature '" + deprecation.feature() + "' is already deprecated ("
                            + existing.summary() + "); reactivate it first if the"
                            + " retirement was a mistake");
        }
        if (deprecation.hasReplacement()) {
            String replacement = deprecation.replacement();
            if (!definitions.containsKey(replacement)) {
                throw new IllegalArgumentException(
                        "replacement '" + replacement + "' for deprecated feature '"
                                + deprecation.feature() + "' is not registered;"
                                + " register the successor first");
            }
            if (deprecations.containsKey(replacement)) {
                throw new IllegalArgumentException(
                        "replacement '" + replacement + "' for deprecated feature '"
                                + deprecation.feature() + "' is itself deprecated ("
                                + deprecations.get(replacement).summary()
                                + "); name an active successor");
            }
        }
        deprecations.put(deprecation.feature(), deprecation);
        recordAudit(AuditAction.FEATURE_DEPRECATED, deprecation.feature(),
                "deprecated_at=" + deprecation.deprecatedAt()
                        + " replacement=" + (deprecation.replacement() == null
                                ? "none" : deprecation.replacement())
                        + " reason=" + deprecation.reason());
        return deprecation;
    }

    /** Convenience for {@link #deprecate(FeatureDeprecation)}. */
    public FeatureDeprecation deprecate(
            String featureName, String reason, String replacement, Instant at) {
        return inWriteLock(() -> deprecateLocked(featureName, reason, replacement, at));
    }

    private FeatureDeprecation deprecateLocked(
            String featureName, String reason, String replacement, Instant at) {
        return deprecate(new FeatureDeprecation(featureName, reason, replacement, at));
    }

    /**
     * Undoes a deprecation — the retirement was a mistake, or the
     * successor fell through. Ingestion and new views may use the
     * feature again. Reactivating a feature that is not deprecated
     * is an error, so a typo'd name cannot read as success.
     *
     * @return the deprecation that was lifted
     */
    public FeatureDeprecation reactivate(String featureName) {
        return inWriteLock(() -> reactivateLocked(featureName));
    }

    private FeatureDeprecation reactivateLocked(String featureName) {
        requireDefinition(featureName);
        FeatureDeprecation removed = deprecations.remove(featureName);
        if (removed == null) {
            throw new IllegalStateException(
                    "feature '" + featureName + "' is not deprecated; nothing to reactivate");
        }
        recordAudit(AuditAction.FEATURE_REACTIVATED, featureName,
                "lifted_deprecation_from=" + removed.deprecatedAt()
                        + " reason_was=" + removed.reason());
        return removed;
    }

    /** Whether {@code featureName} has been retired. */
    public boolean isDeprecated(String featureName) {
        return inReadLock(() -> isDeprecatedLocked(featureName));
    }

    private boolean isDeprecatedLocked(String featureName) {
        return deprecations.containsKey(featureName);
    }

    /** The retirement notice for {@code featureName}, if it has one. */
    public Optional<FeatureDeprecation> deprecation(String featureName) {
        return inReadLock(() -> deprecationLocked(featureName));
    }

    private Optional<FeatureDeprecation> deprecationLocked(String featureName) {
        return Optional.ofNullable(deprecations.get(featureName));
    }

    /** Every deprecation in force, in the order they were recorded. */
    public List<FeatureDeprecation> deprecatedFeatures() {
        return inReadLock(() -> deprecatedFeaturesLocked());
    }

    private List<FeatureDeprecation> deprecatedFeaturesLocked() {
        return List.copyOf(deprecations.values());
    }

    /**
     * The retirement checklist: every deprecated feature with the
     * published view versions still depending on it, directly or
     * through a derived feature, in deprecation order. Empty when
     * nothing is deprecated. A feature whose affected views are
     * empty is fully retired; the rest name exactly which pinned
     * consumers still need it.
     */
    public List<DeprecatedFeatureUsage> deprecatedUsage() {
        return inReadLock(() -> deprecatedUsageLocked());
    }

    private List<DeprecatedFeatureUsage> deprecatedUsageLocked() {
        return deprecations.values().stream()
                .map(deprecation -> {
                    FeatureLineage lineage = lineage(deprecation.feature());
                    return new DeprecatedFeatureUsage(
                            deprecation, lineage.directViews(), lineage.affectedViews());
                })
                .toList();
    }

    /** Registered features that are not deprecated, in registration order. */
    public List<String> activeFeatureNames() {
        return inReadLock(() -> activeFeatureNamesLocked());
    }

    private List<String> activeFeatureNamesLocked() {
        return definitions.keySet().stream()
                .filter(name -> !deprecations.containsKey(name)).toList();
    }

    /** Entity ids that have at least one ingested value. */
    public Set<String> entityIds() {
        return inReadLock(() -> entityIdsLocked());
    }

    private Set<String> entityIdsLocked() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(history.keySet()));
    }

    /**
     * The raw histories, for {@link StoreSnapshot} only: entity id to
     * feature name to event time to value. The outer map is
     * unmodifiable; the inner maps are the store's own, so the caller
     * must hold the read lock (via {@link #inReadLock}) for as long as
     * it iterates them and treat them as read-only.
     */
    Map<String, Map<String, NavigableMap<Instant, Object>>> historyByEntity() {
        return Collections.unmodifiableMap(history);
    }


    // ---------------------------------------------------------------- views

    /**
     * Publishes a feature view. Every feature it names must already be
     * registered — a view may not promise a feature the store cannot
     * serve. Versions are append-only: the new version must be higher
     * than every existing version of the name, so a published version
     * (which a model may be pinned to) can never be rewritten or
     * backfilled underneath its consumers.
     */
    public void registerView(FeatureView view) {
        runInWriteLock(() -> registerViewLocked(view));
    }

    private void registerViewLocked(FeatureView view) {
        Objects.requireNonNull(view, "view");
        for (String featureName : view.features()) {
            if (!definitions.containsKey(featureName)) {
                throw new IllegalArgumentException(
                        "view " + view.id() + " names unknown feature '" + featureName
                                + "'; register the feature first");
            }
            FeatureDeprecation deprecation = deprecations.get(featureName);
            if (deprecation != null) {
                // Already-published versions naming it keep serving
                // their pinned models; a new version is new
                // dependence, and that is what retirement stops.
                throw new IllegalArgumentException(
                        "view " + view.id() + " names deprecated feature '" + featureName
                                + "' (" + deprecation.summary()
                                + "); publish the new version on the replacement");
            }
        }
        NavigableMap<Integer, FeatureView> versions =
                views.computeIfAbsent(view.name(), name -> new TreeMap<>());
        if (!versions.isEmpty() && view.version() <= versions.lastKey()) {
            throw new IllegalStateException(
                    "view '" + view.name() + "' is already at v" + versions.lastKey()
                            + "; versions are append-only, publish v" + (versions.lastKey() + 1)
                            + " or higher instead of v" + view.version());
        }
        versions.put(view.version(), view);
        recordAudit(AuditAction.VIEW_PUBLISHED, view.id(),
                "features=" + String.join(",", view.features()));
    }

    /** The newest published version of a view, if any. */
    public Optional<FeatureView> view(String viewName) {
        return inReadLock(() -> viewLocked(viewName));
    }

    private Optional<FeatureView> viewLocked(String viewName) {
        NavigableMap<Integer, FeatureView> versions = views.get(viewName);
        return versions == null || versions.isEmpty()
                ? Optional.empty()
                : Optional.of(versions.lastEntry().getValue());
    }

    /** One exact published version — the lookup a pinned model uses. */
    public Optional<FeatureView> view(String viewName, int version) {
        return inReadLock(() -> viewLocked(viewName, version));
    }

    private Optional<FeatureView> viewLocked(String viewName, int version) {
        NavigableMap<Integer, FeatureView> versions = views.get(viewName);
        return versions == null
                ? Optional.empty()
                : Optional.ofNullable(versions.get(version));
    }

    /** View names, in first-publication order. */
    public List<String> viewNames() {
        return inReadLock(() -> viewNamesLocked());
    }

    private List<String> viewNamesLocked() {
        return List.copyOf(views.keySet());
    }

    /** Published versions of a view, ascending; empty for unknown names. */
    public List<Integer> viewVersions(String viewName) {
        return inReadLock(() -> viewVersionsLocked(viewName));
    }

    private List<Integer> viewVersionsLocked(String viewName) {
        NavigableMap<Integer, FeatureView> versions = views.get(viewName);
        return versions == null ? List.of() : List.copyOf(versions.keySet());
    }

    /** Every published version of a view, oldest first. */
    public List<FeatureView> views(String viewName) {
        return inReadLock(() -> viewsLocked(viewName));
    }

    private List<FeatureView> viewsLocked(String viewName) {
        NavigableMap<Integer, FeatureView> versions = views.get(viewName);
        return versions == null ? List.of() : List.copyOf(versions.values());
    }

    private FeatureView requireView(String viewName, int version) {
        return view(viewName, version).orElseThrow(() -> new IllegalArgumentException(
                "unknown view '" + viewName + "@v" + version + "'"
                        + (views.containsKey(viewName)
                                ? "; published versions are " + viewVersions(viewName)
                                : "; no view named '" + viewName + "' is published")));
    }

    // ---------------------------------------------------------------- audit

    /**
     * The audit log: every successful mutation this store has
     * accepted, oldest first, sequences gapless from 1. Reads and
     * refused operations are not recorded — they changed nothing.
     * No event carries an entity id or an ingested value (see
     * {@link AuditEvent}), so the log can be shared with whoever
     * needs to know how the store got its shape without handing
     * them the data itself.
     */
    public List<AuditEvent> auditLog() {
        return inReadLock(() -> auditLogLocked());
    }

    private List<AuditEvent> auditLogLocked() {
        return List.copyOf(auditLog);
    }

    /** Only the events of one kind, oldest first. */
    public List<AuditEvent> auditLog(AuditAction action) {
        return inReadLock(() -> auditLogLocked(action));
    }

    private List<AuditEvent> auditLogLocked(AuditAction action) {
        Objects.requireNonNull(action, "action");
        return auditLog.stream().filter(event -> event.action() == action).toList();
    }

    /**
     * Only the events naming one subject — a feature name, or a
     * pinned view id ({@code churn@v2}). An unknown subject returns
     * an empty list rather than an error: subjects include views and
     * retired features, and "nothing ever happened to it" is a
     * legitimate answer here, unlike lineage where empty would read
     * as safe to drop.
     */
    public List<AuditEvent> auditLogFor(String subject) {
        return inReadLock(() -> auditLogForLocked(subject));
    }

    private List<AuditEvent> auditLogForLocked(String subject) {
        Objects.requireNonNull(subject, "subject");
        return auditLog.stream()
                .filter(event -> subject.equals(event.subject())).toList();
    }

    /**
     * Events after {@code sequence} — the polling read: remember
     * {@link #lastAuditSequence()} and ask for what came since.
     * {@code auditSince(0)} is the whole log.
     */
    public List<AuditEvent> auditSince(long sequence) {
        return inReadLock(() -> auditSinceLocked(sequence));
    }

    private List<AuditEvent> auditSinceLocked(long sequence) {
        if (sequence < 0) {
            throw new IllegalArgumentException(
                    "audit sequence must not be negative, got " + sequence);
        }
        return auditLog.stream()
                .filter(event -> event.sequence() > sequence).toList();
    }

    /** The newest event's sequence, or 0 when nothing has happened yet. */
    public long lastAuditSequence() {
        return inReadLock(() -> lastAuditSequenceLocked());
    }

    private long lastAuditSequenceLocked() {
        return auditLog.isEmpty() ? 0 : auditLog.get(auditLog.size() - 1).sequence();
    }

    private void recordAudit(AuditAction action, String subject, String detail) {
        if (!auditSuppressed) {
            auditLog.add(new AuditEvent(auditLog.size() + 1L, action, subject, detail));
        }
    }

    /** For {@link StoreSnapshot} restore only: replay without recording. */
    void suppressAuditRecording(boolean suppressed) {
        auditSuppressed = suppressed;
    }

    /**
     * For {@link StoreSnapshot} restore only: installs the log the
     * snapshot carried, verbatim. Sequences must be gapless from 1 —
     * a log with a hole in it is not history, it is a rumour.
     */
    void restoreAuditLog(List<AuditEvent> events) {
        if (!auditLog.isEmpty()) {
            throw new IllegalStateException(
                    "audit log can only be restored into a store with no events yet");
        }
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).sequence() != i + 1L) {
                throw new IllegalArgumentException(
                        "audit sequence " + events.get(i).sequence()
                                + " is out of place; expected " + (i + 1)
                                + " — the log must be gapless from 1");
            }
        }
        auditLog.addAll(events);
    }

    private static String definitionDetail(FeatureDef def) {
        String detail = "type=" + def.type()
                + " default=" + def.defaultValue()
                + " ttl=" + (def.ttl() == null ? "none" : def.ttl());
        if (!def.constraints().isEmpty()) {
            detail += " domain=" + def.constraints().describe();
        }
        return detail;
    }

    // -------------------------------------------------------------- lineage

    /**
     * The lineage of one feature: what it reads (directly,
     * transitively, and the raw pipelines underneath), what reads
     * it, and which published view versions a change to it would
     * affect. This is the question to ask before retiring or
     * redefining a feature — a raw feature nobody names in a view
     * can still be load-bearing through a derived feature a model
     * pins. Unknown names are an error, never an empty lineage
     * that reads as "nothing depends on it".
     */
    public FeatureLineage lineage(String featureName) {
        return inReadLock(() -> lineageLocked(featureName));
    }

    private FeatureLineage lineageLocked(String featureName) {
        requireDefinition(featureName);

        DerivedFeature self = derived.get(featureName);
        List<String> directInputs = self == null ? List.of() : self.inputs();
        Set<String> inputClosure = new LinkedHashSet<>();
        collectInputs(featureName, inputClosure);
        // Registration order is topological (inputs register before
        // the derived features reading them), so the closure comes
        // out dependencies-first without a separate sort.
        List<String> transitiveInputs = definitions.keySet().stream()
                .filter(inputClosure::contains).toList();
        List<String> rawInputs = transitiveInputs.stream()
                .filter(name -> !derived.containsKey(name)).toList();

        List<String> directDependents = derived.values().stream()
                .filter(candidate -> candidate.inputs().contains(featureName))
                .map(DerivedFeature::name).toList();
        Set<String> dependentClosure = new LinkedHashSet<>();
        collectDependents(featureName, dependentClosure);
        List<String> transitiveDependents = definitions.keySet().stream()
                .filter(dependentClosure::contains).toList();

        Set<String> affected = new LinkedHashSet<>(transitiveDependents);
        affected.add(featureName);
        List<FeatureLineage.ViewUse> directViews = new ArrayList<>();
        List<FeatureLineage.ViewUse> affectedViews = new ArrayList<>();
        for (Map.Entry<String, NavigableMap<Integer, FeatureView>> entry
                : views.entrySet()) {
            for (FeatureView view : entry.getValue().values()) {
                if (view.contains(featureName)) {
                    directViews.add(new FeatureLineage.ViewUse(
                            view.name(), view.version(), List.of(featureName)));
                }
                List<String> via = view.features().stream()
                        .filter(affected::contains).toList();
                if (!via.isEmpty()) {
                    affectedViews.add(new FeatureLineage.ViewUse(
                            view.name(), view.version(), via));
                }
            }
        }

        return new FeatureLineage(
                featureName,
                self != null,
                directInputs,
                transitiveInputs,
                rawInputs,
                directDependents,
                transitiveDependents,
                depthOf(featureName, new LinkedHashMap<>()),
                directViews,
                affectedViews);
    }

    private void collectInputs(String featureName, Set<String> into) {
        DerivedFeature feature = derived.get(featureName);
        if (feature == null) {
            return;
        }
        for (String input : feature.inputs()) {
            if (into.add(input)) {
                collectInputs(input, into);
            }
        }
    }

    private void collectDependents(String featureName, Set<String> into) {
        for (DerivedFeature candidate : derived.values()) {
            if (candidate.inputs().contains(featureName)
                    && into.add(candidate.name())) {
                collectDependents(candidate.name(), into);
            }
        }
    }

    private int depthOf(String featureName, Map<String, Integer> memo) {
        Integer known = memo.get(featureName);
        if (known != null) {
            return known;
        }
        DerivedFeature feature = derived.get(featureName);
        int depth = feature == null ? 0
                : 1 + feature.inputs().stream()
                        .mapToInt(input -> depthOf(input, memo)).max().orElse(0);
        memo.put(featureName, depth);
        return depth;
    }

    // ------------------------------------------------------------ ingestion

    /**
     * Records that {@code entityId}'s {@code featureName} became
     * {@code value} at {@code eventTime}. The value is type-checked
     * and checked against the definition's declared value
     * constraints; an out-of-domain value is rejected and nothing
     * is recorded. A deprecated feature refuses ingestion outright
     * (its history stays readable) — batch ingestion reports that
     * as a per-row error like any other rejection.
     */
    public void ingest(String entityId, String featureName, Object value, Instant eventTime) {
        runInWriteLock(() -> ingestLocked(entityId, featureName, value, eventTime));
    }

    private void ingestLocked(String entityId, String featureName, Object value, Instant eventTime) {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(eventTime, "eventTime");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        FeatureDef def = requireDefinition(featureName);
        if (derived.containsKey(featureName)) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "' is derived from "
                            + derived.get(featureName).inputs()
                            + " and cannot be ingested; ingest its inputs instead");
        }
        FeatureDeprecation deprecation = deprecations.get(featureName);
        if (deprecation != null) {
            // Retirement stops new data, not old reads: history and
            // serving are untouched, but a pipeline still writing a
            // deprecated feature is told loudly, per row in a batch,
            // instead of feeding a feature nobody should depend on.
            throw new IllegalArgumentException(
                    "feature '" + featureName + "' is deprecated ("
                            + deprecation.summary() + "); ingestion refused");
        }
        Object normalized = def.type().normalize(featureName, value);
        // Declared domain is part of the definition: an out-of-domain
        // value is rejected here, so batch ingestion reports it as a
        // per-row error and it never reaches serving or training.
        def.constraints().check(featureName, normalized);
        history.computeIfAbsent(entityId, id -> new LinkedHashMap<>())
                .computeIfAbsent(featureName, name -> new TreeMap<>())
                .put(eventTime, normalized);
        if (auditIngestRows) {
            // Feature and event time only: never the entity, never
            // the value (see AuditEvent).
            recordAudit(AuditAction.VALUE_INGESTED, featureName,
                    "event_time=" + eventTime);
        }
    }

    /**
     * Batch-ingests CSV: a header row naming exactly
     * {@code entity_id,feature,value,event_time} (any order), then one
     * row per value. {@code event_time} is an ISO-8601 instant
     * ({@code 2026-12-01T00:00:00Z}) or epoch seconds; {@code value} is
     * read against the feature's registered type (numbers for numeric,
     * {@code true}/{@code false} for boolean, text for categorical —
     * quote it to carry commas). Blank lines are skipped.
     *
     * <p>Good rows land even when neighbours are bad: every rejected
     * row comes back in the result with its 1-based line number and
     * the reason. A missing/unknown/duplicated header column is a
     * file-level error and throws, since no row could be read safely.
     */
    public BatchIngestResult ingestCsv(String csv) {
        return inWriteLock(() -> ingestCsvLocked(csv));
    }

    private BatchIngestResult ingestCsvLocked(String csv) {
        Objects.requireNonNull(csv, "csv");
        auditIngestRows = false;
        try {
            return ingestCsvRows(csv);
        } finally {
            auditIngestRows = true;
        }
    }

    private BatchIngestResult ingestCsvRows(String csv) {
        String[] lines = csv.split("\r\n|\r|\n", -1);
        Map<String, Integer> columns = null;
        int total = 0;
        int ingested = 0;
        List<BatchIngestResult.RowError> errors = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            if (raw.isBlank()) {
                continue;
            }
            if (columns == null) {
                columns = csvHeader(raw);
                continue;
            }
            total++;
            try {
                List<String> fields = CsvLine.parse(raw);
                if (fields.size() != columns.size()) {
                    throw new IllegalArgumentException(
                            "expected " + columns.size() + " fields, got " + fields.size());
                }
                applyBatchRow(
                        fields.get(columns.get("entity_id")),
                        fields.get(columns.get("feature")),
                        fields.get(columns.get("value")),
                        fields.get(columns.get("event_time")));
                ingested++;
            } catch (IllegalArgumentException e) {
                errors.add(new BatchIngestResult.RowError(i + 1, raw, e.getMessage()));
            }
        }
        if (columns == null) {
            throw new IllegalArgumentException(
                    "CSV input has no header row (expected entity_id,feature,value,event_time)");
        }
        BatchIngestResult result = new BatchIngestResult(total, ingested, errors);
        recordBatchAudit("csv", result);
        return result;
    }

    /**
     * Batch-ingests JSONL: one flat JSON object per line,
     * {@code {"entity_id":"user-42","feature":"plan","value":"pro",
     * "event_time":"2026-12-01T00:00:00Z"}}. {@code value} may be
     * natively typed (number/boolean/string) or a string read against
     * the feature's type, as in CSV; {@code event_time} is an ISO-8601
     * instant string or epoch seconds (string or number). Blank lines
     * are skipped.
     *
     * <p>As with CSV, good rows land even when neighbours are bad and
     * every rejected row is reported with its 1-based line number.
     * Unknown or missing keys reject the row — a typo'd key must not
     * silently drop a field.
     */
    public BatchIngestResult ingestJsonl(String jsonl) {
        return inWriteLock(() -> ingestJsonlLocked(jsonl));
    }

    private BatchIngestResult ingestJsonlLocked(String jsonl) {
        Objects.requireNonNull(jsonl, "jsonl");
        auditIngestRows = false;
        try {
            return ingestJsonlRows(jsonl);
        } finally {
            auditIngestRows = true;
        }
    }

    private BatchIngestResult ingestJsonlRows(String jsonl) {
        String[] lines = jsonl.split("\r\n|\r|\n", -1);
        int total = 0;
        int ingested = 0;
        List<BatchIngestResult.RowError> errors = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            if (raw.isBlank()) {
                continue;
            }
            total++;
            try {
                Map<String, Object> row = JsonLine.parseObject(raw);
                for (String key : row.keySet()) {
                    if (!Set.of("entity_id", "feature", "value", "event_time").contains(key)) {
                        throw new IllegalArgumentException(
                                "unknown key '" + key
                                        + "' (expected entity_id,feature,value,event_time)");
                    }
                }
                for (String key : List.of("entity_id", "feature", "value", "event_time")) {
                    if (!row.containsKey(key)) {
                        throw new IllegalArgumentException("missing key '" + key + "'");
                    }
                }
                applyBatchRow(
                        jsonString(row, "entity_id"),
                        jsonString(row, "feature"),
                        row.get("value"),
                        row.get("event_time"));
                ingested++;
            } catch (IllegalArgumentException e) {
                errors.add(new BatchIngestResult.RowError(i + 1, raw, e.getMessage()));
            }
        }
        BatchIngestResult result = new BatchIngestResult(total, ingested, errors);
        recordBatchAudit("jsonl", result);
        return result;
    }

    private void recordBatchAudit(String format, BatchIngestResult result) {
        recordAudit(AuditAction.BATCH_INGESTED, null,
                "format=" + format
                        + " total_rows=" + result.totalRows()
                        + " ingested=" + result.ingested()
                        + " rejected=" + result.errors().size());
    }

    /** {@link #ingestCsv(String)} from a character stream (a file, say). */
    public BatchIngestResult ingestCsv(Reader reader) throws IOException {
        return ingestCsv(readAll(reader));
    }

    /** {@link #ingestJsonl(String)} from a character stream (a file, say). */
    public BatchIngestResult ingestJsonl(Reader reader) throws IOException {
        return ingestJsonl(readAll(reader));
    }

    private String readAll(Reader reader) throws IOException {
        Objects.requireNonNull(reader, "reader");
        StringBuilder out = new StringBuilder();
        char[] buffer = new char[8192];
        int read;
        while ((read = reader.read(buffer)) != -1) {
            out.append(buffer, 0, read);
        }
        return out.toString();
    }

    private String jsonString(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException(
                    "'" + key + "' must be a string, got "
                            + (value == null ? "null" : value.getClass().getSimpleName()));
        }
        return s;
    }

    private Map<String, Integer> csvHeader(String raw) {
        List<String> names = CsvLine.parse(raw);
        Map<String, Integer> columns = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i).strip();
            if (!Set.of("entity_id", "feature", "value", "event_time").contains(name)) {
                throw new IllegalArgumentException(
                        "unknown CSV column '" + name
                                + "' (expected entity_id,feature,value,event_time)");
            }
            if (columns.putIfAbsent(name, i) != null) {
                throw new IllegalArgumentException("duplicate CSV column '" + name + "'");
            }
        }
        if (columns.size() != 4) {
            throw new IllegalArgumentException(
                    "CSV header must name entity_id,feature,value,event_time; got " + names);
        }
        return columns;
    }

    /**
     * Applies one batch row, converting the raw value against the
     * feature's registered type. Throws {@link IllegalArgumentException}
     * with a row-level message on any problem; the batch callers turn
     * that into a {@link BatchIngestResult.RowError}.
     */
    private void applyBatchRow(String entityId, String featureName, Object rawValue,
            Object rawEventTime) {
        if (entityId == null || entityId.isBlank()) {
            throw new IllegalArgumentException("entity_id must not be blank");
        }
        if (featureName == null || featureName.isBlank()) {
            throw new IllegalArgumentException("feature must not be blank");
        }
        FeatureDef def = requireDefinition(featureName.strip());
        Object value = coerceBatchValue(def, rawValue);
        Instant eventTime = parseBatchEventTime(rawEventTime);
        ingest(entityId.strip(), def.name(), value, eventTime);
    }

    private Object coerceBatchValue(FeatureDef def, Object raw) {
        if (raw == null) {
            throw new IllegalArgumentException(
                    "feature '" + def.name() + "': value must not be null");
        }
        return switch (def.type()) {
            case NUMERIC -> {
                if (raw instanceof Number) {
                    yield raw;
                }
                if (raw instanceof String s) {
                    try {
                        yield Double.parseDouble(s.strip());
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException(
                                "feature '" + def.name() + "' is NUMERIC and needs a number, got '"
                                        + s + "'");
                    }
                }
                throw new IllegalArgumentException(
                        "feature '" + def.name() + "' is NUMERIC and needs a number, got "
                                + raw.getClass().getSimpleName() + " (" + raw + ")");
            }
            case BOOLEAN -> {
                if (raw instanceof Boolean) {
                    yield raw;
                }
                if (raw instanceof String s
                        && (s.strip().equalsIgnoreCase("true")
                                || s.strip().equalsIgnoreCase("false"))) {
                    yield Boolean.parseBoolean(s.strip());
                }
                throw new IllegalArgumentException(
                        "feature '" + def.name() + "' is BOOLEAN and needs true/false, got '"
                                + raw + "'");
            }
            case CATEGORICAL -> {
                if (!(raw instanceof String)) {
                    throw new IllegalArgumentException(
                            "feature '" + def.name() + "' is CATEGORICAL and needs a string, got "
                                    + raw.getClass().getSimpleName() + " (" + raw + ")");
                }
                yield raw;
            }
        };
    }

    private Instant parseBatchEventTime(Object raw) {
        if (raw instanceof Number number) {
            return Instant.ofEpochSecond(number.longValue());
        }
        if (raw instanceof String s) {
            String text = s.strip();
            try {
                return Instant.parse(text);
            } catch (DateTimeParseException notIso) {
                try {
                    return Instant.ofEpochSecond(Long.parseLong(text));
                } catch (NumberFormatException notEpoch) {
                    throw new IllegalArgumentException(
                            "event_time must be an ISO-8601 instant or epoch seconds, got '"
                                    + s + "'");
                }
            }
        }
        throw new IllegalArgumentException(
                "event_time must be an ISO-8601 instant or epoch seconds, got '" + raw + "'");
    }

    // -------------------------------------------------------------- serving

    /**
     * The newest stored value, regardless of staleness. For a derived
     * feature, the value computed from each input's newest stored
     * value, timestamped by the newest input that fed it.
     */
    public Optional<FeatureValue> latest(String entityId, String featureName) {
        return inReadLock(() -> latestLocked(entityId, featureName));
    }

    private Optional<FeatureValue> latestLocked(String entityId, String featureName) {
        requireDefinition(featureName);
        DerivedFeature feature = derived.get(featureName);
        if (feature != null) {
            return computeDerived(feature, input -> latest(entityId, input));
        }
        NavigableMap<Instant, Object> values = valuesFor(entityId, featureName);
        if (values == null || values.isEmpty()) {
            return Optional.empty();
        }
        Map.Entry<Instant, Object> last = values.lastEntry();
        return Optional.of(new FeatureValue(last.getValue(), last.getKey()));
    }

    /**
     * Online serving: the latest value if it is still fresh at
     * {@code now} (age &le; TTL; a value exactly one TTL old is fresh),
     * otherwise empty — the caller substitutes the declared default.
     */
    public Optional<FeatureValue> online(String entityId, String featureName, Instant now) {
        return inReadLock(() -> onlineLocked(entityId, featureName, now));
    }

    private Optional<FeatureValue> onlineLocked(String entityId, String featureName, Instant now) {
        Objects.requireNonNull(now, "now");
        return asOf(entityId, featureName, now);
    }

    /**
     * Point-in-time retrieval: the value true at {@code instant} — the
     * newest event at or before it, provided it was still inside the
     * TTL then. Events after {@code instant} are never visible, which
     * is what keeps a training set built from this leak-free.
     */
    public Optional<FeatureValue> asOf(String entityId, String featureName, Instant instant) {
        return inReadLock(() -> asOfLocked(entityId, featureName, instant));
    }

    private Optional<FeatureValue> asOfLocked(String entityId, String featureName, Instant instant) {
        Objects.requireNonNull(instant, "instant");
        FeatureDef def = requireDefinition(featureName);
        DerivedFeature feature = derived.get(featureName);
        if (feature != null) {
            // Inputs resolved at the same instant, each under its own
            // TTL: a derived training value is exactly what serving
            // would have computed then, and a future input cannot leak
            // into it. Freshness is inherited, so the derived
            // definition's own TTL does not apply.
            return computeDerived(feature, input -> asOf(entityId, input, instant));
        }
        NavigableMap<Instant, Object> values = valuesFor(entityId, featureName);
        if (values == null) {
            return Optional.empty();
        }
        Map.Entry<Instant, Object> entry = values.floorEntry(instant);
        if (entry == null) {
            return Optional.empty();
        }
        if (def.ttl() != null
                && Duration.between(entry.getKey(), instant).compareTo(def.ttl()) > 0) {
            return Optional.empty();
        }
        return Optional.of(new FeatureValue(entry.getValue(), entry.getKey()));
    }

    /**
     * Computes a derived feature from inputs resolved by
     * {@code resolver} (latest, or as-of one instant — the same code
     * either way, so the two cannot skew; derived inputs recurse).
     * Any missing or stale input makes the derived feature
     * unavailable: computing from a substituted default would
     * fabricate a value that looks real. A transformation that
     * throws, or returns a value that does not fit the declared type,
     * is likewise unavailable rather than fatal — vector assembly
     * substitutes the declared default and names it as defaulted, so
     * one bad derivation cannot take down the whole view. The result
     * is timestamped by the newest input that fed it.
     */
    private Optional<FeatureValue> computeDerived(
            DerivedFeature feature, Function<String, Optional<FeatureValue>> resolver) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        Instant newestInput = null;
        for (String input : feature.inputs()) {
            Optional<FeatureValue> resolved = resolver.apply(input);
            if (resolved.isEmpty()) {
                return Optional.empty();
            }
            inputs.put(input, resolved.get().value());
            if (newestInput == null || resolved.get().eventTime().isAfter(newestInput)) {
                newestInput = resolved.get().eventTime();
            }
        }
        Object computed;
        try {
            computed = feature.definition().type().normalize(
                    feature.name(),
                    feature.transformation().apply(Collections.unmodifiableMap(inputs)));
            // A computed value outside the declared domain is just as
            // unusable as an ingested one: unavailable, so assembly
            // substitutes the default and names it as defaulted.
            feature.definition().constraints().check(feature.name(), computed);
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
        return Optional.of(new FeatureValue(computed, newestInput));
    }

    /**
     * Assembles a feature vector for serving at {@code now}: each
     * requested feature's online value, or its declared default when
     * missing or stale. The result names every defaulted entry, so a
     * model (or a human) can tell real values from substitutes.
     */
    public FeatureVector vector(String entityId, List<String> featureNames, Instant now) {
        return inReadLock(() -> vectorLocked(entityId, featureNames, now));
    }

    private FeatureVector vectorLocked(String entityId, List<String> featureNames, Instant now) {
        Objects.requireNonNull(featureNames, "featureNames");
        return assemble(entityId, featureNames, now);
    }

    /**
     * Point-in-time vector: the same assembly as {@link #vector}, but
     * every feature read as of {@code instant} — the training-row twin
     * of the served vector, built by the identical code path so the
     * two cannot skew.
     */
    public FeatureVector vectorAsOf(String entityId, List<String> featureNames, Instant instant) {
        return inReadLock(() -> vectorAsOfLocked(entityId, featureNames, instant));
    }

    private FeatureVector vectorAsOfLocked(String entityId, List<String> featureNames, Instant instant) {
        Objects.requireNonNull(featureNames, "featureNames");
        return assemble(entityId, featureNames, instant);
    }

    /** Serves exactly the features of {@code view}, in view order. */
    public FeatureVector vector(String entityId, FeatureView view, Instant now) {
        return inReadLock(() -> vectorLocked(entityId, view, now));
    }

    private FeatureVector vectorLocked(String entityId, FeatureView view, Instant now) {
        Objects.requireNonNull(view, "view");
        return assemble(entityId, view.features(), now);
    }

    /** The point-in-time twin of {@link #vector(String, FeatureView, Instant)}. */
    public FeatureVector vectorAsOf(String entityId, FeatureView view, Instant instant) {
        return inReadLock(() -> vectorAsOfLocked(entityId, view, instant));
    }

    private FeatureVector vectorAsOfLocked(String entityId, FeatureView view, Instant instant) {
        Objects.requireNonNull(view, "view");
        return assemble(entityId, view.features(), instant);
    }

    /**
     * Serves a pinned view version by name — what a deployed model
     * calls. An unpublished name or version throws rather than
     * silently serving some other feature set.
     */
    public FeatureVector vector(String entityId, String viewName, int version, Instant now) {
        return inReadLock(() -> vectorLocked(entityId, viewName, version, now));
    }

    private FeatureVector vectorLocked(String entityId, String viewName, int version, Instant now) {
        return assemble(entityId, requireView(viewName, version).features(), now);
    }

    /** The point-in-time twin of the pinned-version {@link #vector}. */
    public FeatureVector vectorAsOf(String entityId, String viewName, int version, Instant instant) {
        return inReadLock(() -> vectorAsOfLocked(entityId, viewName, version, instant));
    }

    private FeatureVector vectorAsOfLocked(String entityId, String viewName, int version, Instant instant) {
        return assemble(entityId, requireView(viewName, version).features(), instant);
    }

    // ------------------------------------------------------- batch scoring

    /**
     * Scores a batch of entities at one instant: every row assembled
     * by the identical path as {@link #vector}, so a batch row and a
     * served vector for the same entity at the same instant cannot
     * disagree. Rows come back in the order the entities were
     * supplied.
     *
     * <p>The batch is validated whole before any row is assembled:
     * an empty entity list, a blank or duplicate entity id, an empty
     * or duplicate feature list, or an unknown feature refuses the
     * run outright. Scoring half a batch and failing midway — or
     * silently scoring one entity twice — would corrupt whatever
     * consumes the rows far worse than a clean refusal. An entity
     * the store has never seen is not an error: it scores as a fully
     * defaulted row, named as such, exactly as single serving does.
     */
    public BatchScoreResult batchScore(List<String> entityIds,
            List<String> featureNames, Instant at) {
        return inReadLock(() -> batchScoreLocked(entityIds, featureNames, at));
    }

    private BatchScoreResult batchScoreLocked(List<String> entityIds,
            List<String> featureNames, Instant at) {
        return buildBatchScore("", entityIds, featureNames, at);
    }

    /** Scores a batch against exactly the features of {@code view}. */
    public BatchScoreResult batchScore(List<String> entityIds,
            FeatureView view, Instant at) {
        return inReadLock(() -> batchScoreLocked(entityIds, view, at));
    }

    private BatchScoreResult batchScoreLocked(List<String> entityIds,
            FeatureView view, Instant at) {
        Objects.requireNonNull(view, "view");
        return buildBatchScore(view.id(), entityIds, view.features(), at);
    }

    /**
     * Scores a batch against a pinned view version — what a nightly
     * scoring job calls. An unpublished name or version throws
     * rather than silently scoring against some other feature set.
     */
    public BatchScoreResult batchScore(List<String> entityIds,
            String viewName, int version, Instant at) {
        return inReadLock(() -> batchScoreLocked(entityIds, viewName, version, at));
    }

    private BatchScoreResult batchScoreLocked(List<String> entityIds,
            String viewName, int version, Instant at) {
        FeatureView view = requireView(viewName, version);
        return buildBatchScore(view.id(), entityIds, view.features(), at);
    }

    private BatchScoreResult buildBatchScore(String viewId,
            List<String> entityIds, List<String> featureNames, Instant at) {
        Objects.requireNonNull(entityIds, "entityIds");
        Objects.requireNonNull(featureNames, "featureNames");
        Objects.requireNonNull(at, "at");
        if (entityIds.isEmpty()) {
            throw new IllegalArgumentException(
                    "a batch score needs at least one entity");
        }
        Set<String> seenEntities = new LinkedHashSet<>();
        for (String entityId : entityIds) {
            if (entityId == null || entityId.isBlank()) {
                throw new IllegalArgumentException(
                        "entity id must not be blank");
            }
            if (!seenEntities.add(entityId)) {
                throw new IllegalArgumentException(
                        "duplicate entity '" + entityId
                                + "' in batch (scoring it twice would"
                                + " double-count it downstream)");
            }
        }
        if (featureNames.isEmpty()) {
            throw new IllegalArgumentException(
                    "a batch score needs at least one feature");
        }
        Set<String> seenFeatures = new LinkedHashSet<>();
        for (String featureName : featureNames) {
            if (!seenFeatures.add(featureName)) {
                throw new IllegalArgumentException(
                        "duplicate feature '" + featureName + "' in batch");
            }
            requireDefinition(featureName);
        }
        List<BatchScoreRow> rows = new ArrayList<>();
        for (String entityId : entityIds) {
            rows.add(new BatchScoreRow(entityId,
                    assemble(entityId, featureNames, at)));
        }
        return new BatchScoreResult(viewId, at, featureNames, rows);
    }

    private FeatureVector assemble(String entityId, List<String> featureNames, Instant instant) {
        Objects.requireNonNull(instant, "instant");
        Map<String, Object> values = new LinkedHashMap<>();
        Set<String> defaulted = new LinkedHashSet<>();
        for (String featureName : featureNames) {
            FeatureDef def = requireDefinition(featureName);
            Optional<FeatureValue> served = asOf(entityId, featureName, instant);
            if (served.isPresent()) {
                values.put(featureName, served.get().value());
            } else {
                values.put(featureName, def.defaultValue());
                defaulted.add(featureName);
            }
        }
        return new FeatureVector(
                Collections.unmodifiableMap(values),
                Collections.unmodifiableSet(defaulted));
    }

    // -------------------------------------------------- serving explanation

    /**
     * Explains the vector {@link #vector} would serve this entity at
     * {@code at}: every entry's status, the event behind it, its age
     * against the TTL, and — for a derived feature — the explanation
     * of every input, recursively, so the input that kept it from
     * being fresh is named. Judged by the same rules as serving and
     * freshness (future values invisible, exactly one TTL old still
     * fresh, a derived feature inherits its inputs), so the
     * explanation's vector is identical to the served vector and its
     * statuses match the freshness buckets at the same instant; it
     * only adds the reasons. An unknown entity explains as every
     * entry missing, exactly as it would serve. The feature list
     * must be non-empty, without duplicates, and every name
     * registered — an explanation of a typo must not read as
     * "missing".
     */
    public VectorExplanation explain(
            String entityId, List<String> featureNames, Instant at) {
        return inReadLock(() -> explainLocked(entityId, featureNames, at));
    }

    private VectorExplanation explainLocked(
            String entityId, List<String> featureNames, Instant at) {
        return buildExplanation(entityId, "",
                checkedFeatureNames(featureNames, "vector explanation"), at);
    }

    /** Explains exactly {@code view}'s features, in view order. */
    public VectorExplanation explain(
            String entityId, FeatureView view, Instant at) {
        return inReadLock(() -> explainLocked(entityId, view, at));
    }

    private VectorExplanation explainLocked(
            String entityId, FeatureView view, Instant at) {
        Objects.requireNonNull(view, "view");
        return buildExplanation(entityId, view.id(), view.features(), at);
    }

    /**
     * Explains a pinned view version by name — what a deployed model
     * was actually served, and why. An unpublished name or version
     * throws rather than silently explaining some other feature set.
     */
    public VectorExplanation explain(
            String entityId, String viewName, int version, Instant at) {
        return inReadLock(() -> explainLocked(entityId, viewName, version, at));
    }

    private VectorExplanation explainLocked(
            String entityId, String viewName, int version, Instant at) {
        FeatureView view = requireView(viewName, version);
        return buildExplanation(entityId, view.id(), view.features(), at);
    }

    /** Explains one feature's entry for one entity at {@code at}. */
    public FeatureExplanation explain(
            String entityId, String featureName, Instant at) {
        return inReadLock(() -> explainOneLocked(entityId, featureName, at));
    }

    private FeatureExplanation explainOneLocked(
            String entityId, String featureName, Instant at) {
        requireEntityId(entityId);
        Objects.requireNonNull(at, "at");
        return explainEntry(entityId, featureName, at);
    }

    private VectorExplanation buildExplanation(
            String entityId, String viewId, List<String> featureNames, Instant at) {
        requireEntityId(entityId);
        Objects.requireNonNull(at, "at");
        List<FeatureExplanation> entries = new ArrayList<>(featureNames.size());
        for (String featureName : featureNames) {
            entries.add(explainEntry(entityId, featureName, at));
        }
        return new VectorExplanation(entityId, viewId, at, entries);
    }

    /**
     * Judges one entry by the serving rules. A derived feature is
     * computed here, from its inputs' explanations, rather than via
     * {@link #asOf}: the same normalize-and-domain-check
     * {@link #computeDerived} applies, but the failure reason is
     * captured for the detail sentence instead of swallowed — that
     * reason is the difference between "unavailable" and a shrug.
     */
    private FeatureExplanation explainEntry(
            String entityId, String featureName, Instant at) {
        FeatureDef def = requireDefinition(featureName);
        boolean deprecated = deprecations.containsKey(featureName);
        DerivedFeature feature = derived.get(featureName);
        if (feature != null) {
            return explainDerived(entityId, feature, deprecated, at);
        }
        NavigableMap<Instant, Object> values = valuesFor(entityId, featureName);
        Map.Entry<Instant, Object> entry =
                values == null ? null : values.floorEntry(at);
        if (entry == null) {
            Instant next = values == null ? null : values.higherKey(at);
            String detail = next == null
                    ? "no value recorded at or before " + at
                            + "; default served"
                    : "no value recorded at or before " + at
                            + "; the earliest recorded value is in the future at "
                            + next + " and stays invisible to this read"
                            + "; default served";
            return new FeatureExplanation(
                    featureName, ExplanationStatus.MISSING,
                    def.defaultValue(), null, def.defaultValue(),
                    false, deprecated, null, null, def.ttl(), null, next,
                    detail, List.of());
        }
        Instant eventTime = entry.getKey();
        Duration age = Duration.between(eventTime, at);
        Instant expiresAt = def.ttl() == null ? null : eventTime.plus(def.ttl());
        boolean stale = def.ttl() != null && age.compareTo(def.ttl()) > 0;
        String detail;
        if (stale) {
            detail = "value recorded at " + eventTime + " is "
                    + humanDuration(age) + " old, past the "
                    + humanDuration(def.ttl()) + " TTL (expired at "
                    + expiresAt + "); default served";
        } else if (def.ttl() == null) {
            detail = "served the value recorded at " + eventTime
                    + "; no TTL, never goes stale";
        } else {
            detail = "served the value recorded at " + eventTime + ", "
                    + humanDuration(age) + " old, inside the "
                    + humanDuration(def.ttl()) + " TTL";
        }
        return new FeatureExplanation(
                featureName,
                stale ? ExplanationStatus.STALE : ExplanationStatus.FRESH,
                stale ? def.defaultValue() : entry.getValue(),
                entry.getValue(), def.defaultValue(),
                false, deprecated, eventTime, age, def.ttl(), expiresAt, null,
                detail, List.of());
    }

    private FeatureExplanation explainDerived(
            String entityId, DerivedFeature feature, boolean deprecated, Instant at) {
        FeatureDef def = feature.definition();
        List<FeatureExplanation> inputs = new ArrayList<>(feature.inputs().size());
        for (String input : feature.inputs()) {
            inputs.add(explainEntry(entityId, input, at));
        }
        List<FeatureExplanation> blocking = inputs.stream()
                .filter(FeatureExplanation::defaulted).toList();
        // Expiry is the earliest input expiry — the limiting input —
        // and only exists when every input exists; a missing input
        // has no expiry to inherit.
        Instant expiresAt = null;
        if (inputs.stream().noneMatch(
                input -> input.status() == ExplanationStatus.MISSING)) {
            for (FeatureExplanation input : inputs) {
                if (input.expiresAt() != null
                        && (expiresAt == null
                                || input.expiresAt().isBefore(expiresAt))) {
                    expiresAt = input.expiresAt();
                }
            }
        }
        if (!blocking.isEmpty()) {
            // Same inheritance as the freshness buckets: missing
            // outranks stale, stale outranks unavailable.
            ExplanationStatus status = blocking.stream().anyMatch(
                    input -> input.status() == ExplanationStatus.MISSING)
                    ? ExplanationStatus.MISSING
                    : blocking.stream().anyMatch(
                            input -> input.status() == ExplanationStatus.STALE)
                            ? ExplanationStatus.STALE
                            : ExplanationStatus.UNAVAILABLE;
            String culprits = blocking.stream()
                    .map(input -> input.feature() + " ("
                            + input.status().wireName() + ")")
                    .collect(Collectors.joining(", "));
            return new FeatureExplanation(
                    feature.name(), status,
                    def.defaultValue(), null, def.defaultValue(),
                    true, deprecated, null, null, null, expiresAt, null,
                    "input(s) " + culprits + " not fresh; default served "
                            + "instead of computing from substitutes",
                    inputs);
        }
        Map<String, Object> resolved = new LinkedHashMap<>();
        Instant newestInput = null;
        for (FeatureExplanation input : inputs) {
            resolved.put(input.feature(), input.value());
            if (newestInput == null || input.eventTime().isAfter(newestInput)) {
                newestInput = input.eventTime();
            }
        }
        Object computed;
        try {
            computed = def.type().normalize(feature.name(),
                    feature.transformation()
                            .apply(Collections.unmodifiableMap(resolved)));
            def.constraints().check(feature.name(), computed);
        } catch (RuntimeException failure) {
            String reason = failure.getMessage() == null
                    ? failure.getClass().getSimpleName()
                    : failure.getMessage();
            return new FeatureExplanation(
                    feature.name(), ExplanationStatus.UNAVAILABLE,
                    def.defaultValue(), null, def.defaultValue(),
                    true, deprecated, null, null, null, expiresAt, null,
                    "inputs fresh but the transformation failed: " + reason
                            + "; default served",
                    inputs);
        }
        return new FeatureExplanation(
                feature.name(), ExplanationStatus.FRESH,
                computed, computed, def.defaultValue(),
                true, deprecated, newestInput,
                Duration.between(newestInput, at), null, expiresAt, null,
                "computed from " + inputs.size() + " fresh input(s); "
                        + "newest input recorded at " + newestInput,
                inputs);
    }

    /** {@code 17d}, {@code 7d}, {@code 2d 3h}, {@code 45m} — detail text only. */
    private static String humanDuration(Duration duration) {
        long seconds = duration.getSeconds();
        if (seconds == 0) {
            return duration.isZero() ? "0s" : duration.toString();
        }
        long days = seconds / 86_400;
        long hours = seconds % 86_400 / 3_600;
        long minutes = seconds % 3_600 / 60;
        long rest = seconds % 60;
        StringBuilder out = new StringBuilder();
        if (days > 0) {
            out.append(days).append('d');
        }
        if (hours > 0) {
            out.append(out.isEmpty() ? "" : " ").append(hours).append('h');
        }
        if (minutes > 0 && days == 0) {
            out.append(out.isEmpty() ? "" : " ").append(minutes).append('m');
        }
        if (rest > 0 && days == 0 && hours == 0) {
            out.append(out.isEmpty() ? "" : " ").append(rest).append('s');
        }
        return out.toString();
    }


    // -------------------------------------------------------------- diff

    /**
     * What changed in one entity's vector between {@code from} and
     * {@code to}: every entry's served value and status at both
     * instants, classified by {@link ChangeKind}. Both sides are
     * judged by the explanation path — the same judgement serving
     * and freshness use — under one read lock, so the pair describes
     * one store state and cannot disagree with the vectors served at
     * those instants: a value that aged out between them reads
     * {@link ChangeKind#BECAME_DEFAULTED} even though nothing was
     * ingested, and a same-value refresh reads unchanged with
     * {@link FeatureChange#refreshed()} set. Point-in-time at both
     * ends, so a value recorded after {@code to} is invisible to the
     * comparison. {@code from} after {@code to} throws rather than
     * silently reversing before and after; equal instants report
     * every entry unchanged. An unknown entity diffs as
     * still-defaulted everywhere, exactly as it would serve; the
     * feature list must be non-empty, without duplicates, and every
     * name registered.
     */
    public VectorDiff diff(String entityId, List<String> featureNames,
            Instant from, Instant to) {
        return inReadLock(() -> diffLocked(entityId, "",
                checkedFeatureNames(featureNames, "vector diff"), from, to));
    }

    /** Diffs exactly {@code view}'s features, in view order. */
    public VectorDiff diff(String entityId, FeatureView view,
            Instant from, Instant to) {
        return inReadLock(() -> {
            Objects.requireNonNull(view, "view");
            return diffLocked(entityId, view.id(), view.features(), from, to);
        });
    }

    /**
     * Diffs a pinned view version by name — what a deployed model's
     * inputs did between two predictions. An unpublished name or
     * version throws rather than silently diffing some other
     * feature set.
     */
    public VectorDiff diff(String entityId, String viewName, int version,
            Instant from, Instant to) {
        return inReadLock(() -> {
            FeatureView view = requireView(viewName, version);
            return diffLocked(entityId, view.id(), view.features(), from, to);
        });
    }

    private VectorDiff diffLocked(String entityId, String viewId,
            List<String> featureNames, Instant from, Instant to) {
        requireEntityId(entityId);
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (to.isBefore(from)) {
            throw new IllegalArgumentException(
                    "diff instants must satisfy from <= to, got " + from
                            + " -> " + to + "; before/after is the"
                            + " meaning of the report, so a reversed"
                            + " pair is refused, not swapped");
        }
        List<FeatureChange> changes = new ArrayList<>(featureNames.size());
        for (String featureName : featureNames) {
            changes.add(FeatureChange.between(
                    explainEntry(entityId, featureName, from),
                    explainEntry(entityId, featureName, to)));
        }
        return new VectorDiff(entityId, viewId, from, to, changes);
    }

    // ---------------------------------------------------------- timeline

    /**
     * The full observed timeline of one feature for one entity,
     * oldest first — every value serving could ever have returned,
     * when each stopped serving, and the stale gaps between an
     * ageing-out and the next arrival. Only observed values appear;
     * a default is never an entry. An unknown entity has an empty
     * timeline, exactly as it serves fully defaulted, while an
     * unknown feature throws rather than reading as "no data". A
     * deprecated feature's timeline still reads: retirement stops
     * new data, not history.
     */
    public FeatureTimeline timeline(String entityId, String featureName) {
        return timeline(entityId, featureName, null, null, 0);
    }

    /**
     * The timeline entries whose event time falls in
     * {@code [from, to)} (either bound null for unbounded), keeping
     * only the newest {@code limit} of them when {@code limit} is
     * positive ({@code 0} keeps all). Truncation is stated on the
     * result via {@link FeatureTimeline#totalMatching()}, never
     * silent.
     */
    public FeatureTimeline timeline(
            String entityId, String featureName,
            Instant from, Instant to, int limit) {
        return inReadLock(() -> timelineLocked(entityId, featureName, from, to, limit));
    }

    private FeatureTimeline timelineLocked(
            String entityId, String featureName,
            Instant from, Instant to, int limit) {
        requireEntityId(entityId);
        FeatureDef def = requireDefinition(featureName);
        if (from != null && to != null && !to.isAfter(from)) {
            throw new IllegalArgumentException(
                    "timeline window must satisfy from < to, got ["
                            + from + ", " + to + ")");
        }
        if (limit < 0) {
            throw new IllegalArgumentException(
                    "timeline limit must not be negative (0 keeps all), got " + limit);
        }
        List<TimelineEntry> all = derived.containsKey(featureName)
                ? derivedTimelineEntries(entityId, featureName)
                : rawTimelineEntries(entityId, featureName, def);
        List<TimelineEntry> matching = all.stream()
                .filter(entry -> from == null || !entry.eventTime().isBefore(from))
                .filter(entry -> to == null || entry.eventTime().isBefore(to))
                .toList();
        List<TimelineEntry> kept = limit > 0 && matching.size() > limit
                ? matching.subList(matching.size() - limit, matching.size())
                : matching;
        return new FeatureTimeline(
                entityId, featureName,
                derived.containsKey(featureName),
                deprecations.containsKey(featureName),
                from, to, matching.size(), kept);
    }

    /** Every recorded value of a raw feature, oldest first. */
    private List<TimelineEntry> rawTimelineEntries(
            String entityId, String featureName, FeatureDef def) {
        NavigableMap<Instant, Object> values = valuesFor(entityId, featureName);
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<TimelineEntry> entries = new ArrayList<>(values.size());
        for (Map.Entry<Instant, Object> entry : values.entrySet()) {
            entries.add(new TimelineEntry(
                    entry.getKey(),
                    entry.getValue(),
                    values.higherKey(entry.getKey()),
                    def.ttl() == null ? null : entry.getKey().plus(def.ttl())));
        }
        return entries;
    }

    /**
     * A derived feature has no stored history, so its timeline is
     * reconstructed from the only instants its served value can
     * change: event times of its transitive raw inputs for this
     * entity. At each such instant the feature is judged by the
     * explanation path — the same rules as serving — and an entry
     * is kept exactly when serving would have returned a computed
     * value then. A change point where an input is missing/stale
     * or the transformation fails keeps no entry (a default is
     * never an entry), but it still ends the previous entry's
     * serving span, so {@code servesAt} never claims a value
     * serving had already stopped returning. {@code freshThrough}
     * is the limiting input's expiry, inherited as in explanation;
     * a same-value recomputation is kept, because the refresh
     * extends how long the value stays fresh.
     */
    private List<TimelineEntry> derivedTimelineEntries(
            String entityId, String featureName) {
        java.util.Set<String> rawInputs = new LinkedHashSet<>();
        collectRawInputs(featureName, rawInputs);
        java.util.TreeSet<Instant> changePoints = new java.util.TreeSet<>();
        for (String raw : rawInputs) {
            NavigableMap<Instant, Object> values = valuesFor(entityId, raw);
            if (values != null) {
                changePoints.addAll(values.keySet());
            }
        }
        List<Instant> points = List.copyOf(changePoints);
        List<TimelineEntry> entries = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            Instant at = points.get(i);
            FeatureExplanation judged = explainEntry(entityId, featureName, at);
            if (judged.status() != ExplanationStatus.FRESH) {
                continue;
            }
            entries.add(new TimelineEntry(
                    at,
                    judged.value(),
                    i + 1 < points.size() ? points.get(i + 1) : null,
                    judged.expiresAt()));
        }
        return entries;
    }

    /** Transitive raw inputs of a feature, in first-seen order. */
    private void collectRawInputs(String featureName, java.util.Set<String> out) {
        DerivedFeature feature = derived.get(featureName);
        if (feature == null) {
            out.add(featureName);
            return;
        }
        for (String input : feature.inputs()) {
            collectRawInputs(input, out);
        }
    }

    // --------------------------------------------------- freshness monitoring

    /**
     * Freshness of every registered feature across every known entity
     * at {@code at}, in registration order. Point-in-time like
     * {@link #asOf}: future values are invisible, a value exactly one
     * TTL old is fresh, and a derived feature inherits its inputs'
     * buckets — so the report says exactly where serving at that
     * instant would substitute defaults, and why.
     */
    public FreshnessReport freshness(Instant at) {
        return inReadLock(() -> freshnessLocked(at));
    }

    private FreshnessReport freshnessLocked(Instant at) {
        return buildFreshnessReport("", featureNames(), at);
    }

    /** Freshness of the named features, in the order given. */
    public FreshnessReport freshness(List<String> featureNames, Instant at) {
        return inReadLock(() -> freshnessLocked(featureNames, at));
    }

    private FreshnessReport freshnessLocked(List<String> featureNames, Instant at) {
        return buildFreshnessReport(
                "", checkedFeatureNames(featureNames, "freshness report"), at);
    }

    /** Freshness of one feature across every known entity at {@code at}. */
    public FeatureFreshness freshness(String featureName, Instant at) {
        return inReadLock(() -> freshnessLocked(featureName, at));
    }

    private FeatureFreshness freshnessLocked(String featureName, Instant at) {
        Objects.requireNonNull(at, "at");
        return freshnessRow(featureName, at);
    }

    /** Freshness of exactly {@code view}'s features, in view order. */
    public FreshnessReport freshness(FeatureView view, Instant at) {
        return inReadLock(() -> freshnessLocked(view, at));
    }

    private FreshnessReport freshnessLocked(FeatureView view, Instant at) {
        Objects.requireNonNull(view, "view");
        return buildFreshnessReport(view.id(), view.features(), at);
    }

    /**
     * Freshness of a pinned view version by name — what a deployed
     * model is actually being served. An unpublished name or version
     * throws rather than silently reporting some other feature set.
     */
    public FreshnessReport freshness(String viewName, int version, Instant at) {
        return inReadLock(() -> freshnessLocked(viewName, version, at));
    }

    private FreshnessReport freshnessLocked(String viewName, int version, Instant at) {
        FeatureView view = requireView(viewName, version);
        return buildFreshnessReport(view.id(), view.features(), at);
    }

    private FreshnessReport buildFreshnessReport(
            String viewId, List<String> featureNames, Instant at) {
        Objects.requireNonNull(at, "at");
        List<FeatureFreshness> rows = new ArrayList<>(featureNames.size());
        for (String featureName : featureNames) {
            rows.add(freshnessRow(featureName, at));
        }
        return new FreshnessReport(at, viewId, history.size(), rows);
    }

    private FeatureFreshness freshnessRow(String featureName, Instant at) {
        FeatureDef def = requireDefinition(featureName);
        List<String> entityIds = new ArrayList<>(history.keySet());
        Collections.sort(entityIds);
        int fresh = 0;
        int stale = 0;
        int missing = 0;
        int unavailable = 0;
        List<String> staleIds = new ArrayList<>();
        List<String> missingIds = new ArrayList<>();
        List<String> unavailableIds = new ArrayList<>();
        List<Instant> effectiveEvents = new ArrayList<>();
        for (String entityId : entityIds) {
            EntityFreshness judged = classify(entityId, featureName, at);
            switch (judged.bucket()) {
                case FRESH -> {
                    fresh++;
                    effectiveEvents.add(judged.effectiveEvent());
                }
                case STALE -> {
                    stale++;
                    staleIds.add(entityId);
                    effectiveEvents.add(judged.effectiveEvent());
                }
                case MISSING -> {
                    missing++;
                    missingIds.add(entityId);
                }
                case UNAVAILABLE -> {
                    unavailable++;
                    unavailableIds.add(entityId);
                }
            }
        }
        Instant newest = null;
        Instant oldest = null;
        Duration medianAge = null;
        Duration maxAge = null;
        if (!effectiveEvents.isEmpty()) {
            Collections.sort(effectiveEvents);
            oldest = effectiveEvents.get(0);
            newest = effectiveEvents.get(effectiveEvents.size() - 1);
            List<Duration> ages = new ArrayList<>(effectiveEvents.size());
            for (Instant event : effectiveEvents) {
                ages.add(Duration.between(event, at));
            }
            Collections.sort(ages);
            int middle = ages.size() / 2;
            medianAge = ages.size() % 2 == 1
                    ? ages.get(middle)
                    : ages.get(middle - 1).plus(ages.get(middle)).dividedBy(2);
            maxAge = ages.get(ages.size() - 1);
        }
        return new FeatureFreshness(
                featureName, derived.containsKey(featureName), def.ttl(),
                entityIds.size(), fresh, stale, missing, unavailable,
                newest, oldest, medianAge, maxAge,
                staleIds, missingIds, unavailableIds);
    }

    private enum Bucket {
        FRESH, STALE, MISSING, UNAVAILABLE
    }

    /** One entity's bucket; {@code effectiveEvent} set when present. */
    private record EntityFreshness(Bucket bucket, Instant effectiveEvent) {
    }

    /**
     * Judges one entity's feature at {@code at} by the same rules
     * serving uses, so the buckets cannot disagree with what
     * {@link #asOf} would return: fresh exactly when a real value is
     * served. A derived feature inherits its inputs' buckets
     * (missing, then stale, then unavailable) and its effective
     * event is the oldest input's — the limiting input.
     */
    private EntityFreshness classify(String entityId, String featureName, Instant at) {
        DerivedFeature feature = derived.get(featureName);
        if (feature != null) {
            boolean anyStale = false;
            boolean anyUnavailable = false;
            Instant oldestInput = null;
            for (String input : feature.inputs()) {
                EntityFreshness judged = classify(entityId, input, at);
                switch (judged.bucket()) {
                    case MISSING -> {
                        return new EntityFreshness(Bucket.MISSING, null);
                    }
                    case STALE -> anyStale = true;
                    case UNAVAILABLE -> anyUnavailable = true;
                    case FRESH -> {
                    }
                }
                if (judged.effectiveEvent() != null
                        && (oldestInput == null
                                || judged.effectiveEvent().isBefore(oldestInput))) {
                    oldestInput = judged.effectiveEvent();
                }
            }
            if (anyStale) {
                return new EntityFreshness(Bucket.STALE, oldestInput);
            }
            if (anyUnavailable || asOf(entityId, featureName, at).isEmpty()) {
                // Inputs fresh but nothing served: the transformation
                // threw or returned a value outside the declared type.
                return new EntityFreshness(Bucket.UNAVAILABLE, null);
            }
            return new EntityFreshness(Bucket.FRESH, oldestInput);
        }
        NavigableMap<Instant, Object> values = valuesFor(entityId, featureName);
        Map.Entry<Instant, Object> entry =
                values == null ? null : values.floorEntry(at);
        if (entry == null) {
            return new EntityFreshness(Bucket.MISSING, null);
        }
        FeatureDef def = definitions.get(featureName);
        boolean stale = def.ttl() != null
                && Duration.between(entry.getKey(), at).compareTo(def.ttl()) > 0;
        return new EntityFreshness(stale ? Bucket.STALE : Bucket.FRESH, entry.getKey());
    }

    // --------------------------------------------------- expiry forecast

    /**
     * Expiry forecast for every registered feature across every
     * known entity: which values fresh at {@code at} stop being
     * fresh before {@code at + horizon} if nothing new is ingested,
     * in registration order. Judged through the same explanation
     * path serving uses, so an entry is listed exactly when it is
     * fresh now and its expiry falls in the half-open horizon — an
     * entry expiring exactly at the horizon end is still fresh then
     * and is not counted, which makes the projected fresh count
     * agree with a freshness report at the horizon end (assuming no
     * future-dated values become visible meanwhile; those stay
     * invisible to this point-in-time read and never rescue an
     * entry in the forecast).
     */
    public ExpiryForecast expiryForecast(Instant at, Duration horizon) {
        return inReadLock(() -> expiryForecastLocked(at, horizon));
    }

    private ExpiryForecast expiryForecastLocked(Instant at, Duration horizon) {
        return buildExpiryForecast("", featureNames(), at, horizon);
    }

    /** Expiry forecast for the named features, in the order given. */
    public ExpiryForecast expiryForecast(
            List<String> featureNames, Instant at, Duration horizon) {
        return inReadLock(() -> expiryForecastLocked(featureNames, at, horizon));
    }

    private ExpiryForecast expiryForecastLocked(
            List<String> featureNames, Instant at, Duration horizon) {
        return buildExpiryForecast("",
                checkedFeatureNames(featureNames, "expiry forecast"), at, horizon);
    }

    /** Expiry forecast for one feature across every known entity. */
    public FeatureExpiry expiry(String featureName, Instant at, Duration horizon) {
        return inReadLock(() -> expiryLocked(featureName, at, horizon));
    }

    private FeatureExpiry expiryLocked(
            String featureName, Instant at, Duration horizon) {
        requireHorizon(at, horizon);
        return expiryRow(featureName, at, horizon);
    }

    /** Expiry forecast for exactly {@code view}'s features, in view order. */
    public ExpiryForecast expiryForecast(
            FeatureView view, Instant at, Duration horizon) {
        return inReadLock(() -> expiryForecastLocked(view, at, horizon));
    }

    private ExpiryForecast expiryForecastLocked(
            FeatureView view, Instant at, Duration horizon) {
        Objects.requireNonNull(view, "view");
        return buildExpiryForecast(view.id(), view.features(), at, horizon);
    }

    /**
     * Expiry forecast for a pinned view version by name — what a
     * deployed model is about to lose. An unpublished name or
     * version throws rather than silently forecasting some other
     * feature set.
     */
    public ExpiryForecast expiryForecast(
            String viewName, int version, Instant at, Duration horizon) {
        return inReadLock(() -> expiryForecastLocked(viewName, version, at, horizon));
    }

    private ExpiryForecast expiryForecastLocked(
            String viewName, int version, Instant at, Duration horizon) {
        FeatureView view = requireView(viewName, version);
        return buildExpiryForecast(view.id(), view.features(), at, horizon);
    }

    private ExpiryForecast buildExpiryForecast(
            String viewId, List<String> featureNames, Instant at, Duration horizon) {
        requireHorizon(at, horizon);
        List<FeatureExpiry> rows = new ArrayList<>(featureNames.size());
        for (String featureName : featureNames) {
            rows.add(expiryRow(featureName, at, horizon));
        }
        return new ExpiryForecast(at, horizon, viewId, history.size(), rows);
    }

    private static void requireHorizon(Instant at, Duration horizon) {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(horizon, "horizon");
        if (horizon.isNegative()) {
            throw new IllegalArgumentException(
                    "horizon must not be negative, got " + horizon);
        }
    }

    private FeatureExpiry expiryRow(String featureName, Instant at, Duration horizon) {
        requireDefinition(featureName);
        Instant horizonEnd = at.plus(horizon);
        List<String> entityIds = new ArrayList<>(history.keySet());
        Collections.sort(entityIds);
        int fresh = 0;
        int neverExpires = 0;
        int defaulted = 0;
        List<ExpiringEntry> entries = new ArrayList<>();
        for (String entityId : entityIds) {
            // The explanation path, not a second staleness rule: the
            // forecast cannot disagree with serving about what is
            // fresh now or when it stops being fresh.
            FeatureExplanation entry = explainEntry(entityId, featureName, at);
            if (entry.status() != ExplanationStatus.FRESH) {
                defaulted++;
                continue;
            }
            fresh++;
            if (entry.expiresAt() == null) {
                neverExpires++;
            } else if (entry.expiresAt().isBefore(horizonEnd)) {
                FeatureExplanation limiting = limitingInput(entry);
                entries.add(new ExpiringEntry(
                        entityId, featureName, entry.derived(),
                        limiting.feature(), limiting.eventTime(),
                        entry.expiresAt(),
                        Duration.between(at, entry.expiresAt())));
            }
        }
        entries.sort(java.util.Comparator
                .comparing(ExpiringEntry::expiresAt)
                .thenComparing(ExpiringEntry::entityId));
        return new FeatureExpiry(
                featureName, derived.containsKey(featureName),
                entityIds.size(), fresh, entries.size(), neverExpires,
                defaulted, entries);
    }

    /**
     * The raw input whose expiry limits a fresh derived entry: the
     * earliest input expiry, followed recursively so a chain names
     * the raw feature to refresh, not an intermediate. Ties keep
     * declaration order. Only called when an expiry exists.
     */
    private static FeatureExplanation limitingInput(FeatureExplanation entry) {
        FeatureExplanation limiting = null;
        for (FeatureExplanation input : entry.inputs()) {
            if (input.expiresAt() != null && (limiting == null
                    || input.expiresAt().isBefore(limiting.expiresAt()))) {
                limiting = input;
            }
        }
        return limiting == null ? entry : limitingInput(limiting);
    }

    // ------------------------------------------------- availability report

    /**
     * Availability of every registered feature across every known
     * entity over the window {@code [from, to)}, in registration
     * order: freshness integrated over time instead of sampled at
     * one instant, so an outage that recovered before the next
     * freshness check is still measured. Judged by the same
     * classification serving uses, at every point of the window —
     * the status can only change where a value lands or a TTL runs
     * out, so the window is cut at exactly those instants and each
     * stretch is judged once, exactly, never sampled.
     */
    public AvailabilityReport availability(Instant from, Instant to) {
        return inReadLock(() -> availabilityLocked(from, to));
    }

    private AvailabilityReport availabilityLocked(Instant from, Instant to) {
        return buildAvailabilityReport("", featureNames(), from, to);
    }

    /** Availability of the named features, in the order given. */
    public AvailabilityReport availability(
            List<String> featureNames, Instant from, Instant to) {
        return inReadLock(() -> availabilityLocked(featureNames, from, to));
    }

    private AvailabilityReport availabilityLocked(
            List<String> featureNames, Instant from, Instant to) {
        return buildAvailabilityReport("",
                checkedFeatureNames(featureNames, "availability report"),
                from, to);
    }

    /** Availability of one feature across every known entity. */
    public FeatureAvailability availability(
            String featureName, Instant from, Instant to) {
        return inReadLock(() -> availabilityLocked(featureName, from, to));
    }

    private FeatureAvailability availabilityLocked(
            String featureName, Instant from, Instant to) {
        requireWindow(from, to);
        return availabilityRow(featureName, from, to);
    }

    /** Availability of exactly {@code view}'s features, in view order. */
    public AvailabilityReport availability(
            FeatureView view, Instant from, Instant to) {
        return inReadLock(() -> availabilityLocked(view, from, to));
    }

    private AvailabilityReport availabilityLocked(
            FeatureView view, Instant from, Instant to) {
        Objects.requireNonNull(view, "view");
        return buildAvailabilityReport(view.id(), view.features(), from, to);
    }

    /**
     * Availability of a pinned view version by name — what a deployed
     * model actually experienced over the window. An unpublished
     * name or version throws rather than silently reporting some
     * other feature set.
     */
    public AvailabilityReport availability(
            String viewName, int version, Instant from, Instant to) {
        return inReadLock(() -> availabilityLocked(viewName, version, from, to));
    }

    private AvailabilityReport availabilityLocked(
            String viewName, int version, Instant from, Instant to) {
        FeatureView view = requireView(viewName, version);
        return buildAvailabilityReport(view.id(), view.features(), from, to);
    }

    private AvailabilityReport buildAvailabilityReport(
            String viewId, List<String> featureNames, Instant from, Instant to) {
        requireWindow(from, to);
        List<FeatureAvailability> rows = new ArrayList<>(featureNames.size());
        for (String featureName : featureNames) {
            rows.add(availabilityRow(featureName, from, to));
        }
        return new AvailabilityReport(from, to, viewId, history.size(), rows);
    }

    private FeatureAvailability availabilityRow(
            String featureName, Instant from, Instant to) {
        requireDefinition(featureName);
        Duration window = Duration.between(from, to);
        List<String> entityIds = new ArrayList<>(history.keySet());
        Collections.sort(entityIds);
        List<EntityAvailability> entityRows = new ArrayList<>(entityIds.size());
        for (String entityId : entityIds) {
            entityRows.add(entityAvailability(entityId, featureName, from, to));
        }
        // Worst first: the entities a pipeline fix starts with lead.
        entityRows.sort(java.util.Comparator
                .comparingDouble(EntityAvailability::availabilityRate)
                .thenComparing(EntityAvailability::entityId));
        Duration fresh = Duration.ZERO;
        Duration stale = Duration.ZERO;
        Duration missing = Duration.ZERO;
        Duration unavailable = Duration.ZERO;
        int gaps = 0;
        int fullyCovered = 0;
        int neverFresh = 0;
        Duration longestGap = Duration.ZERO;
        for (EntityAvailability row : entityRows) {
            fresh = fresh.plus(row.fresh());
            stale = stale.plus(row.stale());
            missing = missing.plus(row.missing());
            unavailable = unavailable.plus(row.unavailable());
            gaps += row.gaps();
            fullyCovered += row.fullyCovered() ? 1 : 0;
            neverFresh += row.neverFresh() ? 1 : 0;
            if (row.longestGap().compareTo(longestGap) > 0) {
                longestGap = row.longestGap();
            }
        }
        return new FeatureAvailability(
                featureName, derived.containsKey(featureName),
                entityIds.size(), window, fresh, stale, missing, unavailable,
                gaps, longestGap, fullyCovered, neverFresh, entityRows);
    }

    /**
     * One entity's partition of the window. The bucket can only
     * change where a raw input value lands or its TTL runs out
     * (a derived transformation sees constant inputs between those
     * instants), so those are the cut points; each stretch between
     * cuts is judged at its midpoint — the midpoint, not the start,
     * because at the exact expiry instant a value is still fresh
     * (exactly one TTL old serves) while the stretch after it is
     * stale, and a boundary instant has zero duration either way.
     */
    private EntityAvailability entityAvailability(
            String entityId, String featureName, Instant from, Instant to) {
        java.util.TreeSet<Instant> cuts = new java.util.TreeSet<>();
        cuts.add(from);
        cuts.add(to);
        for (String raw : rawInputsOf(featureName)) {
            NavigableMap<Instant, Object> values = valuesFor(entityId, raw);
            if (values == null) {
                continue;
            }
            Duration ttl = definitions.get(raw).ttl();
            for (Instant event : values.keySet()) {
                if (event.isAfter(from) && event.isBefore(to)) {
                    cuts.add(event);
                }
                if (ttl != null) {
                    Instant expiry = event.plus(ttl);
                    if (expiry.isAfter(from) && expiry.isBefore(to)) {
                        cuts.add(expiry);
                    }
                }
            }
        }
        Duration fresh = Duration.ZERO;
        Duration stale = Duration.ZERO;
        Duration missing = Duration.ZERO;
        Duration unavailable = Duration.ZERO;
        int gaps = 0;
        Duration longestGap = Duration.ZERO;
        Duration openGap = null;
        List<Instant> points = new ArrayList<>(cuts);
        for (int i = 0; i + 1 < points.size(); i++) {
            Instant start = points.get(i);
            Instant end = points.get(i + 1);
            Duration stretch = Duration.between(start, end);
            Instant midpoint = start.plus(stretch.dividedBy(2));
            Bucket bucket = classify(entityId, featureName, midpoint).bucket();
            switch (bucket) {
                case FRESH -> fresh = fresh.plus(stretch);
                case STALE -> stale = stale.plus(stretch);
                case MISSING -> missing = missing.plus(stretch);
                case UNAVAILABLE -> unavailable = unavailable.plus(stretch);
            }
            if (bucket == Bucket.FRESH) {
                if (openGap != null) {
                    gaps++;
                    if (openGap.compareTo(longestGap) > 0) {
                        longestGap = openGap;
                    }
                    openGap = null;
                }
            } else {
                // Missing turning stale (or any not-fresh change of
                // reason) is still one outage: serving defaulted
                // throughout, so the gap stays open across it.
                openGap = openGap == null ? stretch : openGap.plus(stretch);
            }
        }
        if (openGap != null) {
            gaps++;
            if (openGap.compareTo(longestGap) > 0) {
                longestGap = openGap;
            }
        }
        return new EntityAvailability(
                entityId, Duration.between(from, to),
                fresh, stale, missing, unavailable, gaps, longestGap);
    }

    /** Raw features under a feature: itself, or its transitive raw inputs. */
    private List<String> rawInputsOf(String featureName) {
        DerivedFeature feature = derived.get(featureName);
        if (feature == null) {
            return List.of(featureName);
        }
        Set<String> raw = new LinkedHashSet<>();
        for (String input : feature.inputs()) {
            raw.addAll(rawInputsOf(input));
        }
        return List.copyOf(raw);
    }

    // ------------------------------------------- distribution and drift

    /**
     * Distribution of one feature's observed values over the window
     * {@code [from, to)} — {@code from} inclusive, {@code to}
     * exclusive, so adjacent windows tile without double-counting.
     * A raw observation is an ingested value whose event time falls
     * in the window; a derived feature is sampled at each distinct
     * instant in the window when a transitive raw input was updated,
     * resolved point-in-time at that instant. Defaults are never
     * observations. See {@link FeatureDistribution} for the full
     * semantics.
     */
    public FeatureDistribution distribution(String featureName, Instant from, Instant to) {
        return inReadLock(() -> distributionLocked(featureName, from, to));
    }

    private FeatureDistribution distributionLocked(String featureName, Instant from, Instant to) {
        requireWindow(from, to);
        return distributionRow(featureName, from, to);
    }

    /** Distributions of every registered feature, in registration order. */
    public DistributionReport distribution(Instant from, Instant to) {
        return inReadLock(() -> distributionLocked(from, to));
    }

    private DistributionReport distributionLocked(Instant from, Instant to) {
        requireWindow(from, to);
        return buildDistributionReport("", featureNames(), from, to);
    }

    /** Distributions of the named features, in the order given. */
    public DistributionReport distribution(
            List<String> featureNames, Instant from, Instant to) {
        return inReadLock(() -> distributionLocked(featureNames, from, to));
    }

    private DistributionReport distributionLocked(
            List<String> featureNames, Instant from, Instant to) {
        requireWindow(from, to);
        return buildDistributionReport(
                "", checkedFeatureNames(featureNames, "distribution report"), from, to);
    }

    /** Distributions of exactly {@code view}'s features, in view order. */
    public DistributionReport distribution(FeatureView view, Instant from, Instant to) {
        return inReadLock(() -> distributionLocked(view, from, to));
    }

    private DistributionReport distributionLocked(FeatureView view, Instant from, Instant to) {
        Objects.requireNonNull(view, "view");
        requireWindow(from, to);
        return buildDistributionReport(view.id(), view.features(), from, to);
    }

    /**
     * Distributions of a pinned view version by name — what a
     * deployed model is actually being fed. An unpublished name or
     * version throws rather than silently reporting some other
     * feature set.
     */
    public DistributionReport distribution(
            String viewName, int version, Instant from, Instant to) {
        return inReadLock(() -> distributionLocked(viewName, version, from, to));
    }

    private DistributionReport distributionLocked(
            String viewName, int version, Instant from, Instant to) {
        FeatureView view = requireView(viewName, version);
        requireWindow(from, to);
        return buildDistributionReport(view.id(), view.features(), from, to);
    }

    private DistributionReport buildDistributionReport(
            String viewId, List<String> featureNames, Instant from, Instant to) {
        List<FeatureDistribution> rows = new ArrayList<>(featureNames.size());
        for (String featureName : featureNames) {
            rows.add(distributionRow(featureName, from, to));
        }
        return new DistributionReport(from, to, viewId, rows);
    }

    private FeatureDistribution distributionRow(String featureName, Instant from, Instant to) {
        return distributionRow(featureName, from, to, collectSamples(featureName, from, to));
    }

    private FeatureDistribution distributionRow(
            String featureName, Instant from, Instant to, Samples samples) {
        FeatureDef def = requireDefinition(featureName);
        FeatureDistribution.NumericStats numeric = null;
        Map<String, Integer> categoryCounts = Map.of();
        if (def.type() == FeatureType.NUMERIC) {
            if (!samples.values().isEmpty()) {
                numeric = numericStats(samples.values());
            }
        } else {
            categoryCounts = categoryCounts(samples.values());
        }
        return new FeatureDistribution(
                featureName, def.type(), derived.containsKey(featureName), from, to,
                samples.values().size(), samples.entities().size(),
                knownEntitiesBefore(to), samples.unavailable(), numeric, categoryCounts);
    }

    /** Observed values, their entities, and failed derived samples. */
    private record Samples(List<Object> values, Set<String> entities, int unavailable) {
    }

    /**
     * The observations behind a distribution — and, reused by drift,
     * behind a comparison, so the two can never disagree about what
     * was observed in a window.
     */
    private Samples collectSamples(String featureName, Instant from, Instant to) {
        List<Object> values = new ArrayList<>();
        Set<String> entities = new LinkedHashSet<>();
        int unavailable = 0;
        if (!derived.containsKey(featureName)) {
            for (Map.Entry<String, Map<String, NavigableMap<Instant, Object>>> entity
                    : history.entrySet()) {
                NavigableMap<Instant, Object> stored =
                        entity.getValue().get(featureName);
                if (stored == null) {
                    continue;
                }
                for (Object value : stored.subMap(from, true, to, false).values()) {
                    values.add(value);
                    entities.add(entity.getKey());
                }
            }
            return new Samples(values, entities, 0);
        }
        // Derived: sample at each distinct instant in the window
        // when a transitive raw input was updated for the entity,
        // resolved point-in-time at that instant — the value serving
        // would have computed just after that update. Instants where
        // it cannot be computed count as unavailable, not silence.
        List<String> leaves = new ArrayList<>();
        collectLeafInputs(featureName, leaves);
        for (String entityId : history.keySet()) {
            Set<Instant> instants = new LinkedHashSet<>();
            for (String leaf : leaves) {
                NavigableMap<Instant, Object> stored = valuesFor(entityId, leaf);
                if (stored != null) {
                    instants.addAll(stored.subMap(from, true, to, false).keySet());
                }
            }
            List<Instant> ordered = new ArrayList<>(instants);
            Collections.sort(ordered);
            for (Instant instant : ordered) {
                Optional<FeatureValue> computed = asOf(entityId, featureName, instant);
                if (computed.isPresent()) {
                    values.add(computed.get().value());
                    entities.add(entityId);
                } else {
                    unavailable++;
                }
            }
        }
        return new Samples(values, entities, unavailable);
    }

    /** Transitive raw inputs of a derived feature, each named once. */
    private void collectLeafInputs(String featureName, List<String> leaves) {
        DerivedFeature feature = derived.get(featureName);
        if (feature == null) {
            if (!leaves.contains(featureName)) {
                leaves.add(featureName);
            }
            return;
        }
        for (String input : feature.inputs()) {
            collectLeafInputs(input, leaves);
        }
    }

    /** Entities with at least one ingested value before {@code to}. */
    private int knownEntitiesBefore(Instant to) {
        int known = 0;
        for (Map<String, NavigableMap<Instant, Object>> byFeature : history.values()) {
            boolean seen = false;
            for (NavigableMap<Instant, Object> stored : byFeature.values()) {
                if (!stored.isEmpty() && stored.firstKey().isBefore(to)) {
                    seen = true;
                    break;
                }
            }
            if (seen) {
                known++;
            }
        }
        return known;
    }

    /**
     * Numeric summary of observed values: population standard
     * deviation (the window is the population being described, not
     * a sample of it) and quantiles by linear interpolation between
     * closest ranks (the common "type 7" definition).
     */
    private static FeatureDistribution.NumericStats numericStats(List<Object> values) {
        List<Double> sorted = sortedDoubles(values);
        double mean = sorted.stream().mapToDouble(Double::doubleValue).average()
                .orElseThrow();
        double variance = sorted.stream()
                .mapToDouble(value -> (value - mean) * (value - mean))
                .average().orElseThrow();
        return new FeatureDistribution.NumericStats(
                sorted.get(0), sorted.get(sorted.size() - 1), mean,
                Math.sqrt(variance), quantile(sorted, 0.5), quantile(sorted, 0.25),
                quantile(sorted, 0.75), quantile(sorted, 0.9));
    }

    private static List<Double> sortedDoubles(List<Object> values) {
        List<Double> sorted = new ArrayList<>(values.size());
        for (Object value : values) {
            sorted.add(((Number) value).doubleValue());
        }
        Collections.sort(sorted);
        return sorted;
    }

    /** Linear-interpolation quantile of an ascending list. */
    private static double quantile(List<Double> sorted, double q) {
        if (sorted.size() == 1) {
            return sorted.get(0);
        }
        double position = q * (sorted.size() - 1);
        int lower = (int) Math.floor(position);
        int upper = Math.min(lower + 1, sorted.size() - 1);
        double fraction = position - lower;
        return sorted.get(lower) + fraction * (sorted.get(upper) - sorted.get(lower));
    }

    /** Category counts, most frequent first, ties by category name. */
    private static Map<String, Integer> categoryCounts(List<Object> values) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Object value : values) {
            counts.merge(String.valueOf(value), 1, Integer::sum);
        }
        List<Map.Entry<String, Integer>> ordered = new ArrayList<>(counts.entrySet());
        ordered.sort((a, b) -> {
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
        });
        Map<String, Integer> sorted = new LinkedHashMap<>();
        ordered.forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
        return sorted;
    }

    private static void requireWindow(Instant from, Instant to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException(
                    "window must satisfy from < to, got [" + from + ", " + to + ")");
        }
    }

    /** Named features for a report: non-empty, known, no duplicates. */
    private List<String> checkedFeatureNames(List<String> featureNames, String report) {
        Objects.requireNonNull(featureNames, "featureNames");
        if (featureNames.isEmpty()) {
            throw new IllegalArgumentException("a " + report + " needs at least one feature");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String featureName : featureNames) {
            requireDefinition(featureName);
            if (!seen.add(featureName)) {
                throw new IllegalArgumentException(
                        "duplicate feature '" + featureName + "' in " + report);
            }
        }
        return featureNames;
    }

    /**
     * Drift of one feature between a baseline window and a current
     * window, each {@code [from, to)}: PSI for every type, KS and
     * mean/median shift for numeric features, total variation and
     * category movement for categorical and boolean ones. An empty
     * window on either side is insufficient data, never "stable".
     * See {@link FeatureDrift} for the full semantics.
     */
    public FeatureDrift drift(String featureName,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        return inReadLock(() -> driftLocked(featureName, baselineFrom, baselineTo, currentFrom, currentTo));
    }

    private FeatureDrift driftLocked(String featureName,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        requireWindow(baselineFrom, baselineTo);
        requireWindow(currentFrom, currentTo);
        return driftRow(featureName, baselineFrom, baselineTo, currentFrom, currentTo);
    }

    /** Drift of every registered feature, in registration order. */
    public DriftReport drift(
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        return inReadLock(() -> driftLocked(baselineFrom, baselineTo, currentFrom, currentTo));
    }

    private DriftReport driftLocked(
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        requireWindow(baselineFrom, baselineTo);
        requireWindow(currentFrom, currentTo);
        return buildDriftReport("", featureNames(),
                baselineFrom, baselineTo, currentFrom, currentTo);
    }

    /** Drift of the named features, in the order given. */
    public DriftReport drift(List<String> featureNames,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        return inReadLock(() -> driftLocked(featureNames, baselineFrom, baselineTo, currentFrom, currentTo));
    }

    private DriftReport driftLocked(List<String> featureNames,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        requireWindow(baselineFrom, baselineTo);
        requireWindow(currentFrom, currentTo);
        return buildDriftReport("", checkedFeatureNames(featureNames, "drift report"),
                baselineFrom, baselineTo, currentFrom, currentTo);
    }

    /** Drift of exactly {@code view}'s features, in view order. */
    public DriftReport drift(FeatureView view,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        return inReadLock(() -> driftLocked(view, baselineFrom, baselineTo, currentFrom, currentTo));
    }

    private DriftReport driftLocked(FeatureView view,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        Objects.requireNonNull(view, "view");
        requireWindow(baselineFrom, baselineTo);
        requireWindow(currentFrom, currentTo);
        return buildDriftReport(view.id(), view.features(),
                baselineFrom, baselineTo, currentFrom, currentTo);
    }

    /**
     * Drift of a pinned view version by name — whether what a
     * deployed model is fed still looks like its baseline. An
     * unpublished name or version throws rather than silently
     * reporting some other feature set.
     */
    public DriftReport drift(String viewName, int version,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        return inReadLock(() -> driftLocked(viewName, version, baselineFrom, baselineTo, currentFrom, currentTo));
    }

    private DriftReport driftLocked(String viewName, int version,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        FeatureView view = requireView(viewName, version);
        requireWindow(baselineFrom, baselineTo);
        requireWindow(currentFrom, currentTo);
        return buildDriftReport(view.id(), view.features(),
                baselineFrom, baselineTo, currentFrom, currentTo);
    }

    private DriftReport buildDriftReport(String viewId, List<String> featureNames,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        List<FeatureDrift> rows = new ArrayList<>(featureNames.size());
        for (String featureName : featureNames) {
            rows.add(driftRow(featureName,
                    baselineFrom, baselineTo, currentFrom, currentTo));
        }
        return new DriftReport(baselineFrom, baselineTo, currentFrom, currentTo,
                viewId, rows);
    }

    private FeatureDrift driftRow(String featureName,
            Instant baselineFrom, Instant baselineTo,
            Instant currentFrom, Instant currentTo) {
        FeatureDef def = requireDefinition(featureName);
        Samples baselineSamples = collectSamples(featureName, baselineFrom, baselineTo);
        Samples currentSamples = collectSamples(featureName, currentFrom, currentTo);
        FeatureDistribution baseline = distributionRow(
                featureName, baselineFrom, baselineTo, baselineSamples);
        FeatureDistribution current = distributionRow(
                featureName, currentFrom, currentTo, currentSamples);
        boolean derivedFeature = derived.containsKey(featureName);
        if (!baseline.observed() || !current.observed()) {
            return new FeatureDrift(featureName, def.type(), derivedFeature,
                    baseline, current, null, null, null, null, null, null,
                    List.of(), List.of(), null, null);
        }
        if (def.type() == FeatureType.NUMERIC) {
            List<Double> baselineValues = sortedDoubles(baselineSamples.values());
            List<Double> currentValues = sortedDoubles(currentSamples.values());
            FeatureDistribution.NumericStats base = baseline.numeric();
            FeatureDistribution.NumericStats cur = current.numeric();
            double pooledStdDev = Math.sqrt(
                    (base.stdDev() * base.stdDev() + cur.stdDev() * cur.stdDev()) / 2);
            // Explicit branches, not a ternary: a double-typed
            // ternary would unbox the null this case needs.
            Double standardized;
            if (pooledStdDev == 0) {
                standardized = cur.mean() == base.mean() ? Double.valueOf(0.0) : null;
            } else {
                standardized = (cur.mean() - base.mean()) / pooledStdDev;
            }
            return new FeatureDrift(featureName, def.type(), derivedFeature,
                    baseline, current,
                    numericPsi(baselineValues, currentValues),
                    ksStatistic(baselineValues, currentValues),
                    null, cur.mean() - base.mean(), standardized,
                    cur.median() - base.median(), List.of(), List.of(), null, null);
        }
        Map<String, Double> baselineShares = baseline.categoryShares();
        Map<String, Double> currentShares = current.categoryShares();
        Set<String> categories = new LinkedHashSet<>();
        categories.addAll(baselineShares.keySet());
        categories.addAll(currentShares.keySet());
        List<String> newCategories = new ArrayList<>();
        List<String> disappearedCategories = new ArrayList<>();
        String largestCategory = null;
        double largestShift = 0;
        double totalVariation = 0;
        List<String> ordered = new ArrayList<>(categories);
        Collections.sort(ordered);
        for (String category : ordered) {
            double expected = baselineShares.getOrDefault(category, 0.0);
            double actual = currentShares.getOrDefault(category, 0.0);
            if (expected == 0) {
                newCategories.add(category);
            }
            if (actual == 0) {
                disappearedCategories.add(category);
            }
            totalVariation += Math.abs(actual - expected);
            double shift = actual - expected;
            if (largestCategory == null
                    || Math.abs(shift) > Math.abs(largestShift)) {
                largestCategory = category;
                largestShift = shift;
            }
        }
        return new FeatureDrift(featureName, def.type(), derivedFeature,
                baseline, current,
                categoricalPsi(baselineShares, currentShares, ordered),
                null, totalVariation / 2, null, null, null,
                newCategories, disappearedCategories, largestCategory, largestShift);
    }

    /**
     * PSI over baseline-decile bins. Edges are the baseline's
     * 10th–90th percentiles, de-duplicated (tied values collapse
     * bins rather than inventing empty ones); a constant baseline
     * keeps its single value as the one edge, so any movement off
     * it lands in the other bin and reads as the large shift it is.
     * Expected shares are the baseline's actual bin shares, not an
     * assumed tenth each.
     */
    private static double numericPsi(List<Double> baseline, List<Double> current) {
        List<Double> edges = new ArrayList<>();
        for (int decile = 1; decile <= 9; decile++) {
            double edge = quantile(baseline, decile / 10.0);
            if (edges.isEmpty() || edge > edges.get(edges.size() - 1)) {
                edges.add(edge);
            }
        }
        if (edges.isEmpty()) {
            edges.add(baseline.get(0));
        }
        double[] expected = binShares(baseline, edges);
        double[] actual = binShares(current, edges);
        return psi(expected, actual);
    }

    /** Share of values in each {@code (-inf, e1], (e1, e2], …} bin. */
    private static double[] binShares(List<Double> values, List<Double> edges) {
        double[] shares = new double[edges.size() + 1];
        for (double value : values) {
            int bin = 0;
            while (bin < edges.size() && value > edges.get(bin)) {
                bin++;
            }
            shares[bin]++;
        }
        for (int i = 0; i < shares.length; i++) {
            shares[i] /= values.size();
        }
        return shares;
    }

    /** PSI over the union of categories seen on either side. */
    private static double categoricalPsi(
            Map<String, Double> baselineShares,
            Map<String, Double> currentShares,
            List<String> categories) {
        double[] expected = new double[categories.size()];
        double[] actual = new double[categories.size()];
        for (int i = 0; i < categories.size(); i++) {
            expected[i] = baselineShares.getOrDefault(categories.get(i), 0.0);
            actual[i] = currentShares.getOrDefault(categories.get(i), 0.0);
        }
        return psi(expected, actual);
    }

    /**
     * {@code sum (actual - expected) * ln(actual / expected)} with
     * each share floored at 0.0001, so an appearing or vanishing
     * bin is large but finite instead of infinite.
     */
    private static double psi(double[] expected, double[] actual) {
        double total = 0;
        for (int i = 0; i < expected.length; i++) {
            double e = Math.max(expected[i], 0.0001);
            double a = Math.max(actual[i], 0.0001);
            total += (a - e) * Math.log(a / e);
        }
        return total;
    }

    /**
     * Two-sample Kolmogorov–Smirnov statistic: the largest gap
     * between the empirical CDFs, judged at the observed values
     * (where the gap can actually change).
     */
    private static double ksStatistic(List<Double> baseline, List<Double> current) {
        Set<Double> points = new LinkedHashSet<>();
        points.addAll(baseline);
        points.addAll(current);
        double largest = 0;
        for (double point : points) {
            double gap = Math.abs(cdf(baseline, point) - cdf(current, point));
            largest = Math.max(largest, gap);
        }
        return largest;
    }

    /** Fraction of an ascending list at or below {@code point}. */
    private static double cdf(List<Double> sorted, double point) {
        int low = 0;
        int high = sorted.size();
        while (low < high) {
            int middle = (low + high) / 2;
            if (sorted.get(middle) <= point) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return (double) low / sorted.size();
    }

    // ----------------------------------------------------- correlation

    /**
     * Correlation of two numeric features across entities at
     * {@code at}: Pearson and Spearman over the entities fresh on
     * both, judged by the serving rules so defaults never enter
     * the calculation. See {@link FeatureCorrelation} for the full
     * semantics — in particular, fewer than three paired entities
     * or a constant series is undefined with the reason named,
     * never a coefficient of 0. A non-numeric feature is refused:
     * correlation is not defined for it, and a silent skip in a
     * two-feature call would hide the mistake.
     */
    public FeatureCorrelation correlation(
            String featureA, String featureB, Instant at) {
        return inReadLock(() -> correlationLocked(featureA, featureB, at));
    }

    private FeatureCorrelation correlationLocked(
            String featureA, String featureB, Instant at) {
        Objects.requireNonNull(at, "at");
        requireNumeric(featureA);
        requireNumeric(featureB);
        if (featureA.equals(featureB)) {
            throw new IllegalArgumentException(
                    "a feature does not correlate with itself here: '"
                            + featureA + "'");
        }
        return correlationRow(featureA, featureB, at);
    }

    private void requireNumeric(String featureName) {
        FeatureDef def = requireDefinition(featureName);
        if (def.type() != FeatureType.NUMERIC) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "' is "
                            + def.type().name().toLowerCase(java.util.Locale.ROOT)
                            + "; correlation needs numeric features");
        }
    }

    /**
     * Correlation of every numeric pair among every registered
     * feature at {@code at}, strongest first. Non-numeric features
     * are named as skipped in the report.
     */
    public CorrelationReport correlations(Instant at) {
        return inReadLock(() -> correlationsLocked(at));
    }

    private CorrelationReport correlationsLocked(Instant at) {
        return buildCorrelationReport("", featureNamesLocked(), at);
    }

    /** Correlation of every numeric pair among the named features. */
    public CorrelationReport correlations(
            List<String> featureNames, Instant at) {
        return inReadLock(() -> correlationsLocked(featureNames, at));
    }

    private CorrelationReport correlationsLocked(
            List<String> featureNames, Instant at) {
        return buildCorrelationReport(
                "", checkedFeatureNames(featureNames, "correlation report"), at);
    }

    /** Correlation of every numeric pair in exactly {@code view}. */
    public CorrelationReport correlations(FeatureView view, Instant at) {
        return inReadLock(() -> correlationsLocked(view, at));
    }

    private CorrelationReport correlationsLocked(FeatureView view, Instant at) {
        Objects.requireNonNull(view, "view");
        return buildCorrelationReport(view.id(), view.features(), at);
    }

    /**
     * Correlation of every numeric pair in a pinned view version —
     * the redundancy scan for what a deployed model actually pins.
     * An unpublished name or version throws rather than silently
     * scanning some other feature set.
     */
    public CorrelationReport correlations(
            String viewName, int version, Instant at) {
        return inReadLock(() -> correlationsLocked(viewName, version, at));
    }

    private CorrelationReport correlationsLocked(
            String viewName, int version, Instant at) {
        FeatureView view = requireView(viewName, version);
        return buildCorrelationReport(view.id(), view.features(), at);
    }

    private CorrelationReport buildCorrelationReport(
            String viewId, List<String> scope, Instant at) {
        Objects.requireNonNull(at, "at");
        List<String> numeric = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String featureName : scope) {
            FeatureDef def = requireDefinition(featureName);
            if (def.type() == FeatureType.NUMERIC) {
                numeric.add(featureName);
            } else {
                skipped.add(featureName);
            }
        }
        List<FeatureCorrelation> pairs = new ArrayList<>();
        for (int i = 0; i < numeric.size(); i++) {
            for (int j = i + 1; j < numeric.size(); j++) {
                pairs.add(correlationRow(numeric.get(i), numeric.get(j), at));
            }
        }
        // Strongest first, undefined last: the redundancy
        // candidates lead, the unjudgeable pairs stay present.
        // Name order breaks ties so the report is deterministic.
        pairs.sort((left, right) -> {
            if (left.sufficient() != right.sufficient()) {
                return left.sufficient() ? -1 : 1;
            }
            if (left.sufficient()) {
                int byStrength = Double.compare(
                        right.absPearson(), left.absPearson());
                if (byStrength != 0) {
                    return byStrength;
                }
            }
            int byA = left.featureA().compareTo(right.featureA());
            return byA != 0 ? byA
                    : left.featureB().compareTo(right.featureB());
        });
        return new CorrelationReport(
                at, viewId, numeric, skipped, history.size(), pairs);
    }

    private FeatureCorrelation correlationRow(
            String featureA, String featureB, Instant at) {
        List<String> entityIds = new ArrayList<>(history.keySet());
        Collections.sort(entityIds);
        List<Double> xs = new ArrayList<>();
        List<Double> ys = new ArrayList<>();
        int onlyA = 0;
        int onlyB = 0;
        int neither = 0;
        for (String entityId : entityIds) {
            // Fresh exactly when serving would return a real value:
            // the same classify judgement freshness uses, so a
            // stale/missing/unavailable entry — and therefore every
            // default — stays out of the coefficient. A derived
            // feature inherits its inputs' judgement the same way.
            boolean freshA = classify(entityId, featureA, at).bucket()
                    == Bucket.FRESH;
            boolean freshB = classify(entityId, featureB, at).bucket()
                    == Bucket.FRESH;
            if (freshA && freshB) {
                xs.add(((Number) asOfLocked(entityId, featureA, at)
                        .orElseThrow().value()).doubleValue());
                ys.add(((Number) asOfLocked(entityId, featureB, at)
                        .orElseThrow().value()).doubleValue());
            } else if (freshA) {
                onlyA++;
            } else if (freshB) {
                onlyB++;
            } else {
                neither++;
            }
        }
        int paired = xs.size();
        FeatureCorrelation.Status status;
        Double pearson = null;
        Double spearman = null;
        if (paired < FeatureCorrelation.MIN_PAIRED) {
            status = FeatureCorrelation.Status.INSUFFICIENT_DATA;
        } else if (isConstant(xs) || isConstant(ys)) {
            status = FeatureCorrelation.Status.CONSTANT;
        } else {
            status = FeatureCorrelation.Status.OK;
            pearson = pearson(xs, ys);
            spearman = pearson(ranks(xs), ranks(ys));
        }
        return new FeatureCorrelation(
                featureA, featureB,
                derived.containsKey(featureA), derived.containsKey(featureB),
                at, entityIds.size(), paired, onlyA, onlyB, neither,
                status, pearson, spearman);
    }

    private static boolean isConstant(List<Double> values) {
        double first = values.get(0);
        return values.stream().allMatch(value -> value == first);
    }

    /**
     * Pearson over two equal-length, non-constant series. The
     * result is clamped to [-1, 1]: floating-point rounding on a
     * perfectly linear pair can produce 1.0000000002, which is a
     * rounding artefact, not a stronger-than-perfect correlation.
     */
    private static double pearson(List<Double> xs, List<Double> ys) {
        int n = xs.size();
        double meanX = xs.stream().mapToDouble(Double::doubleValue).sum() / n;
        double meanY = ys.stream().mapToDouble(Double::doubleValue).sum() / n;
        double covariance = 0;
        double varianceX = 0;
        double varianceY = 0;
        for (int i = 0; i < n; i++) {
            double dx = xs.get(i) - meanX;
            double dy = ys.get(i) - meanY;
            covariance += dx * dy;
            varianceX += dx * dx;
            varianceY += dy * dy;
        }
        double coefficient = covariance / Math.sqrt(varianceX * varianceY);
        return Math.max(-1.0, Math.min(1.0, coefficient));
    }

    /** Average ranks (1-based); tied values share their mean rank. */
    private static List<Double> ranks(List<Double> values) {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            order.add(i);
        }
        order.sort((left, right) ->
                Double.compare(values.get(left), values.get(right)));
        Double[] ranked = new Double[values.size()];
        int i = 0;
        while (i < order.size()) {
            int j = i;
            while (j + 1 < order.size()
                    && values.get(order.get(j + 1))
                            .equals(values.get(order.get(i)))) {
                j++;
            }
            double averageRank = (i + j) / 2.0 + 1;
            for (int k = i; k <= j; k++) {
                ranked[order.get(k)] = averageRank;
            }
            i = j + 1;
        }
        return List.of(ranked);
    }

    // ------------------------------------------------------- cohort search

    /**
     * Cohort search: the entities whose fresh observed values
     * satisfy every predicate at {@code at}, entity-id order.
     * Predicates combine with AND; one feature may be bounded by
     * two predicates to form a range. See
     * {@link CohortSearchResult} for the counting semantics — in
     * particular an entity defaulted on any predicate feature is
     * excluded and counted, never matched on its default.
     *
     * <p>An unknown feature, a value of the wrong type and an
     * ordering operator on a non-numeric feature are refused: each
     * is a mistake that would otherwise read as an empty cohort.
     * A value outside the feature's declared domain is not refused
     * — it matches nobody, which is the honest answer.
     */
    public CohortSearchResult cohortSearch(
            List<CohortPredicate> predicates, Instant at) {
        return inReadLock(() -> cohortSearchLocked(predicates, at, null));
    }

    /**
     * Cohort search showing at most {@code limit} matches. The
     * result still counts every match ({@code totalMatches}) and
     * states the truncation, so a capped list never reads as the
     * whole cohort.
     */
    public CohortSearchResult cohortSearch(
            List<CohortPredicate> predicates, Instant at, int limit) {
        return inReadLock(() -> cohortSearchLocked(predicates, at, limit));
    }

    private CohortSearchResult cohortSearchLocked(
            List<CohortPredicate> predicates, Instant at, Integer limit) {
        Objects.requireNonNull(predicates, "predicates");
        Objects.requireNonNull(at, "at");
        if (predicates.isEmpty()) {
            throw new IllegalArgumentException(
                    "a cohort search needs at least one predicate; "
                            + "an empty search would match everyone "
                            + "and say nothing");
        }
        if (limit != null && limit < 1) {
            throw new IllegalArgumentException(
                    "cohort limit must be positive, got " + limit);
        }
        // Validate and normalize against the definitions first, so
        // a bad predicate refuses the whole search before any
        // entity is judged — and so 30 and 30.0 are the same
        // predicate when duplicates are checked.
        List<CohortPredicate> checked = new ArrayList<>(predicates.size());
        for (CohortPredicate predicate : predicates) {
            Objects.requireNonNull(predicate, "predicate");
            FeatureDef def = requireDefinition(predicate.feature());
            if (predicate.operator().ordering()
                    && def.type() != FeatureType.NUMERIC) {
                throw new IllegalArgumentException(
                        "feature '" + predicate.feature() + "' is "
                                + def.type().name()
                                        .toLowerCase(java.util.Locale.ROOT)
                                + "; operator "
                                + predicate.operator().wireName()
                                + " needs a numeric feature");
            }
            Object value = def.type().normalize(
                    predicate.feature(), predicate.value());
            checked.add(new CohortPredicate(
                    predicate.feature(), predicate.operator(), value));
        }
        if (new java.util.HashSet<>(checked).size() != checked.size()) {
            throw new IllegalArgumentException(
                    "duplicate cohort predicate in " + checked);
        }
        List<String> features = checked.stream()
                .map(CohortPredicate::feature).distinct().toList();
        List<String> entityIds = new ArrayList<>(history.keySet());
        Collections.sort(entityIds);
        int evaluated = 0;
        int excluded = 0;
        List<CohortMatch> allMatches = new ArrayList<>();
        for (String entityId : entityIds) {
            // Fresh exactly when serving would return a real value:
            // the same classify judgement freshness uses, so a
            // stale/missing/unavailable entry — and therefore every
            // default — can never match. A derived feature inherits
            // its inputs' judgement the same way.
            Map<String, Object> values = new LinkedHashMap<>();
            boolean freshOnAll = true;
            for (String feature : features) {
                if (classify(entityId, feature, at).bucket() != Bucket.FRESH) {
                    freshOnAll = false;
                    break;
                }
                values.put(feature, asOfLocked(entityId, feature, at)
                        .orElseThrow().value());
            }
            if (!freshOnAll) {
                excluded++;
                continue;
            }
            evaluated++;
            boolean matches = checked.stream().allMatch(predicate ->
                    predicate.test(values.get(predicate.feature())));
            if (matches) {
                allMatches.add(new CohortMatch(entityId, values));
            }
        }
        List<CohortMatch> shown = limit == null
                ? allMatches
                : allMatches.subList(0, Math.min(limit, allMatches.size()));
        return new CohortSearchResult(
                at, checked, entityIds.size(), evaluated, excluded,
                allMatches.size(), limit, shown);
    }

    // --------------------------------------------------------- training set

    /**
     * Builds a training set from an ad-hoc feature list: each labelled
     * example is joined to the vector that was true at its event time,
     * through the same assembly path serving uses. Features that only
     * became true after the label are never visible, so the set cannot
     * leak by construction. Rows keep the order of {@code examples};
     * an entity the store has never seen still gets a row, with every
     * feature defaulted and named as such.
     */
    public TrainingSet trainingSet(List<String> featureNames, List<LabelledExample> examples) {
        return inReadLock(() -> trainingSetLocked(featureNames, examples));
    }

    private TrainingSet trainingSetLocked(List<String> featureNames, List<LabelledExample> examples) {
        return buildTrainingSet("", featureNames, examples);
    }

    /** Builds a training set against exactly the features of {@code view}, in view order. */
    public TrainingSet trainingSet(FeatureView view, List<LabelledExample> examples) {
        return inReadLock(() -> trainingSetLocked(view, examples));
    }

    private TrainingSet trainingSetLocked(FeatureView view, List<LabelledExample> examples) {
        Objects.requireNonNull(view, "view");
        return buildTrainingSet(view.id(), view.features(), examples);
    }

    /**
     * Builds a training set against a pinned view version by name — the
     * reproducible export a model records. An unpublished name or
     * version throws rather than training on some other feature set.
     */
    public TrainingSet trainingSet(String viewName, int version, List<LabelledExample> examples) {
        return inReadLock(() -> trainingSetLocked(viewName, version, examples));
    }

    private TrainingSet trainingSetLocked(String viewName, int version, List<LabelledExample> examples) {
        FeatureView view = requireView(viewName, version);
        return buildTrainingSet(view.id(), view.features(), examples);
    }

    private TrainingSet buildTrainingSet(
            String viewId, List<String> featureNames, List<LabelledExample> examples) {
        Objects.requireNonNull(featureNames, "featureNames");
        Objects.requireNonNull(examples, "examples");
        if (featureNames.isEmpty()) {
            throw new IllegalArgumentException("a training set needs at least one feature");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String featureName : featureNames) {
            requireDefinition(featureName);
            if (!seen.add(featureName)) {
                throw new IllegalArgumentException(
                        "duplicate feature '" + featureName + "' in training set");
            }
        }
        List<TrainingRow> rows = new ArrayList<>(examples.size());
        for (LabelledExample example : examples) {
            Objects.requireNonNull(example, "example");
            rows.add(new TrainingRow(
                    example.entityId(),
                    example.eventTime(),
                    example.label(),
                    assemble(example.entityId(), featureNames, example.eventTime())));
        }
        return new TrainingSet(viewId, featureNames, rows);
    }

    // --------------------------------------------------------- data lifecycle

    /**
     * Erases every stored value for {@code entityId} — the
     * right-to-be-forgotten path. The entity leaves
     * {@link #entityIds()}, serving falls back to declared defaults
     * (named as defaulted, exactly like an entity never seen),
     * derived features over its inputs become unavailable, and a
     * snapshot taken afterwards carries no trace of it. Definitions
     * and views are untouched: they describe features, not people.
     *
     * <p>Idempotent: erasing an unknown or already-erased entity
     * succeeds with {@code existed=false}, so a retried erasure
     * request never fails. Values ingested after an erasure start a
     * fresh history — erasure removes the past, it does not ban the
     * entity id.
     */
    public ErasureResult eraseEntity(String entityId) {
        return inWriteLock(() -> eraseEntityLocked(entityId));
    }

    private ErasureResult eraseEntityLocked(String entityId) {
        requireEntityId(entityId);
        Map<String, NavigableMap<Instant, Object>> byFeature = history.remove(entityId);
        if (byFeature == null) {
            recordAudit(AuditAction.ENTITY_ERASED, null,
                    "existed=false values_removed=0 features_affected=none");
            return new ErasureResult(entityId, null, false, 0, List.of());
        }
        int removed = 0;
        for (NavigableMap<Instant, Object> values : byFeature.values()) {
            removed += values.size();
        }
        // Registration order, so the report reads like the registry.
        List<String> affected = featureNames().stream()
                .filter(byFeature::containsKey)
                .toList();
        // No subject and no entity id anywhere in the event: the log
        // proves an erasure happened without remembering whose.
        recordAudit(AuditAction.ENTITY_ERASED, null,
                "existed=true values_removed=" + removed
                        + " features_affected=" + String.join(",", affected));
        return new ErasureResult(entityId, null, true, removed, affected);
    }

    /**
     * Erases one feature's history for one entity — consent withdrawn
     * for a single signal, or one poisoned feature scrubbed — leaving
     * the entity's other features intact. Erasing the entity's last
     * remaining feature removes the entity entirely, so
     * {@link #entityIds()} and freshness denominators stay honest.
     *
     * <p>A derived feature stores nothing, so erasing it directly is
     * refused with its inputs named: erase the inputs and the derived
     * value goes with them. Idempotent like {@link #eraseEntity}:
     * an entity (or feature history) that is not there reports
     * {@code existed=false} instead of failing.
     */
    public ErasureResult eraseEntityFeature(String entityId, String featureName) {
        return inWriteLock(() -> eraseEntityFeatureLocked(entityId, featureName));
    }

    private ErasureResult eraseEntityFeatureLocked(String entityId, String featureName) {
        requireEntityId(entityId);
        requireDefinition(featureName);
        DerivedFeature feature = derived.get(featureName);
        if (feature != null) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "' is derived from " + feature.inputs()
                            + " and stores no values; erase its inputs instead");
        }
        Map<String, NavigableMap<Instant, Object>> byFeature = history.get(entityId);
        if (byFeature == null) {
            recordAudit(AuditAction.ENTITY_FEATURE_ERASED, featureName,
                    "existed=false values_removed=0");
            return new ErasureResult(entityId, featureName, false, 0, List.of());
        }
        NavigableMap<Instant, Object> values = byFeature.remove(featureName);
        if (values == null) {
            recordAudit(AuditAction.ENTITY_FEATURE_ERASED, featureName,
                    "existed=false values_removed=0");
            return new ErasureResult(entityId, featureName, false, 0, List.of());
        }
        if (byFeature.isEmpty()) {
            history.remove(entityId);
        }
        recordAudit(AuditAction.ENTITY_FEATURE_ERASED, featureName,
                "existed=true values_removed=" + values.size());
        return new ErasureResult(
                entityId, featureName, true, values.size(), List.of(featureName));
    }

    /**
     * Retention compaction: drops history older than {@code cutoff}
     * while keeping, per (entity, feature), the newest value before
     * the cutoff — the value the feature held at the cutoff — at its
     * original event time. That anchor is what makes the operation
     * safe: every point-in-time read at or after the cutoff,
     * including TTL staleness judged from the anchor's real event
     * time, returns exactly what it returned before compaction, and
     * derived features over compacted inputs agree. Values at or
     * after the cutoff are never touched, and no history is emptied:
     * an entity whose values all predate the cutoff keeps its newest
     * one and stays known.
     *
     * <p>What compaction gives up, by design: reads before the
     * anchor no longer reconstruct the past (they return empty, so
     * vectors default visibly), and distribution/drift windows that
     * reach before the cutoff see fewer events. Choose a cutoff
     * older than any training window still being rebuilt.
     *
     * <p>Idempotent: compacting again at the same cutoff removes
     * nothing; a later cutoff compacts further; an earlier one
     * cannot resurrect what is gone.
     */
    public CompactionResult compact(Instant cutoff) {
        return inWriteLock(() -> compactLocked(cutoff));
    }

    private CompactionResult compactLocked(Instant cutoff) {
        Objects.requireNonNull(cutoff, "cutoff");
        return compactScope(null, cutoff);
    }

    /**
     * Retention compaction for one feature only — a short-retention
     * signal (say, raw location pings) compacted hard while the rest
     * of the store keeps its full history. Same anchor rule as
     * {@link #compact(Instant)}; counts cover only the named feature.
     *
     * <p>A derived feature stores nothing, so compacting it directly
     * is refused with its inputs named: compact the inputs and the
     * derived reads at or after the cutoff still agree.
     */
    public CompactionResult compact(String featureName, Instant cutoff) {
        return inWriteLock(() -> compactLocked(featureName, cutoff));
    }

    private CompactionResult compactLocked(String featureName, Instant cutoff) {
        Objects.requireNonNull(cutoff, "cutoff");
        requireDefinition(featureName);
        DerivedFeature feature = derived.get(featureName);
        if (feature != null) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "' is derived from " + feature.inputs()
                            + " and stores no values; compact its inputs instead");
        }
        return compactScope(featureName, cutoff);
    }

    private CompactionResult compactScope(String onlyFeature, Instant cutoff) {
        int removed = 0;
        int kept = 0;
        int histories = 0;
        int anchors = 0;
        Set<String> affected = new LinkedHashSet<>();
        for (Map.Entry<String, Map<String, NavigableMap<Instant, Object>>> entity
                : history.entrySet()) {
            for (Map.Entry<String, NavigableMap<Instant, Object>> feature
                    : entity.getValue().entrySet()) {
                if (onlyFeature != null && !onlyFeature.equals(feature.getKey())) {
                    continue;
                }
                NavigableMap<Instant, Object> values = feature.getValue();
                NavigableMap<Instant, Object> before = values.headMap(cutoff, false);
                if (before.size() > 1) {
                    int dropped = before.size() - 1;
                    // Keep the newest pre-cutoff entry (the anchor);
                    // drop everything strictly older than it.
                    before.headMap(before.lastKey(), false).clear();
                    removed += dropped;
                    histories++;
                    anchors++;
                    affected.add(entity.getKey());
                }
                kept += values.size();
            }
        }
        CompactionResult result = new CompactionResult(
                cutoff, onlyFeature, removed, kept, histories, affected.size(), anchors);
        recordAudit(AuditAction.HISTORY_COMPACTED, onlyFeature,
                "cutoff=" + cutoff
                        + " values_removed=" + removed
                        + " values_kept=" + kept
                        + " histories_compacted=" + histories
                        + " entities_affected=" + affected.size()
                        + " anchors_kept=" + anchors);
        return result;
    }

    private static void requireEntityId(String entityId) {
        Objects.requireNonNull(entityId, "entityId");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
    }

    // -------------------------------------------------------------- helpers

    private FeatureDef requireDefinition(String featureName) {
        FeatureDef def = definitions.get(featureName);
        if (def == null) {
            throw new IllegalArgumentException("unknown feature '" + featureName + "'");
        }
        return def;
    }

    private NavigableMap<Instant, Object> valuesFor(String entityId, String featureName) {
        Map<String, NavigableMap<Instant, Object>> byFeature = history.get(entityId);
        return byFeature == null ? null : byFeature.get(featureName);
    }
}
