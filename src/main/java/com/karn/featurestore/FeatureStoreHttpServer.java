package com.karn.featurestore;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;

/**
 * HTTP serving API over a {@link FeatureStore}, on the JDK's built-in
 * HTTP server — no runtime dependencies, like the rest of the store.
 *
 * <p>Routes (all responses are JSON; failures are
 * {@code {"error":"…"}} with a matching status code):
 *
 * <ul>
 *   <li>{@code GET /health} — liveness plus registry sizes</li>
 *   <li>{@code GET /features} / {@code GET /features/{name}} — the
 *       registered definitions, derived ones flagged with inputs;
 *       {@code GET /features/{name}/lineage} — what the feature
 *       reads, what reads it, and which published view versions a
 *       change to it would affect</li>
 *   <li>{@code GET /views} / {@code GET /views/{name}} /
 *       {@code GET /views/{name}/{version}} — published views
 *       (latest, or one exact pinned version)</li>
 *   <li>{@code GET /entities/{id}/features?names=a,b&at=<instant>} —
 *       an online vector; {@code at} defaults to now and doubles as
 *       the point-in-time read when given a past instant</li>
 *   <li>{@code GET /entities/{id}/views/{name}?version=1&at=<instant>}
 *       — a vector in pinned view order; omitting {@code version}
 *       serves the latest and the response names the version served</li>
 *   <li>{@code GET /entities/{id}/explain?names=a,b&at=<instant>} and
 *       {@code GET /entities/{id}/views/{name}/explain?version=1
 *       &at=<instant>} — why that vector holds what it holds: every
 *       entry's status (fresh / stale / missing / unavailable), the
 *       event, age and TTL behind it, and a derived entry's inputs
 *       nested the same way; the same JSON shape as the CLI
 *       {@code explain} command</li>
 *   <li>{@code GET /entities/{id}/timeline?feature=<name>
 *       &from=<instant>&to=<instant>&limit=<n>} — one entity's
 *       observed history for one feature, oldest first, with each
 *       value's serving span and the stale gaps between ageing out
 *       and the next arrival; the window is {@code [from, to)} on
 *       event time (either bound optional), {@code limit} keeps
 *       the newest entries and truncation is stated, a derived
 *       feature's timeline is reconstructed from its inputs, and
 *       the JSON shape is the CLI {@code timeline} command's</li>
 *   <li>{@code GET /entities/{id}/diff?names=a,b&from=<instant>
 *       &to=<instant>} and {@code GET /entities/{id}/views/{name}
 *       /diff?version=1&from=<instant>&to=<instant>} — what changed
 *       in that vector between the two instants: each entry's served
 *       value and status then and now, classified (unchanged /
 *       value_changed / became_observed / became_defaulted /
 *       still_defaulted), so an entry that quietly became a
 *       substitute is named instead of hiding in a value change;
 *       both instants are required (never a silent "now"), a
 *       reversed pair is a 400, and the JSON shape is the CLI
 *       {@code diff} command's</li>
 *   <li>{@code POST /batch-score?view=churn&version=1&at=<instant>}
 *       — score many entities at one instant; the body is one entity
 *       id per line ({@code #} comments ignored, duplicates refused),
 *       {@code names=a,b} scores an ad-hoc list instead of a view,
 *       and the response leads with the coverage summary so a caller
 *       can refuse a batch that is mostly substitutes</li>
 *   <li>{@code POST /ingest} — one JSON row
 *       ({@code entity_id, feature, value, event_time})</li>
 *   <li>{@code POST /ingest/batch?format=jsonl|csv} — a batch body;
 *       good rows land, bad rows are reported by line, exactly as
 *       the library batch ingestion behaves</li>
 *   <li>{@code GET /freshness?at=<instant>} — per-feature
 *       staleness/coverage across every known entity at that instant
 *       (default now); {@code view} + {@code version} scope it to a
 *       pinned view, {@code GET /freshness/{name}} is one feature</li>
 *   <li>{@code GET /expiry?within_days=5&at=<instant>} — which
 *       currently-fresh values stop being fresh inside the horizon
 *       if nothing new is ingested (exactly one of
 *       {@code within_days} / {@code within_hours} /
 *       {@code within_minutes}, required — never a default horizon
 *       nobody chose); {@code view} + {@code version} scope it to a
 *       pinned view, {@code GET /expiry/{name}} is one feature, and
 *       the JSON shape is the CLI {@code expiry} command's</li>
 *   <li>{@code GET /availability?from=<instant>&to=<instant>} —
 *       how available each feature was over the window
 *       {@code [from, to)}: fresh/stale/missing entity-time and the
 *       outage gaps, so an outage that recovered still counts;
 *       {@code view} + {@code version} scope it to a pinned view,
 *       {@code GET /availability/{name}} is one feature, and the
 *       JSON shape is the CLI {@code availability} command's</li>
 *   <li>{@code GET /distribution?from=<instant>&to=<instant>} —
 *       per-feature distribution of observed values over the window
 *       {@code [from, to)}; {@code view} + {@code version} scope it,
 *       {@code GET /distribution/{name}} is one feature</li>
 *   <li>{@code GET /audit?action=…&subject=…&since=…&limit=…} —
 *       the audit log, oldest first, filters combining; read-only,
 *       and no event carries an entity id or an ingested value</li>
 *   <li>{@code GET /correlation?at=<instant>} — how numeric
 *       features move together across entities at that instant
 *       (default now): Pearson + Spearman over entities fresh on
 *       both, strongest pair first, non-numeric features named as
 *       skipped; {@code view} + {@code version} scope it to a
 *       pinned view, {@code names=a,b,c} to an ad-hoc list, and
 *       {@code GET /correlation/pair?a=<name>&b=<name>} is one
 *       pair; fewer than three paired entities or a constant
 *       series is undefined with the reason named, never 0, and
 *       the JSON shape is the CLI {@code correlation} command's</li>
 *   <li>{@code GET /cohort?where=spend_7d:gte:30;plan:eq:pro
 *       &at=<instant>&limit=N} — which entities' fresh observed
 *       values satisfy every clause at that instant (default now);
 *       clauses are {@code feature:operator:value} separated by
 *       {@code ;}, exactly the CLI {@code cohort} command's
 *       {@code --where}; an entity defaulted on any clause feature
 *       is excluded and counted, never matched on its default,
 *       {@code limit} caps the listed matches while
 *       {@code total_matches} counts everyone, and the JSON shape
 *       is the CLI command's</li>
 *   <li>{@code GET /drift?baseline_from=…&baseline_to=…&current_from=…
 *       &current_to=…} — per-feature drift (PSI and friends) between
 *       the two windows; scoping as above,
 *       {@code GET /drift/{name}} is one feature</li>
 * </ul>
 *
 * <p>Requests dispatch on a thread pool under the store's own lock:
 * GET routes take the read lock and run in parallel with library
 * serving, POST routes take the write lock and are exclusive, and
 * either way a route's several store calls describe one instant.
 * Binds loopback by default — put a real gateway in front before
 * exposing it beyond the host; there is deliberately no auth in
 * this layer.
 */
