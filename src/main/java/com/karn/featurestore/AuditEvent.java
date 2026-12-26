package com.karn.featurestore;

import java.util.Objects;

/**
 * One recorded mutation: its place in the store's history, what
 * happened, what it happened to, and the detail that makes the entry
 * useful later.
 *
 * <p>{@code sequence} starts at 1 and increases by one per event,
 * with no gaps, for the life of the store — including across a
 * snapshot save/restore, which carries the log verbatim. Ordering is
 * by sequence, not by clock: this store never reads the wall clock,
 * so an event claims "this happened after that", never a time it
 * cannot prove. Where the operation itself carries an instant (a
 * value's event time, a deprecation's decision time, a compaction
 * cutoff), that instant is in the {@code detail}.
 *
 * <p>{@code subject} is the feature or view the mutation touched
 * ({@code churn@v2} for a published view), or {@code null} when
 * naming the subject would defeat the operation: an entity erasure
 * records that an erasure happened and how much it removed, never
 * whose — a right-to-be-forgotten path that kept the entity id in
 * its own audit log would not have forgotten anything. For the same
 * reason no event ever carries an entity id or an ingested value:
 * the log explains the store's shape and lifecycle, it is not a
 * second copy of the data.
 */
public record AuditEvent(
        long sequence, AuditAction action, String subject, String detail) {

    public AuditEvent {
        if (sequence < 1) {
            throw new IllegalArgumentException(
                    "audit sequence must start at 1, got " + sequence);
        }
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(detail, "detail");
        if (subject != null && subject.isBlank()) {
            throw new IllegalArgumentException(
                    "audit subject must not be blank; use null when there is none");
        }
        detail = detail.strip();
        if (detail.isEmpty()) {
            throw new IllegalArgumentException(
                    "audit event for " + action + " needs a detail; a bare action"
                            + " leaves the next reader guessing what changed");
        }
    }

    /** Whether this event names the feature or view it touched. */
    public boolean hasSubject() {
        return subject != null;
    }

    /** One line for logs and demos. */
    public String summary() {
        return "#" + sequence + " " + action
                + (subject == null ? "" : " " + subject)
                + " — " + detail;
    }
}
