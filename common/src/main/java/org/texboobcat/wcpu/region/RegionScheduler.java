package org.texboobcat.wcpu.region;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Consumer;

/**
 * Persistent worker threads for region tasks.
 *
 * <ul>
 *   <li><b>Shared queue:</b> any idle worker takes the next unpinned task, so the plan does not
 *       need to guess how long each task will really take.</li>
 *   <li><b>Pinned tasks:</b> a task may name a worker; only that worker runs it, and it takes it
 *       before anything shared. Region state is protected by region ownership, not by the thread,
 *       so pinning is a scheduling choice only.</li>
 *   <li><b>Priorities:</b> tasks start in submission order, so callers submit the most important
 *       and most expensive first (see {@link LoadBalancePlanner}).</li>
 *   <li><b>Concurrency cap:</b> at most {@code maxConcurrent} tasks run at once, which leaves
 *       cores free for the main thread, network and GC.</li>
 * </ul>
 *
 * <p>Worker threads are never created per region. No Minecraft dependencies.
 */
public final class RegionScheduler {

    /** Worker thread; the marker lets the rest of the mod tell region workers from the main thread. */
    public static final class Worker extends Thread implements PhaseStats.WorkerMarker {
        private final int index;

        private Worker(Runnable loop, int index, ClassLoader loader) {
            super(loop, "wcpu-region-" + index);
            this.index = index;
            this.setDaemon(true);
            this.setContextClassLoader(loader);
        }

        public int index() {
            return this.index;
        }
    }

    private final List<Worker> workers = new ArrayList<>();
    private final Deque<Runnable> shared = new ArrayDeque<>();
    private final List<Deque<Runnable>> pinned = new ArrayList<>();
    private final Object queueLock = new Object();
    private boolean shutdown;
    private final int parallelism;
    private final Semaphore permits;
    private final AtomicLongArray busyNanos;

    public RegionScheduler(int parallelism, int maxConcurrent) {
        if (parallelism < 1) {
            throw new IllegalArgumentException("parallelism must be >= 1: " + parallelism);
        }
        this.parallelism = parallelism;
        this.permits = new Semaphore(Math.max(1, Math.min(maxConcurrent, parallelism)));
        this.busyNanos = new AtomicLongArray(parallelism);
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        for (int i = 0; i < parallelism; i++) {
            int index = i;
            this.pinned.add(new ArrayDeque<>());
            this.workers.add(new Worker(() -> work(index), index, loader));
        }
        this.workers.forEach(Thread::start);
    }

    public int parallelism() {
        return this.parallelism;
    }

    public boolean isRunning() {
        synchronized (this.queueLock) {
            return !this.shutdown;
        }
    }

    /** Total task time on workers so far; the difference between two reads over a wall interval is utilization. */
    public long busyNanos() {
        long sum = 0L;
        for (int i = 0; i < this.busyNanos.length(); i++) {
            sum += this.busyNanos.get(i);
        }
        return sum;
    }

    /** Task time of one worker so far. */
    public long busyNanos(int worker) {
        return this.busyNanos.get(worker);
    }

    /** Fraction of the pool's capacity used between two reads of {@link #busyNanos()}. */
    public double utilization(long busyBefore, long busyAfter, long wallNanos) {
        return wallNanos <= 0L ? 0.0 : Math.min(1.0, (double) (busyAfter - busyBefore) / ((double) wallNanos * this.parallelism));
    }

    /** Fire and forget. {@code onFailure} receives anything the task throws. */
    public void execute(Runnable task, Consumer<Throwable> onFailure) {
        execute(-1, task, onFailure);
    }

    /** Like {@link #execute}, on one worker; an index outside the pool means any worker. */
    public void execute(int worker, Runnable task, Consumer<Throwable> onFailure) {
        enqueue(worker, () -> runGuarded(task, onFailure));
    }