public final class FeatureStoreHttpServer implements AutoCloseable {

    /** Request bodies larger than this are refused with 413. */
    static final int MAX_BODY_BYTES = 1 << 20;

    private final FeatureStore store;
    private final HttpServer server;

    /** Loopback server; {@code port} 0 picks a free ephemeral port. */
    public FeatureStoreHttpServer(FeatureStore store, int port) throws IOException {
        this(store, InetAddress.getLoopbackAddress(), port);
    }

    public FeatureStoreHttpServer(FeatureStore store, InetAddress bind, int port)
            throws IOException {
        this.store = Objects.requireNonNull(store, "store");
        Objects.requireNonNull(bind, "bind");
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be 0-65535, got " + port);
        }
        this.server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        this.server.createContext("/", this::handle);
        this.server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "feature-store-http");
            thread.setDaemon(true);
            return thread;
        }));
    }

    public void start() {
        server.start();
    }

    /** The port actually bound (resolves the ephemeral port after start). */
    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // -------------------------------------------------------------- routing

    /** One routed response: HTTP status plus the JSON body. */
    record Response(int status, String json) {
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String body = exchange.getRequestMethod().equals("POST")
                    ? readBody(exchange) : "";
            Response response = dispatch(exchange.getRequestMethod(),
                    exchange.getRequestURI().getRawPath(),
                    exchange.getRequestURI().getRawQuery(), body);
            respond(exchange, response.status(), response.json());
        } catch (HttpError error) {
            respond(exchange, error.status, Json.error(error.getMessage()));
        } finally {
            exchange.close();
        }
    }

    /**
     * Routes one request without a socket: the socket adapter above is
     * a thin shell over this, so routing, validation and JSON shapes
     * are testable (and demoable) without binding a port. Errors come
     * back as the same {@code {"error":"…"}} body a caller would see.
     */
    Response dispatch(String method, String rawPath, String rawQuery, String body) {
        if (body != null && body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            return new Response(413,
                    Json.error("request body exceeds " + MAX_BODY_BYTES + " bytes"));
        }
        try {
            // The store's own lock, not a monitor on the store object:
            // GET routes are reads and run in parallel with library
            // serving, POST routes are mutations and are exclusive —
            // and either way a route's several store calls describe
            // one instant, never a mix of before and after a
            // concurrent ingest. A non-GET/POST method takes the write
            // side and is refused by the route's method check.
            String safeBody = body == null ? "" : body;
            return "GET".equals(method)
                    ? store.inReadLock(() -> route(method, rawPath, rawQuery, safeBody))
                    : store.inWriteLock(() -> route(method, rawPath, rawQuery, safeBody));
        } catch (HttpError error) {
            return new Response(error.status, Json.error(error.getMessage()));
        } catch (IllegalArgumentException error) {
            return new Response(400, Json.error(String.valueOf(error.getMessage())));
        } catch (RuntimeException error) {
            // Never leak a stack trace to a caller; the shape stays JSON.
            return new Response(500, Json.error("internal error"));
        }
    }

    private Response route(String method, String rawPath, String rawQuery, String body) {
        List<String> path = pathSegments(rawPath);
        Map<String, String> query = queryParams(rawQuery);

        if (path.equals(List.of("health"))) {
            requireMethod(method, "GET", "/health");
            return health();
        } else if (!path.isEmpty() && path.get(0).equals("features")) {
            requireMethod(method, "GET", "/features");
            return features(path);
        } else if (path.equals(List.of("deprecated"))) {
            requireMethod(method, "GET", "/deprecated");
            return new Response(200, DeprecationJson.renderUsageList(store.deprecatedUsage()));
        } else if (path.equals(List.of("audit"))) {
            requireMethod(method, "GET", "/audit");
            return audit(query);
        } else if (!path.isEmpty() && path.get(0).equals("views")) {
            requireMethod(method, "GET", "/views");
            return views(path);
        } else if (path.size() >= 3 && path.get(0).equals("entities")) {
            requireMethod(method, "GET", "/entities/{id}/…");
            return serveEntity(path, query);
        } else if (!path.isEmpty() && path.get(0).equals("freshness")) {
            requireMethod(method, "GET", "/freshness");
            return freshness(path, query);
        } else if (!path.isEmpty() && path.get(0).equals("expiry")) {
            requireMethod(method, "GET", "/expiry");
            return expiry(path, query);
        } else if (!path.isEmpty() && path.get(0).equals("availability")) {
            requireMethod(method, "GET", "/availability");
            return availability(path, query);
        } else if (!path.isEmpty() && path.get(0).equals("distribution")) {
            requireMethod(method, "GET", "/distribution");
            return distribution(path, query);
        } else if (!path.isEmpty() && path.get(0).equals("correlation")) {
            requireMethod(method, "GET", "/correlation");
            return correlation(path, query);
        } else if (path.equals(List.of("cohort"))) {
            requireMethod(method, "GET", "/cohort");
            return cohort(query);
        } else if (!path.isEmpty() && path.get(0).equals("drift")) {
            requireMethod(method, "GET", "/drift");
            return drift(path, query);
        } else if (path.equals(List.of("batch-score"))) {
            requireMethod(method, "POST", "/batch-score");
            return batchScore(query, body);
        } else if (!path.isEmpty() && path.get(0).equals("ingest")) {
            requireMethod(method, "POST", "/ingest");
            return ingest(path, query, body);
        } else {
            throw new HttpError(404, "no such route: " + method + " /"
                    + String.join("/", path));
        }
    }

    /**
     * The audit log over HTTP: same filters, same JSON shape as the
     * CLI {@code audit} command. Read-only — there is no route that
     * writes, trims or clears history.
     */
    private Response audit(Map<String, String> query) {
        java.util.stream.Stream<AuditEvent> events = store.auditLog().stream();
        if (query.get("action") != null) {
            // Unknown actions throw from AuditAction.parse and land
            // as a 400 listing the valid names.
            AuditAction action = AuditAction.parse(query.get("action"));
            events = events.filter(event -> event.action() == action);
        }
        if (query.get("subject") != null) {
            String subject = query.get("subject");
            events = events.filter(event -> subject.equals(event.subject()));
        }
        if (query.get("since") != null) {
            long since = parseSequence(query.get("since"));
            events = events.filter(event -> event.sequence() > since);
        }
        List<AuditEvent> filtered = events.toList();
        if (query.get("limit") != null) {
            int limit = parseLimit(query.get("limit"));
            if (filtered.size() > limit) {
                filtered = filtered.subList(filtered.size() - limit, filtered.size());
            }
        }
        return new Response(200, AuditJson.renderList(filtered));
    }

    private long parseSequence(String raw) {
        try {
            long sequence = Long.parseLong(raw.strip());
            if (sequence < 0) {
                throw new NumberFormatException("negative");
            }
            return sequence;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "since must be a non-negative audit sequence, got '" + raw + "'");
        }
    }

    private int parseLimit(String raw) {
        try {
            int limit = Integer.parseInt(raw.strip());
            if (limit < 1) {
                throw new NumberFormatException("not positive");
            }
            return limit;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "limit must be a positive integer, got '" + raw + "'");
        }
    }

    private void requireMethod(String method, String expected, String route) {
        if (!method.equals(expected)) {
            throw new HttpError(405, route + " needs " + expected + ", got " + method);
        }
    }

    // ------------------------------------------------------------ discovery

    private Response health() {
        return new Response(200, Json.object(
                Json.field("status", Json.string("ok")),
                Json.field("features", Json.value(store.featureNames().size())),
                Json.field("derived_features", Json.value(store.derivedNames().size())),
                Json.field("views", Json.value(store.viewNames().size())),
                Json.field("entities", Json.value(store.entityIds().size()))));
    }

    private Response features(List<String> path) {
        if (path.size() == 1) {
            List<String> rendered = new ArrayList<>();
            for (String name : store.featureNames()) {
                rendered.add(featureJson(name));
            }
            return new Response(200,
                    Json.object(Json.field("features", Json.array(rendered))));
        }
        if (path.size() == 2) {
            String name = path.get(1);
            if (store.definition(name).isEmpty()) {
                throw new HttpError(404, "unknown feature '" + name + "'");
            }
            return new Response(200, featureJson(name));
        }
        if (path.size() == 3 && path.get(2).equals("lineage")) {
            String name = path.get(1);
            if (store.definition(name).isEmpty()) {
                throw new HttpError(404, "unknown feature '" + name + "'");
            }
            return new Response(200, LineageJson.render(store.lineage(name)));
        }
        throw new HttpError(404, "no such route: GET /" + String.join("/", path));
    }

    private String featureJson(String name) {
        FeatureDef def = store.definition(name).orElseThrow();
        List<String> fields = new ArrayList<>(List.of(
                Json.field("name", Json.string(def.name())),
                Json.field("type", Json.string(def.type().name())),
                Json.field("default", Json.value(def.defaultValue())),
                Json.field("ttl_seconds", def.ttl() == null
                        ? "null" : Json.value(def.ttl().toSeconds())),
                Json.field("derived", Json.value(store.isDerived(name))),
                Json.field("constraints", constraintsJson(def.constraints()))));
        store.derivedFeature(name).ifPresent(derived -> fields.add(
                Json.field("inputs", Json.stringArray(derived.inputs()))));
        fields.add(Json.field("deprecated", Json.value(store.isDeprecated(name))));
        fields.add(Json.field("deprecation",
                DeprecationJson.render(store.deprecation(name))));
        return Json.object(fields.toArray(new String[0]));
    }

    /** Declared value domain as JSON: null when unconstrained. */
    private static String constraintsJson(ValueConstraints constraints) {
        if (constraints.isEmpty()) {
            return "null";
        }
        List<String> fields = new ArrayList<>();
        if (constraints.min() != null) {
            fields.add(Json.field("min", Json.value(constraints.min())));
        }
        if (constraints.max() != null) {
            fields.add(Json.field("max", Json.value(constraints.max())));
        }
        if (!constraints.allowedValues().isEmpty()) {
            fields.add(Json.field("allowed",
                    Json.stringArray(constraints.allowedValues())));
        }
        return Json.object(fields.toArray(new String[0]));
    }

    private Response views(List<String> path) {
        if (path.size() == 1) {
            List<String> rendered = new ArrayList<>();
            for (String name : store.viewNames()) {
                for (FeatureView view : store.views(name)) {
                    rendered.add(viewJson(view));
                }
            }
            return new Response(200,
                    Json.object(Json.field("views", Json.array(rendered))));
        }
        if (path.size() == 2 || path.size() == 3) {
            String name = path.get(1);
            FeatureView view = path.size() == 2
                    ? store.view(name).orElseThrow(
                            () -> new HttpError(404, "unknown view '" + name + "'"))
                    : store.view(name, parseVersion(path.get(2))).orElseThrow(
                            () -> new HttpError(404, "unknown view '" + name + "@v"
                                    + parseVersion(path.get(2)) + "'; published versions are "
                                    + store.viewVersions(name)));
            return new Response(200, viewJson(view));
        }
        throw new HttpError(404, "no such route: GET /" + String.join("/", path));
    }

    private String viewJson(FeatureView view) {
        return Json.object(
                Json.field("name", Json.string(view.name())),
                Json.field("version", Json.value(view.version())),
                Json.field("id", Json.string(view.id())),
                Json.field("features", Json.stringArray(view.features())),
                Json.field("description", Json.string(view.description())));
    }

    /** Accepts {@code 2} and {@code v2}; anything else is a 400. */
    private int parseVersion(String raw) {
        String digits = raw.startsWith("v") ? raw.substring(1) : raw;
        try {
            int version = Integer.parseInt(digits);
            if (version < 1) {
                throw new NumberFormatException("version < 1");
            }
            return version;
        } catch (NumberFormatException e) {
            throw new HttpError(400, "view version must be a positive integer, got '"
                    + raw + "'");
        }
    }

    // -------------------------------------------------------------- serving

    private Response serveEntity(List<String> path, Map<String, String> query) {
        String entityId = path.get(1);
        if (entityId.isBlank()) {
            throw new HttpError(400, "entity id must not be blank");
        }
        if (path.size() == 3 && path.get(2).equals("timeline")) {
            return timeline(entityId, query);
        }
        if (path.size() == 3 && path.get(2).equals("diff")) {
            List<String> names = parseNames(query.get("names"));
            return new Response(200, DiffJson.render(store.diff(
                    entityId, names,
                    requiredInstant("from", query.get("from")),
                    requiredInstant("to", query.get("to")))));
        }
        if (path.size() == 5 && path.get(2).equals("views")
                && path.get(4).equals("diff")) {
            FeatureView view = resolveEntityView(path.get(3), query);
            return new Response(200, DiffJson.render(store.diff(
                    entityId, view,
                    requiredInstant("from", query.get("from")),
                    requiredInstant("to", query.get("to")))));
        }
        Instant at = parseAt(query.get("at"));
        if (path.size() == 3 && path.get(2).equals("features")) {
            List<String> names = parseNames(query.get("names"));
            FeatureVector vector = store.vector(entityId, names, at);
            return new Response(200, vectorJson(entityId, null, at, vector));
        }
        if (path.size() == 3 && path.get(2).equals("explain")) {
            List<String> names = parseNames(query.get("names"));
            return new Response(200, ExplanationJson.render(
                    store.explain(entityId, names, at)));
        }
        if (path.size() == 4 && path.get(2).equals("views")) {
            FeatureView view = resolveEntityView(path.get(3), query);
            FeatureVector vector = store.vector(entityId, view, at);
            return new Response(200, vectorJson(entityId, view.id(), at, vector));
        }
        if (path.size() == 5 && path.get(2).equals("views")
                && path.get(4).equals("explain")) {
            FeatureView view = resolveEntityView(path.get(3), query);
            return new Response(200, ExplanationJson.render(
                    store.explain(entityId, view, at)));
        }
        throw new HttpError(404, "no such route: GET /" + String.join("/", path));
    }

    /**
     * One entity's timeline for one feature. The feature is
     * required and must be registered (404, like the discovery
     * routes — a typo must not read as an empty history); an
     * unknown entity is an empty timeline, exactly as it serves
     * fully defaulted.
     */
    private Response timeline(String entityId, Map<String, String> query) {
        String feature = query.get("feature");
        if (feature == null || feature.isBlank()) {
            throw new HttpError(400,
                    "query parameter 'feature' is required (one feature name)");
        }
        feature = feature.strip();
        if (store.definition(feature).isEmpty()) {
            throw new HttpError(404, "unknown feature '" + feature + "'");
        }
        Instant from = parseInstantParam("from", query.get("from"));
        Instant to = parseInstantParam("to", query.get("to"));
        int limit = query.get("limit") == null
                ? 0 : parseLimit(query.get("limit"));
        return new Response(200, TimelineJson.render(
                store.timeline(entityId, feature, from, to, limit)));
    }

    /** An optional instant parameter: ISO-8601 or epoch seconds. */
    private Instant parseInstantParam(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw.strip());
        } catch (DateTimeParseException notIso) {
            try {
                return Instant.ofEpochSecond(Long.parseLong(raw.strip()));
            } catch (NumberFormatException | java.time.DateTimeException e) {
                throw new HttpError(400,
                        "'" + name + "' must be an ISO-8601 instant or epoch"
                                + " seconds, got '" + raw + "'");
            }
        }
    }

    /**
     * A required instant parameter: both diff ends must be named,
     * because a comparison against a silently-defaulted "now" would
     * move every time it ran and not say which now it meant.
     */
    private Instant requiredInstant(String name, String raw) {
        Instant instant = parseInstantParam(name, raw);
        if (instant == null) {
            throw new HttpError(400,
                    "query parameter '" + name + "' is required"
                            + " (an ISO-8601 instant or epoch seconds)");
        }
        return instant;
    }

    /**
     * The view an entity route names: the exact pinned version when
     * {@code version} is given, the latest otherwise; an unpublished
     * name or version is a 404 naming what is published — never a
     * silent substitute, for serving and explaining alike.
     */
    private FeatureView resolveEntityView(String viewName, Map<String, String> query) {
        if (query.containsKey("version")) {
            int version = parseVersion(query.get("version"));
            return store.view(viewName, version).orElseThrow(() -> new HttpError(404,
                    "unknown view '" + viewName + "@v" + version
                            + "'; published versions are " + store.viewVersions(viewName)));
        }
        return store.view(viewName).orElseThrow(
                () -> new HttpError(404, "unknown view '" + viewName + "'"));
    }

    private String vectorJson(String entityId, String viewId, Instant at,
            FeatureVector vector) {
        List<String> fields = new ArrayList<>();
        fields.add(Json.field("entity_id", Json.string(entityId)));
        if (viewId != null) {
            fields.add(Json.field("view", Json.string(viewId)));
        }
        fields.add(Json.field("at", Json.string(at.toString())));
        fields.add(Json.field("features", Json.scalarObject(vector.values())));
        // Defaulted names in serving order, so a caller can tell real
        // values from substitutes without a second lookup.
        List<String> defaulted = vector.names().stream()
                .filter(vector::wasDefaulted).toList();
        fields.add(Json.field("defaulted", Json.stringArray(defaulted)));
        return Json.object(fields.toArray(new String[0]));
    }

    private List<String> parseNames(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new HttpError(400,
                    "query parameter 'names' is required (comma-separated feature names)");
        }
        List<String> names = new ArrayList<>();
        for (String part : raw.split(",", -1)) {
            String name = part.strip();
            if (name.isEmpty()) {
                throw new HttpError(400, "'names' contains an empty feature name");
            }
            if (names.contains(name)) {
                throw new HttpError(400, "duplicate feature '" + name + "' in 'names'");
            }
            names.add(name);
        }
        return names;
    }

    /** {@code at} is an ISO-8601 instant or epoch seconds; absent means now. */
    private Instant parseAt(String raw) {
        if (raw == null || raw.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(raw.strip());
        } catch (DateTimeParseException notIso) {
            try {
                return Instant.ofEpochSecond(Long.parseLong(raw.strip()));
            } catch (NumberFormatException | java.time.DateTimeException e) {
                throw new HttpError(400,
                        "'at' must be an ISO-8601 instant or epoch seconds, got '" + raw + "'");
            }
        }
    }

    // -------------------------------------------------------- batch scoring

    private Response batchScore(Map<String, String> query, String body) {
        boolean hasView = query.get("view") != null
                && !query.get("view").isBlank();
        boolean hasNames = query.containsKey("names");
        if (hasView == hasNames) {
            throw new HttpError(400,
                    "give exactly one of 'view' (optionally pinned with"
                            + " 'version') or 'names=a,b,c'");
        }
        Instant at = parseAt(query.get("at"));
        List<String> entities = EntityList.parse(body);
        BatchScoreResult result;
        if (hasView) {
            result = store.batchScore(entities, resolveView(query), at);
        } else {
            if (query.containsKey("version")) {
                throw new HttpError(400, "'version' needs a 'view' to pin");
            }
            result = store.batchScore(entities,
                    parseNames(query.get("names")), at);
        }
        return new Response(200, BatchScoreJson.render(result));
    }

    // ----------------------------------------------------- freshness report

    private Response freshness(List<String> path, Map<String, String> query) {
        Instant at = parseAt(query.get("at"));
        if (path.size() == 2) {
            String name = path.get(1);
            if (store.definition(name).isEmpty()) {
                throw new HttpError(404, "unknown feature '" + name + "'");
            }
            List<String> fields = new ArrayList<>();
            fields.add(Json.field("at", Json.string(at.toString())));
            fields.addAll(freshnessFields(store.freshness(name, at)));
            return new Response(200, Json.object(fields.toArray(new String[0])));
        }
        if (path.size() != 1) {
            throw new HttpError(404, "no such route: GET /" + String.join("/", path));
        }
        FreshnessReport report;
        String viewName = query.get("view");
        if (viewName == null || viewName.isBlank()) {
            if (query.containsKey("version")) {
                throw new HttpError(400, "'version' needs a 'view' to pin");
            }
            report = store.freshness(at);
        } else if (query.containsKey("version")) {
            int version = parseVersion(query.get("version"));
            if (store.view(viewName, version).isEmpty()) {
                throw new HttpError(404, "unknown view '" + viewName + "@v" + version
                        + "'; published versions are " + store.viewVersions(viewName));
            }
            report = store.freshness(viewName, version, at);
        } else {
            FeatureView view = store.view(viewName).orElseThrow(
                    () -> new HttpError(404, "unknown view '" + viewName + "'"));
            report = store.freshness(view, at);
        }
        List<String> rows = new ArrayList<>();
        for (FeatureFreshness row : report.features()) {
            rows.add(Json.object(freshnessFields(row).toArray(new String[0])));
        }
        List<String> fields = new ArrayList<>(List.of(
                Json.field("at", Json.string(report.at().toString()))));
        if (!report.viewId().isEmpty()) {
            fields.add(Json.field("view", Json.string(report.viewId())));
        }
        fields.add(Json.field("entities", Json.value(report.entities())));
        fields.add(Json.field("mean_fresh_rate", Json.value(report.meanFreshRate())));
        fields.add(Json.field("fully_fresh", Json.value(report.fullyFresh())));
        fields.add(Json.field("features", Json.array(rows)));
        return new Response(200, Json.object(fields.toArray(new String[0])));
    }

    private List<String> freshnessFields(FeatureFreshness row) {
        return List.of(
                Json.field("feature", Json.string(row.featureName())),
                Json.field("derived", Json.value(row.derived())),
                Json.field("status", Json.string(row.status().name())),
                Json.field("ttl_seconds", row.ttl() == null
                        ? "null" : Json.value(row.ttl().toSeconds())),
                Json.field("entities", Json.value(row.entities())),
                Json.field("fresh", Json.value(row.fresh())),
                Json.field("stale", Json.value(row.stale())),
                Json.field("missing", Json.value(row.missing())),
                Json.field("unavailable", Json.value(row.unavailable())),
                Json.field("fresh_rate", Json.value(row.freshRate())),
                Json.field("present_rate", Json.value(row.presentRate())),
                Json.field("newest_event_time", row.newestEventTime() == null
                        ? "null" : Json.string(row.newestEventTime().toString())),
                Json.field("oldest_event_time", row.oldestEventTime() == null
                        ? "null" : Json.string(row.oldestEventTime().toString())),
                Json.field("median_age_seconds", row.medianAge() == null
                        ? "null" : Json.value(row.medianAge().toMillis() / 1000.0)),
                Json.field("max_age_seconds", row.maxAge() == null
                        ? "null" : Json.value(row.maxAge().toMillis() / 1000.0)),
                Json.field("stale_entities", Json.stringArray(row.staleEntityIds())),
                Json.field("missing_entities", Json.stringArray(row.missingEntityIds())),
                Json.field("unavailable_entities",
                        Json.stringArray(row.unavailableEntityIds())));
    }


    // ----------------------------------------------------- expiry forecast

    private Response expiry(List<String> path, Map<String, String> query) {
        Instant at = parseAt(query.get("at"));
        Duration horizon = horizon(query);
        if (path.size() == 2) {
            String name = path.get(1);
            requireKnownFeature(name);
            return new Response(200, ExpiryJson.renderFeature(
                    store.expiry(name, at, horizon), at, horizon));
        }
        if (path.size() != 1) {
            throw new HttpError(404, "no such route: GET /" + String.join("/", path));
        }
        FeatureView view = resolveView(query);
        ExpiryForecast forecast = view == null
                ? store.expiryForecast(at, horizon)
                : store.expiryForecast(view, at, horizon);
        return new Response(200, ExpiryJson.render(forecast));
    }

    /**
     * Exactly one of within_days / within_hours / within_minutes, a
     * positive whole number — the horizon is required, never
     * defaulted to a window nobody chose, matching the CLI.
     */
    private Duration horizon(Map<String, String> query) {
        String[] params = {"within_days", "within_hours", "within_minutes"};
        String given = null;
        for (String param : params) {
            if (query.containsKey(param)) {
                if (given != null) {
                    throw new HttpError(400,
                            "give exactly one of within_days, within_hours, "
                                    + "within_minutes");
                }
                given = param;
            }
        }
        if (given == null) {
            throw new HttpError(400,
                    "one of within_days, within_hours, within_minutes is "
                            + "required (the horizon is never defaulted)");
        }
        long amount;
        try {
            amount = Long.parseLong(query.get(given).strip());
        } catch (NumberFormatException e) {
            throw new HttpError(400,
                    "'" + given + "' must be a positive whole number, got '"
                            + query.get(given) + "'");
        }
        if (amount <= 0) {
            throw new HttpError(400,
                    "'" + given + "' must be positive, got " + amount);
        }
        return switch (given) {
            case "within_days" -> Duration.ofDays(amount);
            case "within_hours" -> Duration.ofHours(amount);
            default -> Duration.ofMinutes(amount);
        };
    }

    // ------------------------------------------------- availability report

    private Response availability(List<String> path, Map<String, String> query) {
        Instant from = requiredInstant(query, "from");
        Instant to = requiredInstant(query, "to");
        if (path.size() == 2) {
            String name = path.get(1);
            requireKnownFeature(name);
            return new Response(200, AvailabilityJson.renderFeature(
                    store.availability(name, from, to), from, to));
        }
        if (path.size() != 1) {
            throw new HttpError(404, "no such route: GET /" + String.join("/", path));
        }
        FeatureView view = resolveView(query);
        AvailabilityReport report = view == null
                ? store.availability(from, to)
                : store.availability(view, from, to);
        return new Response(200, AvailabilityJson.render(report));
    }

    // ---------------------------------------------- distribution and drift

    private Response distribution(List<String> path, Map<String, String> query) {
        Instant from = requiredInstant(query, "from");
        Instant to = requiredInstant(query, "to");
        if (path.size() == 2) {
            String name = path.get(1);
            requireKnownFeature(name);
            return new Response(200, Json.object(
                    distributionFields(store.distribution(name, from, to))
                            .toArray(new String[0])));
        }
        if (path.size() != 1) {
            throw new HttpError(404, "no such route: GET /" + String.join("/", path));
        }
        FeatureView view = resolveView(query);
        DistributionReport report = view == null
                ? store.distribution(from, to)
                : store.distribution(view, from, to);
        List<String> rows = new ArrayList<>();
        for (FeatureDistribution row : report.features()) {
            rows.add(Json.object(distributionFields(row).toArray(new String[0])));
        }
        List<String> fields = new ArrayList<>(List.of(
                Json.field("from", Json.string(report.from().toString())),
                Json.field("to", Json.string(report.to().toString()))));
        if (!report.viewId().isEmpty()) {
            fields.add(Json.field("view", Json.string(report.viewId())));
        }
        fields.add(Json.field("features", Json.array(rows)));
        return new Response(200, Json.object(fields.toArray(new String[0])));
    }

    private Response drift(List<String> path, Map<String, String> query) {
        Instant baselineFrom = requiredInstant(query, "baseline_from");
        Instant baselineTo = requiredInstant(query, "baseline_to");
        Instant currentFrom = requiredInstant(query, "current_from");
        Instant currentTo = requiredInstant(query, "current_to");
        if (path.size() == 2) {
            String name = path.get(1);
            requireKnownFeature(name);
            return new Response(200, Json.object(
                    driftFields(store.drift(name,
                            baselineFrom, baselineTo, currentFrom, currentTo))
                            .toArray(new String[0])));
        }
        if (path.size() != 1) {
            throw new HttpError(404, "no such route: GET /" + String.join("/", path));
        }
        FeatureView view = resolveView(query);
        DriftReport report = view == null
                ? store.drift(baselineFrom, baselineTo, currentFrom, currentTo)
                : store.drift(view, baselineFrom, baselineTo, currentFrom, currentTo);
        List<String> rows = new ArrayList<>();
        for (FeatureDrift row : report.features()) {
            rows.add(Json.object(driftFields(row).toArray(new String[0])));
        }
        List<String> fields = new ArrayList<>(List.of(
                Json.field("baseline_from", Json.string(report.baselineFrom().toString())),
                Json.field("baseline_to", Json.string(report.baselineTo().toString())),
                Json.field("current_from", Json.string(report.currentFrom().toString())),
                Json.field("current_to", Json.string(report.currentTo().toString()))));
        if (!report.viewId().isEmpty()) {
            fields.add(Json.field("view", Json.string(report.viewId())));
        }
        fields.add(Json.field("drifted", Json.stringArray(
                report.drifted().stream().map(FeatureDrift::featureName).toList())));
        fields.add(Json.field("insufficient_data", Json.stringArray(
                report.insufficientData().stream()
                        .map(FeatureDrift::featureName).toList())));
        fields.add(Json.field("features", Json.array(rows)));
        return new Response(200, Json.object(fields.toArray(new String[0])));
    }

