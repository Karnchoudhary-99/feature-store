package com.karn.featurestore;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * What kind of mutation an {@link AuditEvent} records. One value per
 * state-changing operation the store offers, so the audit log can be
 * filtered to exactly the changes a reader cares about ("show me
 * every retirement", "when was this view published").
 *
 * <p>Reads are deliberately absent: serving a vector changes
 * nothing, and an audit log of reads would drown the mutations it
 * exists to explain. Refused operations are absent too — a rejected
 * registration or ingestion changed no state (batch ingestion is the
 * exception that proves the rule: its event counts the rejected rows
 * alongside the landed ones, because the batch as a whole did land).
 */
public enum AuditAction {
    FEATURE_REGISTERED,
    DERIVED_FEATURE_REGISTERED,
    VIEW_PUBLISHED,
    FEATURE_DEPRECATED,
    FEATURE_REACTIVATED,
    VALUE_INGESTED,
    BATCH_INGESTED,
    ENTITY_ERASED,
    ENTITY_FEATURE_ERASED,
    HISTORY_COMPACTED;

    /**
     * Parses an action name from a shell flag or query parameter:
     * case-insensitive, and hyphens read as underscores, so
     * {@code feature-registered} and {@code FEATURE_REGISTERED} name
     * the same action. An unknown name is an error listing the valid
     * ones — a typo must not read as "no such events".
     */
    public static AuditAction parse(String text) {
        Objects.requireNonNull(text, "text");
        String normalized = text.strip().toUpperCase(Locale.ROOT).replace('-', '_');
        for (AuditAction action : values()) {
            if (action.name().equals(normalized)) {
                return action;
            }
        }
        throw new IllegalArgumentException(
                "unknown audit action '" + text + "' (expected one of: "
                        + Arrays.stream(values()).map(AuditAction::name)
                                .collect(Collectors.joining(", "))
                        + ")");
    }
}
