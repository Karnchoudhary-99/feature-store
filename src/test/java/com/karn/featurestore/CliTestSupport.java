package com.karn.featurestore;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Runs the CLI in-process and captures exit code, stdout and stderr. */
final class CliTestSupport {

    record Result(int exitCode, String out, String err) {
    }

    private final Path store;

    CliTestSupport(Path store) {
        this.store = store;
    }

    Path store() {
        return store;
    }

    /** Runs {@code <command> --store <path> <flags...>}. */
    Result run(String command, String... flags) {
        List<String> args = new ArrayList<>();
        args.add(command);
        args.add("--store");
        args.add(store.toString());
        args.addAll(List.of(flags));
        return runRaw(args.toArray(String[]::new));
    }

    static Result runRaw(String... args) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        int exit = FeatureStoreCli.run(
                args,
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
        return new Result(
                exit,
                outBytes.toString(StandardCharsets.UTF_8).strip(),
                errBytes.toString(StandardCharsets.UTF_8).strip());
    }
}