// ------------------------------------------------------ correlation

    private Response correlation(List<String> path, Map<String, String> query) {
        Instant at = parseAt(query.get("at"));
        if (path.size() == 2 && path.get(1).equals("pair")) {
            String a = requiredName(query, "a");
            String b = requiredName(query, "b");
            requireKnownFeature(a);
            requireKnownFeature(b);
            // A non-numeric side is refused by the library (400):
            // correlation is not defined for it, and the error
            // names the type it found.
            return new Response(200, CorrelationJson.renderPairStandalone(
                    store.correlation(a, b, at)));
        }
        if (path.size() != 1) {
            throw new HttpError(404, "no such route: GET /" + String.join("/", path));
        }
        boolean hasNames = query.containsKey("names");
        boolean hasView = query.get("view") != null
                && !query.get("view").isBlank();
        if (hasNames && hasView) {
            throw new HttpError(400,
                    "give only one of 'view' (optionally pinned with"
                            + " 'version') or 'names=a,b,c'");
        }
        CorrelationReport report;
        if (hasNames) {
            if (query.containsKey("version")) {
                throw new HttpError(400, "'version' needs a 'view' to pin");
            }
            report = store.correlations(parseNames(query.get("names")), at);
        } else {
            FeatureView view = resolveView(query);
            report = view == null
                    ? store.correlations(at)
                    : store.correlations(view, at);
        }
        return new Response(200, CorrelationJson.render(report));
    }

    private Response cohort(Map<String, String> query) {
        String where = query.get("where");
        if (where == null || where.isBlank()) {
            throw new HttpError(400,
                    "query parameter 'where' is required (clauses like "
                            + "'spend_7d:gte:30;plan:eq:pro')");
        }
        Instant at = parseAt(query.get("at"));
        // Unknown features and bad clauses throw from the shared
        // parser / library and land as a 400 naming the clause.
        List<CohortPredicate> predicates = CohortWhere.parse(where, store);
        CohortSearchResult result = query.get("limit") == null
                ? store.cohortSearch(predicates, at)
                : store.cohortSearch(
                        predicates, at, parseLimit(query.get("limit")));
        return new Response(200, CohortJson.render(result));
    }

    private String requiredName(Map<String, String> query, String param) {
        String raw = query.get(param);
        if (raw == null || raw.isBlank()) {
            throw new HttpError(400,
                    "query parameter '" + param + "' is required"
                            + " (one feature name)");
        }
        return raw.strip();
    }

    private void requireKnownFeature(String name) {
        if (store.definition(name).isEmpty()) {
            throw new HttpError(404, "unknown feature '" + name + "'");
        }
    }

    /**
     * The {@code view}/{@code version} scope of a report route:
     * {@code null} for the whole store, the pinned version when
     * {@code version} is given, else the latest — which the
     * response names, so an unpinned consumer can see what it got.
     */
    private FeatureView resolveView(Map<String, String> query) {
        String viewName = query.get("view");
        if (viewName == null || viewName.isBlank()) {
            if (query.containsKey("version")) {
                throw new HttpError(400, "'version' needs a 'view' to pin");
            }
            return null;
        }
        if (query.containsKey("version")) {
            int version = parseVersion(query.get("version"));
            return store.view(viewName, version).orElseThrow(() -> new HttpError(404,
                    "unknown view '" + viewName + "@v" + version
                            + "'; published versions are " + store.viewVersions(viewName)));
        }
        return store.view(viewName).orElseThrow(
                () -> new HttpError(404, "unknown view '" + viewName + "'"));
    }

    /** A required window bound: ISO-8601 instant or epoch seconds. */
    private Instant requiredInstant(Map<String, String> query, String param) {
        String raw = query.get(param);
        if (raw == null || raw.isBlank()) {
            throw new HttpError(400, "query parameter '" + param + "' is required"
                    + " (ISO-8601 instant or epoch seconds)");
        }
        try {
            return Instant.parse(raw.strip());
        } catch (DateTimeParseException notIso) {
            try {
                return Instant.ofEpochSecond(Long.parseLong(raw.strip()));
            } catch (NumberFormatException | java.time.DateTimeException e) {
                throw new HttpError(400, "'" + param
                        + "' must be an ISO-8601 instant or epoch seconds, got '"
                        + raw + "'");
            }
        }
    }

    private List<String> distributionFields(FeatureDistribution row) {
        List<String> fields = new ArrayList<>(List.of(
                Json.field("feature", Json.string(row.featureName())),
                Json.field("type", Json.string(row.type().name())),
                Json.field("derived", Json.value(row.derived())),
                Json.field("from", Json.string(row.from().toString())),
                Json.field("to", Json.string(row.to().toString())),
                Json.field("observations", Json.value(row.observations())),
                Json.field("entities", Json.value(row.entities())),
                Json.field("known_entities", Json.value(row.knownEntities())),
                Json.field("coverage", Json.value(row.coverage())),
                Json.field("unavailable", Json.value(row.unavailable()))));
        FeatureDistribution.NumericStats stats = row.numeric();
        fields.add(Json.field("numeric", stats == null ? "null" : Json.object(
                Json.field("min", Json.value(stats.min())),
                Json.field("max", Json.value(stats.max())),
                Json.field("mean", Json.value(stats.mean())),
                Json.field("std_dev", Json.value(stats.stdDev())),
                Json.field("median", Json.value(stats.median())),
                Json.field("p25", Json.value(stats.p25())),
                Json.field("p75", Json.value(stats.p75())),
                Json.field("p90", Json.value(stats.p90())))));
        List<String> categories = new ArrayList<>();
        row.categoryCounts().forEach((category, count) -> categories.add(Json.field(
                category, Json.object(
                        Json.field("count", Json.value(count)),
                        Json.field("share",
                                Json.value(row.categoryShares().get(category)))))));
        fields.add(Json.field("categories", Json.object(categories.toArray(new String[0]))));
        return fields;
    }

    private List<String> driftFields(FeatureDrift row) {
        return List.of(
                Json.field("feature", Json.string(row.featureName())),
                Json.field("type", Json.string(row.type().name())),
                Json.field("derived", Json.value(row.derived())),
                Json.field("status", Json.string(row.status().name())),
                Json.field("psi", Json.value(row.psi())),
                Json.field("ks_statistic", Json.value(row.ksStatistic())),
                Json.field("total_variation", Json.value(row.totalVariation())),
                Json.field("mean_shift", Json.value(row.meanShift())),
                Json.field("standardized_mean_shift",
                        Json.value(row.standardizedMeanShift())),
                Json.field("median_shift", Json.value(row.medianShift())),
                Json.field("new_categories", Json.stringArray(row.newCategories())),
                Json.field("disappeared_categories",
                        Json.stringArray(row.disappearedCategories())),
                Json.field("largest_share_shift_category",
                        Json.value(row.largestShareShiftCategory())),
                Json.field("largest_share_shift", Json.value(row.largestShareShift())),
                Json.field("baseline", Json.object(
                        distributionFields(row.baseline()).toArray(new String[0]))),
                Json.field("current", Json.object(
                        distributionFields(row.current()).toArray(new String[0]))));
    }

    // ------------------------------------------------------------ ingestion

    private Response ingest(List<String> path, Map<String, String> query, String body) {
        if (path.size() == 1) {
            if (body.isBlank()) {
                throw new HttpError(400, "request body must be one JSON row");
            }
            BatchIngestResult result = store.ingestJsonl(body.strip());
            if (result.totalRows() != 1) {
                throw new HttpError(400,
                        "POST /ingest takes exactly one row; use /ingest/batch for many");
            }
            if (!result.errors().isEmpty()) {
                throw new HttpError(400, result.errors().get(0).message());
            }
            return new Response(201,
                    Json.object(Json.field("ingested", Json.value(1))));
        }
        if (path.size() == 2 && path.get(1).equals("batch")) {
            String format = query.getOrDefault("format", "jsonl").strip().toLowerCase();
            BatchIngestResult result = switch (format) {
                case "jsonl" -> store.ingestJsonl(body);
                case "csv" -> store.ingestCsv(body);
                default -> throw new HttpError(400,
                        "unknown batch format '" + format + "' (expected jsonl or csv)");
            };
            List<String> errors = new ArrayList<>();
            for (BatchIngestResult.RowError error : result.errors()) {
                errors.add(Json.object(
                        Json.field("line", Json.value(error.line())),
                        Json.field("message", Json.string(error.message()))));
            }
            return new Response(200, Json.object(
                    Json.field("total", Json.value(result.totalRows())),
                    Json.field("ingested", Json.value(result.ingested())),
                    Json.field("rejected", Json.value(result.rejected())),
                    Json.field("errors", Json.array(errors))));
        }
        throw new HttpError(404, "no such route: POST /" + String.join("/", path));
    }

    private String readBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                throw new HttpError(413,
                        "request body exceeds " + MAX_BODY_BYTES + " bytes");
            }
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    // --------------------------------------------------------------- plumbing

    private void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** Splits the raw path and percent-decodes each segment ('+' stays '+'). */
    private List<String> pathSegments(String rawPath) {
        List<String> segments = new ArrayList<>();
        for (String part : rawPath.split("/", -1)) {
            if (!part.isEmpty()) {
                segments.add(percentDecode(part));
            }
        }
        return segments;
    }

    private Map<String, String> queryParams(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        for (String pair : rawQuery.split("&", -1)) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            // In a query string '+' means space (form encoding).
            params.put(percentDecode(name.replace('+', ' ')),
                    percentDecode(value.replace('+', ' ')));
        }
        return params;
    }

    private String percentDecode(String raw) {
        if (!raw.contains("%")) {
            return raw;
        }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%') {
                if (i + 2 >= raw.length()) {
                    throw new HttpError(400, "truncated percent-encoding in '" + raw + "'");
                }
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    throw new HttpError(400, "invalid percent-encoding in '" + raw + "'");
                }
                bytes.write(hi * 16 + lo);
                i += 2;
            } else {
                byte[] encoded = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                bytes.write(encoded, 0, encoded.length);
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    /** An error that maps straight onto an HTTP status code. */
    private static final class HttpError extends RuntimeException {
        private final int status;

        HttpError(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
