package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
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
 * first. Not thread-safe — synchronize externally if shared.
 */
public final class FeatureStore {

    private final Map<String, FeatureDef> definitions = new LinkedHashMap<>();
    /** viewName -> version -> view, versions ascending */
    private final Map<String, NavigableMap<Integer, FeatureView>> views = new LinkedHashMap<>();
    /** entityId -> featureName -> eventTime -> value */
    private final Map<String, Map<String, NavigableMap<Instant, Object>>> history =
            new LinkedHashMap<>();

    // ------------------------------------------------------------- registry

    /**
     * Registers a feature definition. Definitions are immutable: a name
     * may be registered once, so a model's features can never silently
     * change meaning under it.
     */
    public void register(FeatureDef def) {
        Objects.requireNonNull(def, "def");
        if (definitions.putIfAbsent(def.name(), def) != null) {
            throw new IllegalStateException(
                    "feature '" + def.name() + "' is already registered; definitions are immutable");
        }
    }

    public Optional<FeatureDef> definition(String featureName) {
        return Optional.ofNullable(definitions.get(featureName));
    }

    /** Registered feature names, in registration order. */
    public List<String> featureNames() {
        return List.copyOf(definitions.keySet());
    }

    /** Entity ids that have at least one ingested value. */
    public Set<String> entityIds() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(history.keySet()));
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
        Objects.requireNonNull(view, "view");
        for (String featureName : view.features()) {
            if (!definitions.containsKey(featureName)) {
                throw new IllegalArgumentException(
                        "view " + view.id() + " names unknown feature '" + featureName
                                + "'; register the feature first");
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
    }

    /** The newest published version of a view, if any. */
    public Optional<FeatureView> view(String viewName) {
        NavigableMap<Integer, FeatureView> versions = views.get(viewName);
        return versions == null || versions.isEmpty()
                ? Optional.empty()
                : Optional.of(versions.lastEntry().getValue());
    }

    /** One exact published version — the lookup a pinned model uses. */
    public Optional<FeatureView> view(String viewName, int version) {
        NavigableMap<Integer, FeatureView> versions = views.get(viewName);
        return versions == null
                ? Optional.empty()
                : Optional.ofNullable(versions.get(version));
    }

    /** View names, in first-publication order. */
    public List<String> viewNames() {
        return List.copyOf(views.keySet());
    }

    /** Published versions of a view, ascending; empty for unknown names. */
    public List<Integer> viewVersions(String viewName) {
        NavigableMap<Integer, FeatureView> versions = views.get(viewName);
        return versions == null ? List.of() : List.copyOf(versions.keySet());
    }

    /** Every published version of a view, oldest first. */
    public List<FeatureView> views(String viewName) {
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

    // ------------------------------------------------------------ ingestion

    /**
     * Records that {@code entityId}'s {@code featureName} became
     * {@code value} at {@code eventTime}. The value is type-checked
     * against the registered definition.
     */
    public void ingest(String entityId, String featureName, Object value, Instant eventTime) {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(eventTime, "eventTime");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        FeatureDef def = requireDefinition(featureName);
        Object normalized = def.type().normalize(featureName, value);
        history.computeIfAbsent(entityId, id -> new LinkedHashMap<>())
                .computeIfAbsent(featureName, name -> new TreeMap<>())
                .put(eventTime, normalized);
    }

    // -------------------------------------------------------------- serving

    /** The newest stored value, regardless of staleness. */
    public Optional<FeatureValue> latest(String entityId, String featureName) {
        requireDefinition(featureName);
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
        Objects.requireNonNull(instant, "instant");
        FeatureDef def = requireDefinition(featureName);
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
     * Assembles a feature vector for serving at {@code now}: each
     * requested feature's online value, or its declared default when
     * missing or stale. The result names every defaulted entry, so a
     * model (or a human) can tell real values from substitutes.
     */
    public FeatureVector vector(String entityId, List<String> featureNames, Instant now) {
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
        Objects.requireNonNull(featureNames, "featureNames");
        return assemble(entityId, featureNames, instant);
    }

    /** Serves exactly the features of {@code view}, in view order. */
    public FeatureVector vector(String entityId, FeatureView view, Instant now) {
        Objects.requireNonNull(view, "view");
        return assemble(entityId, view.features(), now);
    }

    /** The point-in-time twin of {@link #vector(String, FeatureView, Instant)}. */
    public FeatureVector vectorAsOf(String entityId, FeatureView view, Instant instant) {
        Objects.requireNonNull(view, "view");
        return assemble(entityId, view.features(), instant);
    }

    /**
     * Serves a pinned view version by name — what a deployed model
     * calls. An unpublished name or version throws rather than
     * silently serving some other feature set.
     */
    public FeatureVector vector(String entityId, String viewName, int version, Instant now) {
        return assemble(entityId, requireView(viewName, version).features(), now);
    }

    /** The point-in-time twin of the pinned-version {@link #vector}. */
    public FeatureVector vectorAsOf(String entityId, String viewName, int version, Instant instant) {
        return assemble(entityId, requireView(viewName, version).features(), instant);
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
