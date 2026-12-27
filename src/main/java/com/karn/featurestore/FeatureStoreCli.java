package com.karn.featurestore;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;

/**
 * Command-line front end over a snapshot file, so the store is usable
 * from the shell without writing Java. Every command names the store
 * explicitly ({@code --store <path>}); mutating commands load the
 * snapshot, apply the change through the same library calls an
 * embedding program would make, and save it back atomically — the CLI
 * adds no second semantics, exactly like the HTTP layer.
 *
 * <p>Output is one JSON object per command on stdout, so commands
 * compose with {@code jq} and cron. Errors go to stderr as
 * {@code error: ...}. Exit codes: {@code 0} success, {@code 1} an
 * operational signal a script should notice (batch rows rejected,
 * freshness below threshold), {@code 2} usage, domain or I/O errors.
 *
 * <p>A snapshot declaring derived features cannot be opened here:
 * transformations are code and do not serialize, so restoring one
 * needs them supplied by name from Java. The load error says so
 * instead of silently dropping the derived definitions.
 */
public final class FeatureStoreCli {

    private FeatureStoreCli() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** Runs one command; returns the process exit code. */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
                out.print(usage());
                return args.length == 0 ? 2 : 0;
            }
            String command = args[0];
            String[] rest = java.util.Arrays.copyOfRange(args, 1, args.length);
            return switch (command) {
                case "init" -> init(rest, out);
                case "register" -> register(rest, out);
                case "features" -> features(rest, out);
                case "view" -> view(rest, out);
                case "views" -> views(rest, out);
                case "ingest" -> ingest(rest, out);
                case "serve" -> serve(rest, out);
                case "explain" -> explain(rest, out);
                case "timeline" -> timeline(rest, out);
                case "diff" -> diff(rest, out);
                case "correlation" -> correlation(rest, out);
                case "cohort" -> cohort(rest, out);
                case "batch-score" -> batchScore(rest, out);
                case "ingest-batch" -> ingestBatch(rest, out);
                case "freshness" -> freshness(rest, out);
                case "expiry" -> expiry(rest, out);
                case "availability" -> availability(rest, out);
                case "training-set" -> trainingSet(rest, out);
                case "distribution" -> distribution(rest, out);
                case "drift" -> drift(rest, out);
                case "erase" -> erase(rest, out);
                case "compact" -> compact(rest, out);
                case "stats" -> stats(rest, out);
                case "lineage" -> lineage(rest, out);
                case "deprecate" -> deprecate(rest, out);
                case "reactivate" -> reactivate(rest, out);
                case "deprecated" -> deprecated(rest, out);
                case "audit" -> audit(rest, out);
                default -> throw new IllegalArgumentException(
                        "unknown command '" + command + "' (try: help)");
            };
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            err.println("error: " + e.getMessage());
            return 2;
        }
    }

    private static String usage() {
        return """
                feature-store — ML feature store over a snapshot file

                usage: feature-store <command> --store <path> [flags]

                commands:
                  init       create an empty store snapshot (--force overwrites)
                  register   register a feature: --name --type --default
                             [--ttl-days N | --ttl-hours N | --ttl-minutes N]
                             [--min N] [--max N]        numeric domain
                             [--allowed a,b,c]          categorical domain
                             values outside the declared domain are
                             rejected at ingest, never served
                  features   list registered features as JSON
                  view       publish a view version: --name --version
                             --features a,b,c [--description text]
                  views      list published view versions as JSON
                  ingest     record one value: --entity --feature --value --at
                             (--at is an ISO-8601 instant or epoch seconds;
                             it is required, never silently "now")
                  serve      serve a vector: --entity
                             (--features a,b,c | --view churn@v1) [--at instant]
                             defaulted entries are named, never hidden
                  explain    why a vector holds what it holds: --entity
                             (--features a,b,c | --view churn@v1) [--at instant]
                             [--require-fully-observed]
                             every entry's status (fresh / stale /
                             missing), the event, age and TTL behind
                             it, and the detail sentence; exit 1 with
                             --require-fully-observed when any entry
                             is a substitute — the explanation still
                             prints, so the job can see which entries
                             defaulted and why (a snapshot holds no
                             derived features, so entries here are raw;
                             the library/HTTP explanation nests the
                             derived input chain)
                  timeline   one entity's observed history for one
                             feature, oldest first: --entity id
                             --feature name [--from instant]
                             [--to instant] [--limit N]
                             window is [from, to) on event time;
                             --limit keeps the newest N and the
                             output states the truncation; stale
                             gaps between ageing out and the next
                             value are named, defaults never appear
                             as entries (a snapshot holds no derived
                             features, so entries here are raw; the
                             library/HTTP timeline reconstructs a
                             derived feature from its inputs)
                  diff       what changed in one entity's vector
                             between two instants: --entity
                             (--features a,b,c | --view churn@v1)
                             --from instant --to instant
                             (both required, never silently "now";
                             from after to is refused, not swapped)
                             [--fail-on-change]
                             each entry's served value and status
                             then and now, classified (unchanged /
                             value_changed / became_observed /
                             became_defaulted / still_defaulted);
                             exit 1 with --fail-on-change when any
                             entry changed — the diff still prints,
                             so the job sees what moved (a snapshot
                             holds no derived features, so entries
                             here are raw; the library/HTTP diff
                             inherits a derived entry's inputs)
                  correlation  how numeric features move together
                             across entities at one instant:
                             [--at instant]
                             [--pair a,b | --view churn@v1 |
                              --features a,b,c]
                             (no scope = every registered feature;
                             non-numeric features are named as
                             skipped, never silently dropped)
                             [--max-abs-pearson 0.9]
                             Pearson + Spearman over entities fresh
                             on both features — defaults never enter
                             the coefficient; fewer than 3 paired
                             entities or a constant series is
                             undefined with the reason named, never
                             0; exit 1 when any pair reaches
                             --max-abs-pearson (a redundancy
                             candidate) — the report still prints
                  cohort       which entities' fresh observed values
                             satisfy every condition at one instant:
                             --where 'spend_7d:gte:30;plan:eq:pro'
                             (clauses separated by ';', each
                             feature:operator:value; operators
                             eq/ne/lt/lte/gt/gte, ordering is
                             numeric-only; one feature twice
                             bounds a range)
                             [--at instant] [--limit N]
                             [--fail-if-empty]
                             an entity defaulted on any condition
                             feature is excluded and counted, never
                             matched on its default; --limit caps
                             the listed matches while total_matches
                             still counts everyone and truncated
                             says so; exit 1 with --fail-if-empty
                             when nobody matches — the result still
                             prints (a snapshot holds no derived
                             features, so conditions here are raw;
                             the library/HTTP search judges derived
                             features through their inputs)
                  batch-score  score many entities at one instant:
                             (--entities a,b,c | --entities-file path)
                             (--features a,b,c | --view churn@v1)
                             [--at instant]
                             [--min-fully-observed-rate 0.9]
                             entities-file is one id per line ('#'
                             comments ignored); exit 1 when the fully
                             observed rate is below the threshold —
                             the rows still print, so the job can
                             see exactly which entries defaulted
                  ingest-batch  ingest a CSV/JSONL file: --file path
                             [--format csv|jsonl] (default: from extension)
                             good rows land, rejected rows are reported
                             with line numbers; exit 1 if any row rejected
                  freshness  per-feature fresh/stale/missing report as JSON
                             [--at instant] [--view churn@v1 | --features a,b]
                             [--min-fresh-rate 0.9]  exit 1 when any feature
                             is below the threshold (cron-friendly alert)
                  expiry     which fresh values stop being fresh soon,
                             if nothing new is ingested:
                             (--within-days N | --within-hours N |
                              --within-minutes N)  required, never a
                             default horizon nobody chose
                             [--at instant] [--view churn@v1 | --features a,b]
                             [--min-projected-fresh-rate 0.9]
                             exit 1 when any feature's projected fresh
                             rate at the horizon end is below the
                             threshold — the forecast still prints, so
                             the job sees who expires and when; a
                             snapshot holds no derived features, so
                             entries here are raw (the library/HTTP
                             forecast names the limiting input)
                  availability  how available each feature was over a
                             window: --from instant --to instant
                             (both required, window is [from, to))
                             [--view churn@v1 | --features a,b]
                             [--min-availability-rate 0.9]
                             exit 1 when any feature's availability
                             over the window is below the threshold —
                             the report still prints, so the job sees
                             the gaps; freshness samples one instant,
                             this integrates the whole window, so an
                             outage that recovered still counts
                  training-set  export a point-in-time training set:
                             --labels file (--view churn@v1 | --features a,b)
                             --out file [--format csv|jsonl]
                             [--labels-format csv|jsonl]
                             [--label-type auto|numeric|boolean|string]
                             [--force]  labels are entity_id,event_time,label;
                             a bad label row refuses the whole export
                             (dropping it would change the label
                             distribution); refuses to overwrite --out
                             without --force; prints a JSON summary
                             (rows, fully observed, defaulted counts)
                  distribution  per-feature distribution over a window:
                             --from instant --to instant
                             [--view churn@v1 | --features a,b]
                             window is [from, to); both bounds required,
                             never defaulted to a window nobody chose
                  drift      drift between two windows:
                             --baseline-from --baseline-to
                             --current-from --current-to (all required)
                             [--view churn@v1 | --features a,b]
                             [--min-psi 0.25]  exit 1 when any feature
                             alerts at the threshold — insufficient
                             data always alerts, never reads stable
                  erase      erase an entity's values (right to be forgotten):
                             --entity id [--feature name]
                             idempotent — an unknown entity reports
                             existed=false and still exits 0
                  compact    retention compaction: --before instant
                             [--feature name]
                             drops history older than the cutoff, keeping
                             the value held at the cutoff; --before is
                             required, never silently "now"
                  stats      snapshot counts as JSON
                  deprecate  retire a feature: --feature name
                             --reason text [--replacement name]
                             --at instant (required, never "now")
                             history and pinned views keep serving;
                             ingestion and new views are refused
                  reactivate undo a deprecation: --feature name
                  deprecated retirement checklist: every deprecated
                             feature with the published view versions
                             still depending on it (a snapshot holds
                             no derived features, so dependence here
                             is direct naming only)
                  audit      the audit log: every successful mutation,
                             oldest first, sequences gapless from 1
                             [--action feature-registered]
                             [--subject plan | churn@v1]
                             [--since sequence] [--limit N]
                             filters combine; no event ever carries
                             an entity id or an ingested value
                  lineage    what a feature reads, what reads it, and
                             which view versions a change affects:
                             --feature name (a snapshot holds no
                             derived features — transformations are
                             code — so dependents are empty here;
                             the library/HTTP lineage shows the
                             full derived graph)
                  help       this text

                types: numeric | categorical | boolean
                exit codes: 0 ok, 1 operational signal, 2 usage/domain/IO error
                """;
    }

    // ------------------------------------------------------------- commands

    private static int init(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store"), Set.of("force"));
        Path path = Path.of(cli.require("store"));
        if (Files.exists(path) && !cli.has("force")) {
            throw new IllegalArgumentException(
                    "store file " + path + " already exists (use --force to overwrite it)");
        }
        SnapshotStats stats = StoreSnapshot.save(new FeatureStore(), path);
        out.println(Json.object(
                Json.field("store", Json.string(path.toString())),
                Json.field("created", "true"),
                Json.field("stats", statsJson(stats))));
        return 0;
    }

    private static int register(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args,
                Set.of("store", "name", "type", "default",
                        "ttl-days", "ttl-hours", "ttl-minutes",
                        "min", "max", "allowed"),
                Set.of());
        Path path = Path.of(cli.require("store"));
        String name = cli.require("name");
        FeatureType type = parseType(cli.require("type"));
        Object defaultValue = parseValue(type, cli.require("default"), name);
        Duration ttl = parseTtl(cli);
        ValueConstraints constraints = parseConstraints(cli, name);
        FeatureStore store = load(path);
        store.register(new FeatureDef(name, type, defaultValue, ttl, constraints));
        StoreSnapshot.save(store, path);
        out.println(Json.object(
                Json.field("registered", Json.string(name)),
                Json.field("type", Json.string(type.name().toLowerCase(java.util.Locale.ROOT))),
                Json.field("default", Json.value(defaultValue)),
                Json.field("ttl", ttl == null ? "null" : Json.string(ttl.toString())),
                Json.field("constraints", constraintsJson(constraints))));
        return 0;
    }

    private static int features(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store"), Set.of());
        FeatureStore store = load(Path.of(cli.require("store")));
        List<String> rendered = store.featureNames().stream()
                .map(name -> featureJson(store, name))
                .toList();
        out.println(Json.object(Json.field("features", Json.array(rendered))));
        return 0;
    }

    private static int view(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args, Set.of("store", "name", "version", "features", "description"), Set.of());
        Path path = Path.of(cli.require("store"));
        FeatureView view = new FeatureView(
                cli.require("name"),
                positiveInt(cli.require("version"), "version"),
                parseNameList(cli.require("features"), "features"),
                cli.getOrDefault("description", ""));
        FeatureStore store = load(path);
        store.registerView(view);
        StoreSnapshot.save(store, path);
        out.println(Json.object(Json.field("published", viewJson(view))));
        return 0;
    }

    private static int views(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store", "name"), Set.of());
        FeatureStore store = load(Path.of(cli.require("store")));
        String only = cli.get("name");
        List<String> rendered = new java.util.ArrayList<>();
        for (String name : store.viewNames()) {
            if (only != null && !only.equals(name)) {
                continue;
            }
            for (FeatureView view : store.views(name)) {
                rendered.add(viewJson(view));
            }
        }
        if (only != null && rendered.isEmpty()) {
            throw new IllegalArgumentException("no view named '" + only + "' is published");
        }
        out.println(Json.object(Json.field("views", Json.array(rendered))));
        return 0;
    }

    private static int ingest(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args, Set.of("store", "entity", "feature", "value", "at"), Set.of());
        Path path = Path.of(cli.require("store"));
        String entity = cli.require("entity");
        String feature = cli.require("feature");
        Instant at = parseInstant(cli.require("at"), "at");
        FeatureStore store = load(path);
        FeatureDef def = store.definition(feature).orElseThrow(() ->
                new IllegalArgumentException("unknown feature '" + feature
                        + "' (registered: " + store.featureNames() + ")"));
        Object value = parseValue(def.type(), cli.require("value"), feature);
        store.ingest(entity, feature, value, at);
        SnapshotStats stats = StoreSnapshot.save(store, path);
        out.println(Json.object(
                Json.field("ingested", Json.object(
                        Json.field("entity_id", Json.string(entity)),
                        Json.field("feature", Json.string(feature)),
                        Json.field("value", Json.value(def.type().normalize(feature, value))),
                        Json.field("event_time", Json.string(at.toString())))),
                Json.field("stats", statsJson(stats))));
        return 0;
    }

    private static int serve(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args, Set.of("store", "entity", "features", "view", "at"), Set.of());
        Path path = Path.of(cli.require("store"));
        String entity = cli.require("entity");
        String featuresFlag = cli.get("features");
        String viewFlag = cli.get("view");
        if ((featuresFlag == null) == (viewFlag == null)) {
            throw new IllegalArgumentException(
                    "give exactly one of --features a,b,c or --view name@vN");
        }
        Instant at = cli.get("at") == null ? Instant.now() : parseInstant(cli.get("at"), "at");
        FeatureStore store = load(path);
        FeatureVector vector;
        String viewId = null;
        if (viewFlag != null) {
            String[] pin = parsePin(viewFlag);
            vector = store.vector(entity, pin[0], Integer.parseInt(pin[1]), at);
            viewId = pin[0] + "@v" + pin[1];
        } else {
            vector = store.vector(entity, parseNameList(featuresFlag, "features"), at);
        }
        List<String> values = vector.names().stream()
                .map(name -> Json.field(name, Json.value(vector.get(name))))
                .toList();
        List<String> defaulted = vector.names().stream()
                .filter(vector::wasDefaulted)
                .map(Json::string)
                .toList();
        out.println(Json.object(
                Json.field("entity_id", Json.string(entity)),
                Json.field("at", Json.string(at.toString())),
                Json.field("view", viewId == null ? "null" : Json.string(viewId)),
                Json.field("values", Json.object(values.toArray(String[]::new))),
                Json.field("defaulted", Json.array(defaulted))));
        return 0;
    }

    private static int explain(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "entity", "features", "view", "at"),
                Set.of("require-fully-observed"));
        Path path = Path.of(cli.require("store"));
        String entity = cli.require("entity");
        String featuresFlag = cli.get("features");
        String viewFlag = cli.get("view");
        if ((featuresFlag == null) == (viewFlag == null)) {
            throw new IllegalArgumentException(
                    "give exactly one of --features a,b,c or --view name@vN");
        }
        Instant at = cli.get("at") == null
                ? Instant.now() : parseInstant(cli.get("at"), "at");
        FeatureStore store = load(path);
        VectorExplanation explanation;
        if (viewFlag != null) {
            String[] pin = parsePin(viewFlag);
            explanation = store.explain(
                    entity, pin[0], Integer.parseInt(pin[1]), at);
        } else {
            explanation = store.explain(entity,
                    parseNameList(featuresFlag, "features"), at);
        }
        out.println(ExplanationJson.render(explanation));
        // Operational signal, cron-friendly like batch-score's
        // coverage gate: the explanation printed either way, exit 1
        // says "this vector contains substitutes — do not predict on
        // it", and the entries say which ones and why.
        return cli.has("require-fully-observed")
                && !explanation.fullyObserved() ? 1 : 0;
    }

    private static int timeline(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "entity", "feature", "from", "to", "limit"),
                Set.of());
        Path path = Path.of(cli.require("store"));
        String entity = cli.require("entity");
        String feature = cli.require("feature");
        // Either bound may be omitted (unbounded); a given bound is
        // never silently replaced with "now" or a default window.
        Instant from = cli.get("from") == null
                ? null : parseInstant(cli.get("from"), "from");
        Instant to = cli.get("to") == null
                ? null : parseInstant(cli.get("to"), "to");
        int limit = cli.get("limit") == null
                ? 0 : positiveInt(cli.get("limit"), "limit");
        FeatureStore store = load(path);
        out.println(TimelineJson.render(
                store.timeline(entity, feature, from, to, limit)));
        return 0;
    }

    private static int diff(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "entity", "features", "view", "from", "to"),
                Set.of("fail-on-change"));
        Path path = Path.of(cli.require("store"));
        String entity = cli.require("entity");
        String featuresFlag = cli.get("features");
        String viewFlag = cli.get("view");
        if ((featuresFlag == null) == (viewFlag == null)) {
            throw new IllegalArgumentException(
                    "give exactly one of --features a,b,c or --view name@vN");
        }
        // Both instants are required: a comparison against a
        // silently-defaulted "now" would move every time it ran,
        // and the report would not say which now it meant.
        Instant from = parseInstant(cli.require("from"), "from");
        Instant to = parseInstant(cli.require("to"), "to");
        FeatureStore store = load(path);
        VectorDiff diff;
        if (viewFlag != null) {
            String[] pin = parsePin(viewFlag);
            diff = store.diff(entity, pin[0], Integer.parseInt(pin[1]), from, to);
        } else {
            diff = store.diff(entity,
                    parseNameList(featuresFlag, "features"), from, to);
        }
        out.println(DiffJson.render(diff));
        // Operational signal, cron-friendly like explain's gate:
        // the diff printed either way, exit 1 says "this entity's
        // inputs are not what they were at --from".
        return cli.has("fail-on-change") && !diff.unchanged() ? 1 : 0;
    }

