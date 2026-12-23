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
        Map<String, Object> values = new LinkedHashMap<>();
        Set<String> defaulted = new LinkedHashSet<>();
        for (String featureName : featureNames) {
            FeatureDef def = requireDefinition(featureName);
            Optional<FeatureValue> served = online(entityId, featureName, now);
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