    private void enqueue(int worker, Runnable job) {
        synchronized (this.queueLock) {
            if (this.shutdown) {
                throw new RejectedExecutionException("region scheduler is shut down");
            }
            boolean named = worker >= 0 && worker < this.parallelism;
            (named ? this.pinned.get(worker) : this.shared).add(job);
            this.queueLock.notifyAll();
        }
    }

    private void work(int index) {
        for (Runnable job = take(index); job != null; job = take(index)) {
            try {
                job.run();
            } catch (Throwable t) {
                // Only a failing failure handler gets here; the worker must survive it.
                Thread current = Thread.currentThread();
                current.getUncaughtExceptionHandler().uncaughtException(current, t);
            }
        }
    }

    // Null once shut down and nothing is left for this worker.
    private Runnable take(int index) {
        synchronized (this.queueLock) {
            while (true) {
                Runnable job = this.pinned.get(index).poll();
                if (job == null) {
                    job = this.shared.poll();
                }
                if (job != null || this.shutdown) {
                    return job;
                }
                try {
                    this.queueLock.wait();
                } catch (InterruptedException e) {
                    // A stray interrupt must not retire a worker; shutdown is a flag.
                }
            }
        }
    }

    /**
     * Runs the tasks and returns when all have finished. Tasks start in list order. If any task
     * fails the rest still run, and the first failure is thrown afterwards with the others
     * attached as suppressed.
     */
    public void runAllAndWait(List<Runnable> tasks) {
        runAllAndWait(tasks, null);
    }

    /** As above; {@code targets[i]} names the worker for task i, or -1 for any. */
    public void runAllAndWait(List<Runnable> tasks, int[] targets) {
        if (tasks.isEmpty()) {
            return;
        }
        CountDownLatch latch = new CountDownLatch(tasks.size());
        List<Throwable> failures = new ArrayList<>(0);
        for (int i = 0; i < tasks.size(); i++) {
            Runnable task = tasks.get(i);
            try {
                enqueue(targets == null ? -1 : targets[i], () -> {
                    try {
                        runGuarded(task, failure -> {
                            synchronized (failures) {
                                failures.add(failure);
                            }
                        });
                    } finally {
                        latch.countDown();
                    }
                });
            } catch (RejectedExecutionException e) {
                latch.countDown();
                synchronized (failures) {
                    failures.add(e);
                }
            }
        }
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted waiting for region workers", e);
        }
        rethrow(failures);
    }

    // Throws the first failure with the others attached as suppressed.
    private static void rethrow(List<Throwable> failures) {
        synchronized (failures) {
            if (!failures.isEmpty()) {
                Throwable first = failures.get(0);
                for (int i = 1; i < failures.size(); i++) {
                    first.addSuppressed(failures.get(i));
                }
                throw new IllegalStateException("region task failed on a worker thread", first);
            }
        }
    }

    private void runGuarded(Runnable task, Consumer<Throwable> onFailure) {
        Thread thread = Thread.currentThread();
        this.permits.acquireUninterruptibly();
        long start = System.nanoTime();
        try {
            task.run();
        } catch (Throwable t) {
            onFailure.accept(t);
        } finally {
            long elapsed = System.nanoTime() - start;
            this.permits.release();
            if (thread instanceof Worker worker) {
                this.busyNanos.addAndGet(worker.index(), elapsed);
            }
        }
    }

    public boolean shutdownAndAwait(long timeout, TimeUnit unit) throws InterruptedException {
        synchronized (this.queueLock) {
            this.shutdown = true;
            this.queueLock.notifyAll();
        }
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        for (Worker worker : this.workers) {
            TimeUnit.NANOSECONDS.timedJoin(worker, Math.max(1L, deadline - System.nanoTime()));
        }
        if (this.workers.stream().noneMatch(Thread::isAlive)) {
            return true;
        }
        this.workers.forEach(Thread::interrupt);
        return false;
    }
}
