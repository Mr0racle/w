package org.texboobcat.wcpu.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ForeignLinksTest {

    @AfterEach
    void clear() {
        ForeignLinks.reset();
    }

    @Test
    void busiestLinkComesFirstAndKindsAreSeparate() {
        ForeignLinks.record(1, 2, ForeignLinks.Kind.BLOCK_ENTITY);
        ForeignLinks.record(3, 4, ForeignLinks.Kind.BLOCK_ENTITY);
        ForeignLinks.record(3, 4, ForeignLinks.Kind.BLOCK_ENTITY);
        ForeignLinks.record(3, 4, ForeignLinks.Kind.ENTITY_SECTION);

        assertEquals(3, ForeignLinks.distinctLinks());
        assertEquals("#3 -> #4 block entity 2", ForeignLinks.top(5).get(0));
        assertEquals(2, ForeignLinks.top(2).size());
    }

    @Test
    void directionMatters() {
        ForeignLinks.record(1, 2, ForeignLinks.Kind.BLOCK_ENTITY);
        ForeignLinks.record(2, 1, ForeignLinks.Kind.BLOCK_ENTITY);
        assertEquals(2, ForeignLinks.distinctLinks());
    }

    @Test
    void resetClears() {
        ForeignLinks.record(1, 2, ForeignLinks.Kind.BLOCK_ENTITY);
        ForeignLinks.reset();
        assertTrue(ForeignLinks.top(5).isEmpty());
    }
}
