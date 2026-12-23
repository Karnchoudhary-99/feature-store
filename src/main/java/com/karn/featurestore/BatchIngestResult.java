package com.karn.featurestore;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of a batch ingestion (CSV or JSONL): how many data rows the
 * input held, how many landed in the store, and exactly which rows
 * were rejected and why. Batch ingestion is deliberately not
 * all-or-nothing — one malformed row must not lose a whole backfill —
 * so the caller gets the good rows ingested and a per-row report to
 * fix and replay the bad ones.
 *
 * @param totalRows data rows seen (blank lines and, for CSV, the
 *                  header do not count)
 * @param ingested  rows accepted into the store
 * @param errors    one entry per rejected row, in input order;
 *                  {@code errors.size() == totalRows - ingested}
 */
public record BatchIngestResult(int totalRows, int ingested, List<RowError> errors) {

    public BatchIngestResult {
        if (totalRows < 0) {
            throw new IllegalArgumentException("totalRows must be >= 0, got " + totalRows);
        }
        if (ingested < 0 || ingested > totalRows) {
            throw new IllegalArgumentException(
                    "ingested must be between 0 and totalRows (" + totalRows + "), got " + ingested);
        }
        errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
        if (errors.size() != totalRows - ingested) {
            throw new IllegalArgumentException(
                    "errors (" + errors.size() + ") must account for every rejected row ("
                            + (totalRows - ingested) + " of " + totalRows + " not ingested)");
        }
    }

    /** Rows rejected, each described in {@link #errors()}. */
    public int rejected() {
        return errors.size();
    }

    /** Whether every data row landed in the store. */
    public boolean allIngested() {
        return errors.isEmpty();
    }

    /** One-line human summary, e.g. {@code "ingested 98/100 rows (2 rejected)"}. */
    public String summary() {
        return "ingested " + ingested + "/" + totalRows + " rows"
                + (errors.isEmpty() ? "" : " (" + errors.size() + " rejected)");
    }

    /**
     * One rejected row.
     *
     * @param line    1-based line number in the input (for CSV the
     *                header is line 1, so the first data row is line 2)
     * @param raw     the row exactly as it appeared, for fix-and-replay
     * @param message why the row was rejected
     */
    public record RowError(int line, String raw, String message) {

        public RowError {
            if (line < 1) {
                throw new IllegalArgumentException("line must be >= 1, got " + line);
            }
            Objects.requireNonNull(raw, "raw");
            Objects.requireNonNull(message, "message");
            if (message.isBlank()) {
                throw new IllegalArgumentException("message must not be blank");
            }
        }
    }
}