private static int correlation(String[] args, PrintStream out)
            throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "at", "pair", "view", "features",
                        "max-abs-pearson"),
                Set.of());
        Path path = Path.of(cli.require("store"));
        int scopes = (cli.get("pair") != null ? 1 : 0)
                + (cli.get("view") != null ? 1 : 0)
                + (cli.get("features") != null ? 1 : 0);
        if (scopes > 1) {
            throw new IllegalArgumentException(
                    "give only one of --pair a,b, --view churn@v1 or"
                            + " --features a,b,c");
        }
        Instant at = cli.get("at") == null
                ? Instant.now() : parseInstant(cli.get("at"), "at");
        Double maxAbsPearson = null;
        if (cli.get("max-abs-pearson") != null) {
            try {
                maxAbsPearson = Double.parseDouble(cli.get("max-abs-pearson"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "--max-abs-pearson must be a number in (0, 1], got '"
                                + cli.get("max-abs-pearson") + "'");
            }
            // Same (0, 1] rule the library gate enforces; checked
            // here so a bad threshold fails before the store loads.
            FeatureCorrelation.requireThreshold(maxAbsPearson);
        }
        FeatureStore store = load(path);
        if (cli.get("pair") != null) {
            List<String> pair = parseNameList(cli.get("pair"), "pair");
            if (pair.size() != 2) {
                throw new IllegalArgumentException(
                        "--pair needs exactly two feature names, got "
                                + pair.size());
            }
            FeatureCorrelation result =
                    store.correlation(pair.get(0), pair.get(1), at);
            out.println(CorrelationJson.renderPairStandalone(result));
            return maxAbsPearson != null && result.redundant(maxAbsPearson)
                    ? 1 : 0;
        }
        CorrelationReport report;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            report = store.correlations(
                    pin[0], Integer.parseInt(pin[1]), at);
        } else if (cli.get("features") != null) {
            report = store.correlations(
                    parseNameList(cli.get("features"), "features"), at);
        } else {
            report = store.correlations(at);
        }
        out.println(CorrelationJson.render(report));
        // Operational signal, cron-friendly like drift's PSI gate:
        // the report printed either way, exit 1 says "a pair in
        // this scope is carrying duplicated signal".
        return maxAbsPearson != null
                && !report.redundantPairs(maxAbsPearson).isEmpty() ? 1 : 0;
    }

    private static int cohort(String[] args, PrintStream out)
            throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "where", "at", "limit"),
                Set.of("fail-if-empty"));
        Path path = Path.of(cli.require("store"));
        String where = cli.require("where");
        Instant at = cli.get("at") == null
                ? Instant.now() : parseInstant(cli.get("at"), "at");
        Integer limit = null;
        if (cli.get("limit") != null) {
            try {
                limit = Integer.parseInt(cli.get("limit"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "--limit must be a positive integer, got '"
                                + cli.get("limit") + "'");
            }
            if (limit < 1) {
                throw new IllegalArgumentException(
                        "--limit must be positive, got " + limit);
            }
        }
        FeatureStore store = load(path);
        List<CohortPredicate> predicates = CohortWhere.parse(where, store);
        CohortSearchResult result = limit == null
                ? store.cohortSearch(predicates, at)
                : store.cohortSearch(predicates, at, limit);
        out.println(CohortJson.render(result));
        // Operational signal, cron-friendly like the other gates:
        // the result printed either way, exit 1 says "the cohort
        // this job expected to act on is empty".
        return cli.has("fail-if-empty") && result.totalMatches() == 0 ? 1 : 0;
    }

    private static int batchScore(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "entities", "entities-file", "features",
                        "view", "at", "min-fully-observed-rate"),
                Set.of());
        Path path = Path.of(cli.require("store"));
        if ((cli.get("entities") == null) == (cli.get("entities-file") == null)) {
            throw new IllegalArgumentException(
                    "give exactly one of --entities a,b,c or --entities-file path");
        }
        if ((cli.get("features") == null) == (cli.get("view") == null)) {
            throw new IllegalArgumentException(
                    "give exactly one of --features a,b,c or --view name@vN");
        }
        List<String> entities;
        if (cli.get("entities") != null) {
            entities = parseNameList(cli.get("entities"), "entities");
        } else {
            Path file = Path.of(cli.get("entities-file"));
            if (!Files.exists(file)) {
                throw new IllegalArgumentException(
                        "entities file " + file + " does not exist");
            }
            entities = EntityList.parse(
                    Files.readString(file, java.nio.charset.StandardCharsets.UTF_8));
        }
        Instant at = cli.get("at") == null
                ? Instant.now() : parseInstant(cli.get("at"), "at");
        Double minRate = null;
        if (cli.get("min-fully-observed-rate") != null) {
            try {
                minRate = Double.parseDouble(cli.get("min-fully-observed-rate"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "--min-fully-observed-rate must be a number in [0, 1], got '"
                                + cli.get("min-fully-observed-rate") + "'");
            }
            if (!(minRate >= 0.0 && minRate <= 1.0)) {
                throw new IllegalArgumentException(
                        "--min-fully-observed-rate must be in [0, 1], got " + minRate);
            }
        }
        FeatureStore store = load(path);
        BatchScoreResult result;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            result = store.batchScore(
                    entities, pin[0], Integer.parseInt(pin[1]), at);
        } else {
            result = store.batchScore(entities,
                    parseNameList(cli.get("features"), "features"), at);
        }
        out.println(BatchScoreJson.render(result));
        // Operational signal, cron-friendly like freshness/drift: the
        // rows printed either way, exit 1 says "too much of this
        // batch is substitutes to score on".
        return minRate != null && result.fullyObservedRate() < minRate ? 1 : 0;
    }

    private static int ingestBatch(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store", "file", "format"), Set.of());
        Path path = Path.of(cli.require("store"));
        Path file = Path.of(cli.require("file"));
        String format = cli.get("format");
        if (format == null) {
            String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
            if (name.endsWith(".csv")) {
                format = "csv";
            } else if (name.endsWith(".jsonl") || name.endsWith(".ndjson")) {
                format = "jsonl";
            } else {
                throw new IllegalArgumentException(
                        "cannot tell the format of " + file
                                + " from its name; pass --format csv or --format jsonl");
            }
        }
        if (!format.equals("csv") && !format.equals("jsonl")) {
            throw new IllegalArgumentException(
                    "unknown format '" + format + "' (expected csv or jsonl)");
        }
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("batch file " + file + " does not exist");
        }
        String text = Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
        FeatureStore store = load(path);
        BatchIngestResult result = format.equals("csv")
                ? store.ingestCsv(text)
                : store.ingestJsonl(text);
        // Good rows land even when neighbours are bad — save before
        // reporting, so a rejected row never loses the accepted ones.
        SnapshotStats stats = StoreSnapshot.save(store, path);
        List<String> errors = result.errors().stream()
                .map(error -> Json.object(
                        Json.field("line", Integer.toString(error.line())),
                        Json.field("raw", Json.string(error.raw())),
                        Json.field("message", Json.string(error.message()))))
                .toList();
        out.println(Json.object(
                Json.field("format", Json.string(format)),
                Json.field("total_rows", Integer.toString(result.totalRows())),
                Json.field("ingested", Integer.toString(result.ingested())),
                Json.field("rejected", Integer.toString(result.rejected())),
                Json.field("errors", Json.array(errors)),
                Json.field("stats", statsJson(stats))));
        return result.allIngested() ? 0 : 1;
    }

    private static int freshness(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args, Set.of("store", "at", "view", "features", "min-fresh-rate"), Set.of());
        Path path = Path.of(cli.require("store"));
        if (cli.get("view") != null && cli.get("features") != null) {
            throw new IllegalArgumentException("give only one of --view or --features");
        }
        Instant at = cli.get("at") == null ? Instant.now() : parseInstant(cli.get("at"), "at");
        Double minFreshRate = null;
        if (cli.get("min-fresh-rate") != null) {
            try {
                minFreshRate = Double.parseDouble(cli.get("min-fresh-rate"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "--min-fresh-rate needs a number between 0 and 1, got '"
                                + cli.get("min-fresh-rate") + "'");
            }
            if (!(minFreshRate >= 0 && minFreshRate <= 1)) {
                throw new IllegalArgumentException(
                        "--min-fresh-rate must be between 0 and 1, got " + minFreshRate);
            }
        }
        FeatureStore store = load(path);
        FreshnessReport report;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            report = store.freshness(pin[0], Integer.parseInt(pin[1]), at);
        } else if (cli.get("features") != null) {
            report = store.freshness(parseNameList(cli.get("features"), "features"), at);
        } else {
            report = store.freshness(at);
        }
        List<String> rendered = report.features().stream()
                .map(FeatureStoreCli::freshnessJson)
                .toList();
        List<String> alerts = minFreshRate == null
                ? List.of()
                : report.alerts(minFreshRate).stream()
                        .map(f -> Json.string(f.featureName()))
                        .toList();
        out.println(Json.object(
                Json.field("at", Json.string(at.toString())),
                Json.field("min_fresh_rate",
                        minFreshRate == null ? "null" : Json.value(minFreshRate)),
                Json.field("healthy",
                        minFreshRate == null ? "null" : Boolean.toString(alerts.isEmpty())),
                Json.field("alerts", Json.array(alerts)),
                Json.field("features", Json.array(rendered))));
        return alerts.isEmpty() ? 0 : 1;
    }

    private static String freshnessJson(FeatureFreshness freshness) {
        return Json.object(
                Json.field("name", Json.string(freshness.featureName())),
                Json.field("status", Json.string(
                        freshness.status().name().toLowerCase(java.util.Locale.ROOT))),
                Json.field("entities", Integer.toString(freshness.entities())),
                Json.field("fresh", Integer.toString(freshness.fresh())),
                Json.field("stale", Integer.toString(freshness.stale())),
                Json.field("missing", Integer.toString(freshness.missing())),
                Json.field("unavailable", Integer.toString(freshness.unavailable())),
                Json.field("fresh_rate", Json.value(freshness.freshRate())),
                Json.field("newest_event_time", freshness.newestEventTime() == null
                        ? "null" : Json.string(freshness.newestEventTime().toString())));
    }


    private static int expiry(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "at", "view", "features",
                        "within-days", "within-hours", "within-minutes",
                        "min-projected-fresh-rate"),
                Set.of());
        Path path = Path.of(cli.require("store"));
        if (cli.get("view") != null && cli.get("features") != null) {
            throw new IllegalArgumentException("give only one of --view or --features");
        }
        Duration horizon = horizon(cli);
        Instant at = cli.get("at") == null
                ? Instant.now() : parseInstant(cli.get("at"), "at");
        Double minProjectedRate = null;
        if (cli.get("min-projected-fresh-rate") != null) {
            try {
                minProjectedRate =
                        Double.parseDouble(cli.get("min-projected-fresh-rate"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "--min-projected-fresh-rate needs a number between 0 and 1, got '"
                                + cli.get("min-projected-fresh-rate") + "'");
            }
            if (!(minProjectedRate >= 0 && minProjectedRate <= 1)) {
                throw new IllegalArgumentException(
                        "--min-projected-fresh-rate must be between 0 and 1, got "
                                + minProjectedRate);
            }
        }
        FeatureStore store = load(path);
        ExpiryForecast forecast;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            forecast = store.expiryForecast(
                    pin[0], Integer.parseInt(pin[1]), at, horizon);
        } else if (cli.get("features") != null) {
            forecast = store.expiryForecast(
                    parseNameList(cli.get("features"), "features"), at, horizon);
        } else {
            forecast = store.expiryForecast(at, horizon);
        }
        out.println(ExpiryJson.render(forecast));
        // Operational signal, cron-friendly like freshness: the
        // forecast printed either way, exit 1 says "coverage decays
        // below the floor inside this horizon — refresh the pipeline
        // before the defaults start", and the entries name who.
        return minProjectedRate != null
                && !forecast.alerts(minProjectedRate).isEmpty() ? 1 : 0;
    }

    private static int availability(String[] args, PrintStream out)
            throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "from", "to", "view", "features",
                        "min-availability-rate"),
                Set.of());
        Path path = Path.of(cli.require("store"));
        if (cli.get("view") != null && cli.get("features") != null) {
            throw new IllegalArgumentException("give only one of --view or --features");
        }
        // Both bounds required, never defaulted to a window nobody
        // chose — an availability number without its window is a
        // rumour.
        Instant from = parseInstant(cli.require("from"), "from");
        Instant to = parseInstant(cli.require("to"), "to");
        Double minRate = null;
        if (cli.get("min-availability-rate") != null) {
            try {
                minRate = Double.parseDouble(cli.get("min-availability-rate"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "--min-availability-rate needs a number between 0 and 1, got '"
                                + cli.get("min-availability-rate") + "'");
            }
            if (!(minRate >= 0 && minRate <= 1)) {
                throw new IllegalArgumentException(
                        "--min-availability-rate must be between 0 and 1, got "
                                + minRate);
            }
        }
        FeatureStore store = load(path);
        AvailabilityReport report;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            report = store.availability(
                    pin[0], Integer.parseInt(pin[1]), from, to);
        } else if (cli.get("features") != null) {
            report = store.availability(
                    parseNameList(cli.get("features"), "features"), from, to);
        } else {
            report = store.availability(from, to);
        }
        out.println(AvailabilityJson.render(report));
        // Operational signal, cron-friendly like freshness: the
        // report printed either way, exit 1 says "coverage over
        // this window fell below the floor" — and the gaps in the
        // report say where.
        return minRate != null && !report.alerts(minRate).isEmpty() ? 1 : 0;
    }

    /** Exactly one --within-* flag; the horizon is never defaulted. */
    private static Duration horizon(CliArgs cli) {
        String days = cli.get("within-days");
        String hours = cli.get("within-hours");
        String minutes = cli.get("within-minutes");
        int given = (days == null ? 0 : 1) + (hours == null ? 0 : 1)
                + (minutes == null ? 0 : 1);
        if (given != 1) {
            throw new IllegalArgumentException(
                    "give exactly one of --within-days, --within-hours, "
                            + "--within-minutes (the horizon is never defaulted)");
        }
        if (days != null) {
            return Duration.ofDays(positiveLong(days, "within-days"));
        }
        if (hours != null) {
            return Duration.ofHours(positiveLong(hours, "within-hours"));
        }
        return Duration.ofMinutes(positiveLong(minutes, "within-minutes"));
    }

    /** Parses a view pin like {@code churn@v1} into {name, version}. */
    static String[] parsePin(String raw) {
        java.util.regex.Matcher pin = java.util.regex.Pattern
                .compile("([a-z][a-z0-9_]*)@v([0-9]+)").matcher(raw.strip());
        if (!pin.matches()) {
            throw new IllegalArgumentException(
                    "--view must be a pin like churn@v1, got '" + raw + "'");
        }
        return new String[] {pin.group(1), Integer.toString(positiveInt(pin.group(2), "view"))};
    }

    /**
     * An ISO-8601 instant or epoch seconds — the same two spellings
     * batch ingestion accepts for {@code event_time}.
     */
    static Instant parseInstant(String raw, String flag) {
        String text = raw.strip();
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException notIso) {
            try {
                return Instant.ofEpochSecond(Long.parseLong(text));
            } catch (NumberFormatException notEpoch) {
                throw new IllegalArgumentException(
                        "--" + flag + " must be an ISO-8601 instant or epoch seconds, got '"
                                + raw + "'");
            }
        }
    }

    private static String viewJson(FeatureView view) {
        return Json.object(
                Json.field("id", Json.string(view.id())),
                Json.field("name", Json.string(view.name())),
                Json.field("version", Integer.toString(view.version())),
                Json.field("features",
                        Json.array(view.features().stream().map(Json::string).toList())),
                Json.field("description", Json.string(view.description())));
    }

    /** Splits a comma-separated name list; empty entries are an error, not skipped. */
    static List<String> parseNameList(String raw, String flag) {
        List<String> names = new java.util.ArrayList<>();
        for (String part : raw.split(",", -1)) {
            String name = part.strip();
            if (name.isEmpty()) {
                throw new IllegalArgumentException(
                        "--" + flag + " has an empty entry in '" + raw + "'");
            }
            names.add(name);
        }
        return names;
    }

    private static int positiveInt(String raw, String flag) {
        long value = positiveLong(raw, flag);
        if (value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("--" + flag + " is too large: " + raw);
        }
        return (int) value;
    }


    private static int trainingSet(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "labels", "labels-format", "label-type",
                        "view", "features", "out", "format"),
                Set.of("force"));
        Path path = Path.of(cli.require("store"));
        Path labels = Path.of(cli.require("labels"));
        Path output = Path.of(cli.require("out"));
        if ((cli.get("view") == null) == (cli.get("features") == null)) {
            throw new IllegalArgumentException(
                    "give exactly one of --view name@vN or --features a,b,c");
        }
        if (!Files.exists(labels)) {
            throw new IllegalArgumentException("labels file " + labels + " does not exist");
        }
        if (Files.exists(output) && !cli.has("force")) {
            throw new IllegalArgumentException(
                    "output file " + output + " already exists (use --force to overwrite it)");
        }
        String labelsFormat = format(cli.get("labels-format"), labels, "labels-format");
        String format = format(cli.get("format"), output, "format");
        LabelFile.LabelType labelType = LabelFile.LabelType.parse(
                cli.getOrDefault("label-type", "auto"));
        String text = Files.readString(labels, java.nio.charset.StandardCharsets.UTF_8);
        List<LabelledExample> examples = labelsFormat.equals("csv")
                ? LabelFile.parseCsv(text, labelType)
                : LabelFile.parseJsonl(text, labelType);
        FeatureStore store = load(path);
        TrainingSet set;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            set = store.trainingSet(pin[0], Integer.parseInt(pin[1]), examples);
        } else {
            set = store.trainingSet(parseNameList(cli.get("features"), "features"), examples);
        }
        String rendered = format.equals("csv")
                ? TrainingSetExport.toCsv(set)
                : TrainingSetExport.toJsonl(set);
        writeAtomically(output, rendered);
        List<String> defaultedCounts = set.featureNames().stream()
                .map(name -> Json.field(name,
                        Integer.toString(set.defaultedCounts().get(name))))
                .toList();
        List<String> defaultRates = set.featureNames().stream()
                .map(name -> Json.field(name, Json.value(set.defaultRate(name))))
                .toList();
        out.println(Json.object(
                Json.field("out", Json.string(output.toString())),
                Json.field("format", Json.string(format)),
                Json.field("view", set.viewId().isEmpty()
                        ? "null" : Json.string(set.viewId())),
                Json.field("features", Json.stringArray(set.featureNames())),
                Json.field("rows", Integer.toString(set.size())),
                Json.field("fully_observed_rows",
                        Integer.toString(set.fullyObservedRows())),
                Json.field("defaulted_counts",
                        Json.object(defaultedCounts.toArray(String[]::new))),
                Json.field("default_rates",
                        Json.object(defaultRates.toArray(String[]::new)))));
        return 0;
    }

    /** csv|jsonl, from the flag or the file extension; never guessed further. */
    private static String format(String flag, Path file, String flagName) {
        String format = flag;
        if (format == null) {
            String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
            if (name.endsWith(".csv")) {
                format = "csv";
            } else if (name.endsWith(".jsonl") || name.endsWith(".ndjson")) {
                format = "jsonl";
            } else {
                throw new IllegalArgumentException(
                        "cannot tell the format of " + file
                                + " from its name; pass --" + flagName + " csv or --"
                                + flagName + " jsonl");
            }
        }
        if (!format.equals("csv") && !format.equals("jsonl")) {
            throw new IllegalArgumentException(
                    "unknown format '" + format + "' (expected csv or jsonl)");
        }
        return format;
    }

    /**
     * Writes via a sibling temp file and an atomic move, so a crash
     * mid-export never leaves a truncated training set that a job
     * would happily train on.
     */
    private static void writeAtomically(Path output, String content) throws IOException {
        Path parent = output.toAbsolutePath().getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new IllegalArgumentException(
                    "output directory " + parent + " does not exist");
        }
        Path temp = Files.createTempFile(parent, ".training-set-", ".tmp");
        try {
            Files.writeString(temp, content, java.nio.charset.StandardCharsets.UTF_8);
            try {
                Files.move(temp, output,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, output,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }


    private static int distribution(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args, Set.of("store", "from", "to", "view", "features"), Set.of());
        Path path = Path.of(cli.require("store"));
        if (cli.get("view") != null && cli.get("features") != null) {
            throw new IllegalArgumentException("give only one of --view or --features");
        }
        Instant from = parseInstant(cli.require("from"), "from");
        Instant to = parseInstant(cli.require("to"), "to");
        FeatureStore store = load(path);
        DistributionReport report;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            report = store.distribution(pin[0], Integer.parseInt(pin[1]), from, to);
        } else if (cli.get("features") != null) {
            report = store.distribution(
                    parseNameList(cli.get("features"), "features"), from, to);
        } else {
            report = store.distribution(from, to);
        }
        out.println(Json.object(
                Json.field("from", Json.string(report.from().toString())),
                Json.field("to", Json.string(report.to().toString())),
                Json.field("view", report.viewId().isEmpty()
                        ? "null" : Json.string(report.viewId())),
                Json.field("empty_features", Json.stringArray(
                        report.emptyFeatures().stream()
                                .map(FeatureDistribution::featureName).toList())),
                Json.field("features", Json.array(report.features().stream()
                        .map(FeatureStoreCli::distributionJson).toList()))));
        return 0;
    }

    private static String distributionJson(FeatureDistribution row) {
        FeatureDistribution.NumericStats stats = row.numeric();
        List<String> categories = new java.util.ArrayList<>();
        row.categoryCounts().forEach((category, count) -> categories.add(Json.field(
                category, Json.object(
                        Json.field("count", Integer.toString(count)),
                        Json.field("share",
                                Json.value(row.categoryShares().get(category)))))));
        return Json.object(
                Json.field("name", Json.string(row.featureName())),
                Json.field("type", Json.string(
                        row.type().name().toLowerCase(java.util.Locale.ROOT))),
                Json.field("derived", Boolean.toString(row.derived())),
                Json.field("from", Json.string(row.from().toString())),
                Json.field("to", Json.string(row.to().toString())),
                Json.field("observations", Integer.toString(row.observations())),
                Json.field("entities", Integer.toString(row.entities())),
                Json.field("known_entities", Integer.toString(row.knownEntities())),
                Json.field("coverage", Json.value(row.coverage())),
                Json.field("unavailable", Integer.toString(row.unavailable())),
                Json.field("numeric", stats == null ? "null" : Json.object(
                        Json.field("min", Json.value(stats.min())),
                        Json.field("max", Json.value(stats.max())),
                        Json.field("mean", Json.value(stats.mean())),
                        Json.field("std_dev", Json.value(stats.stdDev())),
                        Json.field("median", Json.value(stats.median())),
                        Json.field("p25", Json.value(stats.p25())),
                        Json.field("p75", Json.value(stats.p75())),
                        Json.field("p90", Json.value(stats.p90())))),
                Json.field("categories",
                        Json.object(categories.toArray(String[]::new))));
    }


    private static int drift(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args,
                Set.of("store", "baseline-from", "baseline-to",
                        "current-from", "current-to", "view", "features", "min-psi"),
                Set.of());
        Path path = Path.of(cli.require("store"));
        if (cli.get("view") != null && cli.get("features") != null) {
            throw new IllegalArgumentException("give only one of --view or --features");
        }
        Instant baselineFrom = parseInstant(cli.require("baseline-from"), "baseline-from");
        Instant baselineTo = parseInstant(cli.require("baseline-to"), "baseline-to");
        Instant currentFrom = parseInstant(cli.require("current-from"), "current-from");
        Instant currentTo = parseInstant(cli.require("current-to"), "current-to");
        Double minPsi = null;
        if (cli.get("min-psi") != null) {
            try {
                minPsi = Double.parseDouble(cli.get("min-psi"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "--min-psi needs a non-negative number, got '"
                                + cli.get("min-psi") + "'");
            }
            if (!Double.isFinite(minPsi) || minPsi < 0) {
                throw new IllegalArgumentException(
                        "--min-psi must be finite and non-negative, got " + minPsi);
            }
        }
        FeatureStore store = load(path);
        DriftReport report;
        if (cli.get("view") != null) {
            String[] pin = parsePin(cli.get("view"));
            report = store.drift(pin[0], Integer.parseInt(pin[1]),
                    baselineFrom, baselineTo, currentFrom, currentTo);
        } else if (cli.get("features") != null) {
            report = store.drift(parseNameList(cli.get("features"), "features"),
                    baselineFrom, baselineTo, currentFrom, currentTo);
        } else {
            report = store.drift(baselineFrom, baselineTo, currentFrom, currentTo);
        }
        List<String> alerts = minPsi == null
                ? List.of()
                : report.alerts(minPsi).stream().map(FeatureDrift::featureName).toList();
        out.println(Json.object(
                Json.field("baseline_from", Json.string(report.baselineFrom().toString())),
                Json.field("baseline_to", Json.string(report.baselineTo().toString())),
                Json.field("current_from", Json.string(report.currentFrom().toString())),
                Json.field("current_to", Json.string(report.currentTo().toString())),
                Json.field("view", report.viewId().isEmpty()
                        ? "null" : Json.string(report.viewId())),
                Json.field("min_psi", minPsi == null ? "null" : Json.value(minPsi)),
                Json.field("healthy", minPsi == null
                        ? "null" : Boolean.toString(alerts.isEmpty())),
                Json.field("alerts", Json.stringArray(alerts)),
                Json.field("drifted", Json.stringArray(report.drifted().stream()
                        .map(FeatureDrift::featureName).toList())),
                Json.field("insufficient_data", Json.stringArray(
                        report.insufficientData().stream()
                                .map(FeatureDrift::featureName).toList())),
                Json.field("features", Json.array(report.features().stream()
                        .map(FeatureStoreCli::driftJson).toList()))));
        return alerts.isEmpty() ? 0 : 1;
    }

    private static String driftJson(FeatureDrift row) {
        return Json.object(
                Json.field("name", Json.string(row.featureName())),
                Json.field("type", Json.string(
                        row.type().name().toLowerCase(java.util.Locale.ROOT))),
                Json.field("derived", Boolean.toString(row.derived())),
                Json.field("status", Json.string(
                        row.status().name().toLowerCase(java.util.Locale.ROOT))),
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
                Json.field("baseline", distributionJson(row.baseline())),
                Json.field("current", distributionJson(row.current())));
    }

    private static int erase(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store", "entity", "feature"), Set.of());
        Path path = Path.of(cli.require("store"));
        String entity = cli.require("entity");
        String feature = cli.get("feature");
        FeatureStore store = load(path);
        ErasureResult result = feature == null
                ? store.eraseEntity(entity)
                : store.eraseEntityFeature(entity, feature);
        SnapshotStats stats = StoreSnapshot.save(store, path);
        out.println(Json.object(
                Json.field("entity_id", Json.string(result.entityId())),
                Json.field("feature", result.featureName() == null
                        ? "null" : Json.string(result.featureName())),
                Json.field("existed", Boolean.toString(result.existed())),
                Json.field("values_removed", Integer.toString(result.valuesRemoved())),
                Json.field("features_affected", Json.array(
                        result.featuresAffected().stream().map(Json::string).toList())),
                Json.field("stats", statsJson(stats))));
        // Idempotent by design: existed=false is reported, not an
        // error, so a retried erasure request exits 0.
        return 0;
    }

    private static int compact(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store", "before", "feature"), Set.of());
        Path path = Path.of(cli.require("store"));
        // Required, never silently "now": compacting to the wrong
        // cutoff destroys history a training window may still need.
        Instant cutoff = parseInstant(cli.require("before"), "before");
        String feature = cli.get("feature");
        FeatureStore store = load(path);
        CompactionResult result = feature == null
                ? store.compact(cutoff)
                : store.compact(feature, cutoff);
        SnapshotStats stats = StoreSnapshot.save(store, path);
        out.println(Json.object(
                Json.field("cutoff", Json.string(result.cutoff().toString())),
                Json.field("feature", result.featureName() == null
                        ? "null" : Json.string(result.featureName())),
                Json.field("values_removed", Integer.toString(result.valuesRemoved())),
                Json.field("values_kept", Integer.toString(result.valuesKept())),
                Json.field("histories_compacted",
                        Integer.toString(result.historiesCompacted())),
                Json.field("entities_affected",
                        Integer.toString(result.entitiesAffected())),
                Json.field("anchors_kept", Integer.toString(result.anchorsKept())),
                Json.field("stats", statsJson(stats))));
        return 0;
    }

    private static int stats(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store"), Set.of());
        Path path = Path.of(cli.require("store"));
        FeatureStore store = load(path);
        out.println(Json.object(
                Json.field("store", Json.string(path.toString())),
                Json.field("stats", statsJson(StoreSnapshot.stats(store)))));
        return 0;
    }

    private static int lineage(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store", "feature"), Set.of());
        FeatureStore store = load(Path.of(cli.require("store")));
        // Unknown feature throws from the library, so the CLI can
        // never print an empty lineage that reads as "safe to drop".
        out.println(LineageJson.render(store.lineage(cli.require("feature"))));
        return 0;
    }

    private static int deprecate(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args, Set.of("store", "feature", "reason", "replacement", "at"), Set.of());
        Path path = Path.of(cli.require("store"));
        FeatureStore store = load(path);
        // --at is required, never silently "now": when a feature was
        // retired is part of the record consumers will read.
        FeatureDeprecation deprecation = store.deprecate(
                cli.require("feature"),
                cli.require("reason"),
                cli.get("replacement"),
                parseInstant(cli.require("at"), "at"));
        StoreSnapshot.save(store, path);
        out.println(Json.object(
                Json.field("deprecated", DeprecationJson.render(deprecation))));
        return 0;
    }

    private static int reactivate(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store", "feature"), Set.of());
        Path path = Path.of(cli.require("store"));
        FeatureStore store = load(path);
        FeatureDeprecation lifted = store.reactivate(cli.require("feature"));
        StoreSnapshot.save(store, path);
        out.println(Json.object(
                Json.field("reactivated", Json.string(lifted.feature())),
                Json.field("lifted_deprecation", DeprecationJson.render(lifted))));
        return 0;
    }

    private static int deprecated(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(args, Set.of("store"), Set.of());
        FeatureStore store = load(Path.of(cli.require("store")));
        out.println(DeprecationJson.renderUsageList(store.deprecatedUsage()));
        return 0;
    }

    private static int audit(String[] args, PrintStream out) throws IOException {
        CliArgs cli = CliArgs.parse(
                args, Set.of("store", "action", "subject", "since", "limit"), Set.of());
        FeatureStore store = load(Path.of(cli.require("store")));
        // Filters combine (AND): each one narrows the log further.
        // An unknown --action is an error listing the valid names,
        // never an empty list that reads as "nothing happened".
        java.util.stream.Stream<AuditEvent> events = store.auditLog().stream();
        if (cli.get("action") != null) {
            AuditAction action = AuditAction.parse(cli.get("action"));
            events = events.filter(event -> event.action() == action);
        }
        if (cli.get("subject") != null) {
            String subject = cli.get("subject");
            events = events.filter(event -> subject.equals(event.subject()));
        }
        if (cli.get("since") != null) {
            long since = parseSequence(cli.get("since"));
            events = events.filter(event -> event.sequence() > since);
        }
        List<AuditEvent> filtered = events.toList();
        if (cli.get("limit") != null) {
            int limit = positiveInt(cli.get("limit"), "limit");
            if (filtered.size() > limit) {
                filtered = filtered.subList(filtered.size() - limit, filtered.size());
            }
        }
        out.println(AuditJson.renderList(filtered));
        return 0;
    }

    private static long parseSequence(String raw) {
        try {
            long sequence = Long.parseLong(raw.strip());
            if (sequence < 0) {
                throw new NumberFormatException("negative");
            }
            return sequence;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "--since must be a non-negative audit sequence, got '" + raw + "'");
        }
    }

    // ------------------------------------------------------------- helpers

    private static String featureJson(FeatureStore store, String name) {
        FeatureDef def = store.definition(name).orElseThrow();
        boolean derived = store.isDerived(name);
        String inputs = derived
                ? Json.array(store.derivedFeature(name).orElseThrow().inputs().stream()
                        .map(Json::string).toList())
                : "[]";
        return Json.object(
                Json.field("name", Json.string(def.name())),
                Json.field("type", Json.string(def.type().name().toLowerCase(java.util.Locale.ROOT))),
                Json.field("default", Json.value(def.defaultValue())),
                Json.field("ttl", def.ttl() == null ? "null" : Json.string(def.ttl().toString())),
                Json.field("derived", Boolean.toString(derived)),
                Json.field("inputs", inputs),
                Json.field("constraints", constraintsJson(def.constraints())),
                Json.field("deprecated", Boolean.toString(store.isDeprecated(name))),
                Json.field("deprecation",
                        DeprecationJson.render(store.deprecation(name))));
    }

    /** --min/--max (numeric) or --allowed a,b,c (categorical), never both. */
    private static ValueConstraints parseConstraints(CliArgs cli, String name) {
        String min = cli.get("min");
        String max = cli.get("max");
        String allowed = cli.get("allowed");
        if (allowed != null && (min != null || max != null)) {
            throw new IllegalArgumentException(
                    "feature '" + name + "': use --allowed or --min/--max, not both");
        }
        if (allowed != null) {
            return ValueConstraints.allowed(parseNameList(allowed, "allowed"));
        }
        if (min == null && max == null) {
            return ValueConstraints.none();
        }
        return ValueConstraints.range(
                min == null ? null : parseBound(min, "min", name),
                max == null ? null : parseBound(max, "max", name));
    }

    private static double parseBound(String raw, String flag, String name) {
        try {
            double value = Double.parseDouble(raw);
            if (!Double.isFinite(value)) {
                throw new NumberFormatException("not finite");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "feature '" + name + "': --" + flag
                            + " must be a finite number, got '" + raw + "'");
        }
    }

    /** Constraints as JSON: null when unconstrained, else the declared domain. */
    private static String constraintsJson(ValueConstraints constraints) {
        if (constraints.isEmpty()) {
            return "null";
        }
        List<String> fields = new java.util.ArrayList<>();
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

    private static String statsJson(SnapshotStats stats) {
        return Json.object(
                Json.field("features", Integer.toString(stats.features())),
                Json.field("derived", Integer.toString(stats.derived())),
                Json.field("views", Integer.toString(stats.views())),
                Json.field("values", Integer.toString(stats.values())),
                Json.field("entities", Integer.toString(stats.entities())));
    }

    /**
     * Loads an existing store. A missing file is an error, not an
     * empty store: silently creating one would turn a typo'd path
     * into a fresh store that swallows ingests.
     */
    private static FeatureStore load(Path path) throws IOException {
        if (!Files.exists(path)) {
            throw new IllegalArgumentException(
                    "store file " + path + " does not exist (run init first)");
        }
        try {
            return StoreSnapshot.load(path);
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().contains("transformation")) {
                throw new IllegalArgumentException(e.getMessage()
                        + "; the CLI cannot supply transformations, so snapshots with"
                        + " derived features must be opened from Java");
            }
            throw e;
        }
    }

    private static FeatureType parseType(String raw) {
        return switch (raw.toLowerCase(java.util.Locale.ROOT)) {
            case "numeric" -> FeatureType.NUMERIC;
            case "categorical" -> FeatureType.CATEGORICAL;
            case "boolean" -> FeatureType.BOOLEAN;
            default -> throw new IllegalArgumentException(
                    "unknown type '" + raw + "' (expected numeric, categorical or boolean)");
        };
    }

    /**
     * Reads a shell string against a feature type, the same coercion
     * batch ingestion applies: numbers for numeric, {@code true}/
     * {@code false} only for boolean, raw text for categorical.
     */
    static Object parseValue(FeatureType type, String raw, String featureName) {
        return switch (type) {
            case NUMERIC -> {
                try {
                    yield Double.parseDouble(raw);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(
                            "feature '" + featureName + "' is numeric and needs a number, got '"
                                    + raw + "'");
                }
            }
            case BOOLEAN -> {
                if (raw.equals("true")) {
                    yield Boolean.TRUE;
                }
                if (raw.equals("false")) {
                    yield Boolean.FALSE;
                }
                throw new IllegalArgumentException(
                        "feature '" + featureName + "' is boolean and needs true or false, got '"
                                + raw + "'");
            }
            case CATEGORICAL -> raw;
        };
    }

    private static Duration parseTtl(CliArgs cli) {
        String days = cli.get("ttl-days");
        String hours = cli.get("ttl-hours");
        String minutes = cli.get("ttl-minutes");
        int given = (days != null ? 1 : 0) + (hours != null ? 1 : 0) + (minutes != null ? 1 : 0);
        if (given == 0) {
            return null;
        }
        if (given > 1) {
            throw new IllegalArgumentException(
                    "give only one of --ttl-days, --ttl-hours, --ttl-minutes");
        }
        if (days != null) {
            return Duration.ofDays(positiveLong(days, "ttl-days"));
        }
        if (hours != null) {
            return Duration.ofHours(positiveLong(hours, "ttl-hours"));
        }
        return Duration.ofMinutes(positiveLong(minutes, "ttl-minutes"));
    }

    private static long positiveLong(String raw, String flag) {
        long value;
        try {
            value = Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + flag + " needs a whole number, got '" + raw + "'");
        }
        if (value <= 0) {
            throw new IllegalArgumentException("--" + flag + " must be positive, got " + value);
        }
        return value;
    }
}
