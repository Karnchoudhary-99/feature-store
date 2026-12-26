package com.karn.featurestore;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Parses the entity list a batch-scoring run consumes: one entity id
 * per line, blank lines and {@code #} comment lines ignored, ids
 * trimmed. Shared by the CLI's {@code --entities-file} and the HTTP
 * {@code POST /batch-score} body so the two surfaces accept exactly
 * the same file.
 *
 * <p>Duplicates are refused with both line numbers rather than
 * silently de-duplicated: an id appearing twice in a scoring list is
 * almost always an upstream join bug, and quietly scoring it once
 * would hide it. An empty list is refused too — a batch that scores
 * nobody is a broken job, not a successful one.
 */
final class EntityList {

    private EntityList() {
    }

    static List<String> parse(String text) {
        List<String> entities = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String id = lines[i].strip();
            if (id.isEmpty() || id.startsWith("#")) {
                continue;
            }
            if (!seen.add(id)) {
                throw new IllegalArgumentException(
                        "duplicate entity '" + id + "' at line " + (i + 1)
                                + " of the entity list");
            }
            entities.add(id);
        }
        if (entities.isEmpty()) {
            throw new IllegalArgumentException(
                    "entity list is empty (one entity id per line,"
                            + " '#' comments and blank lines ignored)");
        }
        return List.copyOf(entities);
    }
}
