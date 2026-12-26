package com.karn.featurestore;

import java.util.List;

/**
 * The one JSON shape for audit events, shared by the CLI and HTTP
 * so the two surfaces cannot drift: sequence, action, subject (or
 * {@code null} when the event names nobody), and detail. A list
 * leads with its count and the newest sequence in it, so a polling
 * consumer can store {@code last_sequence} and ask for
 * {@code since} it next time without scanning the events.
 */
final class AuditJson {

    private AuditJson() {
    }

    static String render(AuditEvent event) {
        return Json.object(
                Json.field("sequence", Long.toString(event.sequence())),
                Json.field("action", Json.string(event.action().name())),
                Json.field("subject", event.subject() == null
                        ? "null" : Json.string(event.subject())),
                Json.field("detail", Json.string(event.detail())));
    }

    static String renderList(List<AuditEvent> events) {
        long last = events.isEmpty() ? 0 : events.get(events.size() - 1).sequence();
        return Json.object(
                Json.field("count", Integer.toString(events.size())),
                Json.field("last_sequence", Long.toString(last)),
                Json.field("events",
                        Json.array(events.stream().map(AuditJson::render).toList())));
    }
}
