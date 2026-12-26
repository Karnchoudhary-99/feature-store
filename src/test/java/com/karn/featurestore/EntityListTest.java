package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class EntityListTest {

    @Test
    void parsesOneIdPerLineTrimmingAndSkippingBlanksAndComments() {
        assertEquals(List.of("u1", "u2", "user-42"),
                EntityList.parse("# nightly cohort\n\nu1\n  u2  \n"
                        + "# late joiners\nuser-42\n"));
    }

    @Test
    void handlesCrLfAndNoTrailingNewline() {
        assertEquals(List.of("u1", "u2"), EntityList.parse("u1\r\nu2"));
    }

    @Test
    void duplicateIdIsRefusedWithItsLineNumber() {
        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> EntityList.parse("u1\nu2\nu1\n"));
        assertTrue(error.getMessage().contains("line 3"),
                error.getMessage());
    }

    @Test
    void emptyListIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> EntityList.parse(""));
        assertThrows(IllegalArgumentException.class,
                () -> EntityList.parse("\n# only comments\n\n"));
    }
}
