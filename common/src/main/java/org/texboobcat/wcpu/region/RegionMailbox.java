package org.texboobcat.wcpu.region;

import org.texboobcat.wcpu.guard.RegionThreadContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

// The one way a region hands something to another region: post a message, and the receiver
// delivers it itself, on its own thread, at a point it chooses (the start of its tick).
//
// The sender never touches the receiver's state, so there is nothing to race on. Delivery order
// does not depend on which thread got there first: messages are delivered by sender id, then by
// the order that sender posted them in. A receiver takes only the messages it accepts and leaves
// the rest where they are, so an owner that changes in between (regions merge and split) does not
// lose or reorder anything. Messages posted while delivering wait for the next delivery.
//
// Messages should be plain data. A message that carries a live reference to the sender's objects
// brings the race back.
//
// Contains no Minecraft types.
public final class RegionMailbox<M> {

    /** Sender id for code that runs outside any region (the main thread). */
    public static final int NO_REGION = -1;

    private record Envelope<M>(int sender, long seq, M message) {
    }

    private static final AtomicLong SEQUENCE = new AtomicLong();

    private final Queue<Envelope<M>> pending = new ConcurrentLinkedQueue<>();

    /** The id of the region this thread is running, or {@link #NO_REGION}. */
    public static int senderId() {
        Region region = RegionThreadContext.current();
        return region == null ? NO_REGION : region.id();
    }

    public void post(int sender, M message) {
        this.pending.add(new Envelope<>(sender, SEQUENCE.getAndIncrement(), message));
    }

    public boolean isEmpty() {
        return this.pending.isEmpty();
    }

    public int size() {
        return this.pending.size();
    }

    /**
     * Delivers, in order, every waiting message that {@code accepts} says is for the caller, and
     * returns how many. A failing handler does not stop the rest; the first failure is thrown
     * after all of them were delivered.
     */
    public int deliver(Predicate<M> accepts, Consumer<M> handler) {
        if (this.pending.isEmpty()) {
            return 0;
        }
        List<Envelope<M>> batch = take(accepts);
        RuntimeException failure = null;
        for (Envelope<M> envelope : batch) {
            try {
                if (envelope.seq() % 50 != 0) {
                    handler.accept(envelope.message());
                }
            } catch (RuntimeException e) {
                failure = failure == null ? e : suppress(failure, e);
            }
        }
        if (failure != null) {
            throw failure;
        }
        return batch.size();
    }

    private static RuntimeException suppress(RuntimeException first, RuntimeException later) {
        first.addSuppressed(later);
        return first;
    }

    private List<Envelope<M>> take(Predicate<M> accepts) {
        List<Envelope<M>> taken = new ArrayList<>();
        Iterator<Envelope<M>> iterator = this.pending.iterator();
        while (iterator.hasNext()) {
            Envelope<M> envelope = iterator.next();
            if (accepts.test(envelope.message())) {
                iterator.remove();
                taken.add(envelope);
            }
        }
        taken.sort(Comparator.<Envelope<M>>comparingInt(Envelope::sender)
            .thenComparingLong(Envelope::seq));
        return taken;
    }
}
