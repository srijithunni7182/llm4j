package io.github.llm4j.batch;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * A batch run as ordinary calls on a bounded pool in this process (the opt-in fallback). Each group
 * of items is one task: one item for chat, a chunk for embeddings. A group that starts after a
 * cancel is answered {@link BatchResult.Cancelled} without a call. The pool is created for the run
 * and shuts itself down when the last task ends.
 */
final class ConcurrentRun {

    private static final AtomicInteger THREADS = new AtomicInteger();

    private final int itemCount;
    private final Map<String, BatchResult> results = new ConcurrentHashMap<>();
    private final AtomicInteger running = new AtomicInteger();
    private final CompletableFuture<Void> done;
    private volatile boolean cancelled;

    ConcurrentRun(
            List<List<BatchItem>> groups,
            int concurrency,
            Function<List<BatchItem>, List<BatchResult>> work) {
        this.itemCount = groups.stream().mapToInt(List::size).sum();
        ExecutorService pool =
                Executors.newFixedThreadPool(Math.min(concurrency, groups.size()), daemonThreads());
        List<CompletableFuture<Void>> tasks = new ArrayList<>();
        for (List<BatchItem> group : groups) {
            tasks.add(CompletableFuture.runAsync(() -> runGroup(group, work), pool));
        }
        pool.shutdown();
        this.done = CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new));
    }

    private void runGroup(
            List<BatchItem> group, Function<List<BatchItem>, List<BatchResult>> work) {
        if (cancelled) {
            group.forEach(item -> results.put(item.id(), new BatchResult.Cancelled(item.id())));
            return;
        }
        running.addAndGet(group.size());
        try {
            for (BatchResult result : work.apply(group)) results.put(result.id(), result);
        } finally {
            running.addAndGet(-group.size());
        }
    }

    void cancel() {
        cancelled = true;
    }

    boolean ended() {
        return done.isDone();
    }

    BatchProgress progress() {
        int succeeded = 0;
        int failed = 0;
        int cancelledCount = 0;
        for (BatchResult result : results.values()) {
            if (result instanceof BatchResult.Failed) failed++;
            else if (result instanceof BatchResult.Cancelled) cancelledCount++;
            else succeeded++;
        }
        int inFlight = running.get();
        int queued = Math.max(0, itemCount - results.size() - inFlight);
        return new BatchProgress(ended(), queued, inFlight, succeeded, failed, 0, cancelledCount);
    }

    /**
     * Waits for every task, at most {@code max} (null: no limit); past it, cancels what has not
     * started and waits for the calls in flight, which have their own timeouts.
     */
    void awaitDone(Duration max) throws InterruptedException {
        try {
            if (max == null) {
                done.get();
            } else {
                try {
                    done.get(max.toMillis(), TimeUnit.MILLISECONDS);
                } catch (TimeoutException late) {
                    cancel();
                    done.get();
                }
            }
        } catch (ExecutionException e) {
            throw new IllegalStateException(
                    "a fallback batch task failed unexpectedly", e.getCause());
        }
    }

    /** The result of one item, once the run has ended. */
    BatchResult result(String id) {
        return results.get(id);
    }

    private static ThreadFactory daemonThreads() {
        return task -> {
            Thread thread = new Thread(task, "llm4j-batch-" + THREADS.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
