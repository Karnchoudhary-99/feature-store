package com.karn.featurestore;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Minimal {@code --flag value} / {@code --flag=value} parser for the
 * snapshot CLI. Deliberately strict, in the same spirit as the batch
 * and snapshot parsers: an unknown flag, a duplicated flag, a missing
 * value or a stray positional argument is an error naming the
 * problem, never silently ignored — a typo'd flag in a cron job must
 * fail loudly, not run with a default the operator did not choose.
 *
 * <p>Boolean flags (no value) are declared separately from valued
 * flags; giving a boolean flag a value, or a valued flag none, is an
 * error.
 */
final class CliArgs {

    private final Map<String, String> values;
    private final Set<String> switches;

    private CliArgs(Map<String, String> values, Set<String> switches) {
        this.values = values;
        this.switches = switches;
    }

    /**
     * Parses {@code args} against the flags a command accepts.
     *
     * @param valuedFlags   flags that take a value ({@code --name x})
     * @param booleanFlags  flags that stand alone ({@code --force})
     * @throws IllegalArgumentException on any malformed input
     */
    static CliArgs parse(String[] args, Set<String> valuedFlags, Set<String> booleanFlags) {
        Map<String, String> values = new LinkedHashMap<>();
        Set<String> switches = new LinkedHashSet<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--") || arg.length() == 2) {
                throw new IllegalArgumentException(
                        "unexpected argument '" + arg + "' (flags look like --name value)");
            }
            String body = arg.substring(2);
            String name = body;
            String inlineValue = null;
            int eq = body.indexOf('=');
            if (eq >= 0) {
                name = body.substring(0, eq);
                inlineValue = body.substring(eq + 1);
            }
            if (booleanFlags.contains(name)) {
                if (inlineValue != null) {
                    throw new IllegalArgumentException(
                            "flag --" + name + " takes no value, got '" + inlineValue + "'");
                }
                if (!switches.add(name)) {
                    throw new IllegalArgumentException("flag --" + name + " given twice");
                }
            } else if (valuedFlags.contains(name)) {
                String value = inlineValue;
                if (value == null) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("flag --" + name + " needs a value");
                    }
                    value = args[++i];
                }
                if (value.isEmpty()) {
                    throw new IllegalArgumentException("flag --" + name + " needs a non-empty value");
                }
                if (values.putIfAbsent(name, value) != null) {
                    throw new IllegalArgumentException("flag --" + name + " given twice");
                }
            } else {
                throw new IllegalArgumentException("unknown flag --" + name);
            }
        }
        return new CliArgs(values, switches);
    }

    /** Whether a boolean flag was given. */
    boolean has(String flag) {
        return switches.contains(flag);
    }

    /** The flag's value, or {@code null} if it was not given. */
    String get(String flag) {
        return values.get(flag);
    }

    /** The flag's value, or {@code fallback} if it was not given. */
    String getOrDefault(String flag, String fallback) {
        return values.getOrDefault(flag, fallback);
    }

    /**
     * The flag's value.
     *
     * @throws IllegalArgumentException if the flag was not given
     */
    String require(String flag) {
        String value = values.get(flag);
        if (value == null) {
            throw new IllegalArgumentException("missing required flag --" + flag);
        }
        return value;
    }
}
