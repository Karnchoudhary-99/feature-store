package com.karn.featurestore;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * What changed in one entity's vector between two instants: one
 * {@link FeatureChange} per requested feature, in serving order,
 * judged by the serving rules at both ends. This is the answer to
 * "the prediction moved — which inputs moved?" that neither a
 * timeline (one feature's whole history) nor drift (a population
 * between windows) gives: per entry, the served value and status
 * then and now, with becoming-a-substitute named as its own kind
 * instead of hiding inside a value change.
 *
 * <p>The two instants are point-in-time reads, so a value recorded
 * after {@code to} is invisible to both sides and cannot leak into
 * the comparison; {@code from} after {@code to} is refused rather
 * than silently reversed, because before/after is the whole meaning
 * of the report. Equal instants are allowed and report every entry
 * unchanged — the sanity check that the comparison itself is sound.
 *
 * @param entityId the entity compared; an unknown entity compares
 *                 as still-defaulted everywhere, exactly as it
 *                 would serve at both instants
 * @param viewId   the pinned view compared ({@code churn@v2}), or
 *                 empty for an ad-hoc feature list
 * @param from     the earlier read instant
 * @param to       the later read instant, never before {@code from}
 * @param changes  one change per requested feature, in request
 *                 (serving) order; never empty, never duplicated
 */
public record VectorDiff(
        String entityId, String viewId, Instant from, Instant to,
        List<FeatureChange> changes) {

    public VectorDiff {
        Objects.requireNonNull(entityId, "entityId");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (to.isBefore(from)) {
            throw new IllegalArgumentException(
                    "diff instants must satisfy from <= to, got " + from
                            + " -> " + to + "; before/after is the"
                            + " meaning of the report, so a reversed"
                            + " pair is refused, not swapped");
        }
        Objects.requireNonNull(changes, "changes");
        if (changes.isEmpty()) {
            throw new IllegalArgumentException(
                    "a vector diff needs at least one entry");
        }
        changes = List.copyOf(changes);
        Set<String> seen = new LinkedHashSet<>();
        for (FeatureChange change : changes) {
            if (!seen.add(change.feature())) {
                throw new IllegalArgumentException(
                        "duplicate feature '" + change.feature()
                                + "' in vector diff");
            }
        }
    }

    /** Feature names in serving order — the positional contract. */
    public List<String> names() {
        return changes.stream().map(FeatureChange::feature).toList();
    }

    /** The change of one entry, if it was requested. */
    public Optional<FeatureChange> change(String featureName) {
        return changes.stream()
                .filter(change -> change.feature().equals(featureName))
                .findFirst();
    }

    /** Entries of one kind, in serving order. */
    public List<FeatureChange> ofKind(ChangeKind kind) {
        Objects.requireNonNull(kind, "kind");
        return changes.stream().filter(change -> change.kind() == kind).toList();
    }

    /** Names of the entries of one kind, in serving order. */
    public List<String> namesOfKind(ChangeKind kind) {
        return ofKind(kind).stream().map(FeatureChange::feature).toList();
    }

    /** Entries a model would notice: see {@link ChangeKind#changed()}. */
    public int changedCount() {
        return (int) changes.stream()
                .filter(change -> change.kind().changed()).count();
    }

    /**
     * True when no entry changed: every entry served the same
     * observed value twice, or the same default twice.
     */
    public boolean unchanged() {
        return changedCount() == 0;
    }

    /**
     * True when any entry stopped being data between the instants —
     * the silent-degradation signal, worth gating a job on.
     */
    public boolean anyBecameDefaulted() {
        return changes.stream().anyMatch(
                change -> change.kind() == ChangeKind.BECAME_DEFAULTED);
    }

    /** One line, then one indented line per entry. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("diff for ").append(entityId)
                .append(viewId.isEmpty() ? "" : " against " + viewId)
                .append(' ').append(from).append(" -> ").append(to)
                .append(": ").append(changedCount()).append('/')
                .append(changes.size()).append(" changed");
        List<String> becameDefaulted = namesOfKind(ChangeKind.BECAME_DEFAULTED);
        if (!becameDefaulted.isEmpty()) {
            out.append(", became defaulted ").append(becameDefaulted);
        }
        for (FeatureChange change : changes) {
            out.append('\n').append("  ").append(change.summary());
        }
        return out.toString();
    }
}
