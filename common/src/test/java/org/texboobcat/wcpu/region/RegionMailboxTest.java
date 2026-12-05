package org.texboobcat.wcpu.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RegionMailboxTest {

    @Test
    void deliversBySenderThenPostingOrderWhateverTheArrivalOrder() {
        RegionMailbox<String> box = new RegionMailbox<>();
        box.post(3, "c1");
        box.post(1, "a1");
        box.post(3, "c2");
        box.post(1, "a2");
        box.post(RegionMailbox.NO_REGION, "main");
        List<String> seen = new ArrayList<>();

        assertEquals(5, box.deliver(m -> true, seen::add));

        assertEquals(List.of("main", "a1", "a2", "c1", "c2"), seen);
        assertTrue(box.isEmpty());
    }

    @Test
    void messagesForOthersStayAndKeepTheirPlace() {
        RegionMailbox<String> box = new RegionMailbox<>();
        box.post(1, "mine-1");
        box.post(1, "theirs");
        box.post(1, "mine-2");
        List<String> seen = new ArrayList<>();

        box.deliver(m -> m.startsWith("mine"), seen::add);
        assertEquals(List.of("mine-1", "mine-2"), seen);
        assertEquals(1, box.size());

        box.deliver(m -> true, seen::add);
        assertEquals(List.of("mine-1", "mine-2", "theirs"), seen);
    }

    @Test
    void postedWhileDeliveringWaitsForTheNextDelivery() {
        RegionMailbox<String> box = new RegionMailbox<>();
        box.post(1, "first");
        List<String> seen = new ArrayList<>();

        box.deliver(m -> true, m -> {
            seen.add(m);
            box.post(1, "reply");
        });

        assertEquals(List.of("first"), seen);
        assertEquals(1, box.size());
    }

    @Test
    void aFailingHandlerDoesNotDropTheRest() {
        RegionMailbox<String> box = new RegionMailbox<>();
        box.post(1, "a");
        box.post(1, "boom");
        box.post(1, "c");
        List<String> seen = new ArrayList<>();

        assertThrows(IllegalStateException.class, () -> box.deliver(m -> true, m -> {
            seen.add(m);
            if (m.equals("boom")) {
                throw new IllegalStateException();
            }
        }));

        assertEquals(List.of("a", "boom", "c"), seen);
        assertTrue(box.isEmpty());
    }
}
