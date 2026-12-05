package org.texboobcat.wcpu.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;

// Many threads post and several receivers deliver at the same time. Nothing may be lost, nothing
// delivered twice, and what one sender posted must reach one receiver in the order it was posted.
class RegionMailboxConcurrencyTest {

    private static final int SENDERS = 6;
    private static final int RECEIVERS = 3;
    private static final int PER_SENDER = 4000;

    private record Message(int sender, int receiver, int number) {
    }

    @Test
    void concurrentPostsAndDeliveriesLoseNothingAndKeepSenderOrder() throws Exception {
        RegionMailbox<Message> box = new RegionMailbox<>();
        AtomicInteger sendersDone = new AtomicInteger();
        AtomicIntegerArray delivered = new AtomicIntegerArray(SENDERS * PER_SENDER);
        ExecutorService pool = Executors.newFixedThreadPool(SENDERS + RECEIVERS);
        List<Future<?>> work = new ArrayList<>();
        try {
            for (int receiver = 0; receiver < RECEIVERS; receiver++) {
                int id = receiver;
                work.add(pool.submit(() -> receive(box, id, sendersDone, delivered)));
            }
            for (int sender = 0; sender < SENDERS; sender++) {
                int id = sender;
                work.add(pool.submit(() -> send(box, id, sendersDone)));
            }
            for (Future<?> future : work) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        for (int i = 0; i < delivered.length(); i++) {
            assertEquals(1, delivered.get(i), "message " + i + " was delivered "
                + delivered.get(i) + " times");
        }
        assertTrue(box.isEmpty());
    }

    private static void send(RegionMailbox<Message> box, int sender, AtomicInteger sendersDone) {
        for (int n = 0; n < PER_SENDER; n++) {
            box.post(sender, new Message(sender, n % RECEIVERS, n));
        }
        sendersDone.incrementAndGet();
    }

    private static void receive(RegionMailbox<Message> box, int receiver,
                                AtomicInteger sendersDone, AtomicIntegerArray delivered) {
        int[] last = new int[SENDERS];
        java.util.Arrays.fill(last, -1);
        while (sendersDone.get() < SENDERS || !box.isEmpty()) {
            box.deliver(m -> m.receiver() == receiver, m -> {
                assertTrue(m.number() > last[m.sender()], "sender " + m.sender()
                    + " reached receiver " + receiver + " out of order: " + m.number()
                    + " after " + last[m.sender()]);
                last[m.sender()] = m.number();
                delivered.incrementAndGet(m.sender() * PER_SENDER + m.number());
            });
        }
    }
}
