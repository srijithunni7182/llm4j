package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.telemetry.ErrorCategory;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The in-process run behind the fallback: its counts, its deadline and an unexpected failure. */
class ConcurrentRunTest {

    private static List<BatchItem> one(String id) {
        return List.of(new EmbeddingItem(id, "text " + id));
    }

    private static List<BatchResult> answer(List<BatchItem> group) {
        String id = group.get(0).id();
        if (id.startsWith("f")) {
            return List.of(
                    new BatchResult.Failed(id, new BatchError(ErrorCategory.SERVER_ERROR, "no")));
        }
        return List.of(new BatchResult.Embedded(id, new float[] {1f}));
    }

    @Test
    void progressCountsSucceededFailedAndCancelledItems() throws InterruptedException {
        ConcurrentRun run =
                new ConcurrentRun(
                        List.of(one("s1"), one("f1"), one("s2")), 1, ConcurrentRunTest::answer);
        run.awaitDone(null);

        assertThat(run.progress()).isEqualTo(new BatchProgress(true, 0, 0, 2, 1, 0, 0));
    }

    @Test
    void progressWhileRunningCountsWhatIsInFlightAndWhatIsQueued() throws InterruptedException {
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ConcurrentRun run =
                new ConcurrentRun(
                        List.of(one("a"), one("b"), one("c")),
                        1,
                        group -> {
                            started.countDown();
                            try {
                                release.await();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            assertThat(Thread.currentThread().isDaemon()).isTrue();
                            return answer(group);
                        });
        started.await();
        try {
            assertThat(run.progress()).isEqualTo(new BatchProgress(false, 2, 1, 0, 0, 0, 0));
        } finally {
            release.countDown();
        }
        run.awaitDone(null);
        assertThat(run.progress()).isEqualTo(new BatchProgress(true, 0, 0, 3, 0, 0, 0));
    }

    @Test
    void aRunThatEndsWithinItsDeadlineIsNotCancelled() throws InterruptedException {
        ConcurrentRun run =
                new ConcurrentRun(List.of(one("a"), one("b")), 2, ConcurrentRunTest::answer);
        run.awaitDone(Duration.ofMinutes(1));

        assertThat(run.ended()).isTrue();
        assertThat(run.progress().succeeded()).isEqualTo(2);
    }

    @Test
    void pastItsDeadlineTheRunCancelsWhatHasNotStartedAndWaitsForTheCallInFlight()
            throws InterruptedException {
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        ConcurrentRun run =
                ConcurrentRun.cancellable(
                        List.of(one("a"), one("b"), one("c")),
                        1,
                        (group, cancelled) -> {
                            if (group.get(0).id().equals("a")) {
                                inside.countDown();
                                // Holds the first call until the deadline has passed and the run
                                // is cancelled; it then finishes within the grace.
                                while (!cancelled.getAsBoolean()) Thread.onSpinWait();
                            }
                            return answer(group);
                        });

        // "a" must be in flight before the deadline passes, or the cancel rightly reaches it first
        assertThat(inside.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        run.awaitDone(Duration.ofMillis(1), Duration.ofMinutes(1));

        assertThat(run.result("a")).isInstanceOf(BatchResult.Embedded.class);
        assertThat(run.result("b")).isInstanceOf(BatchResult.Cancelled.class);
        assertThat(run.result("c")).isInstanceOf(BatchResult.Cancelled.class);
        assertThat(run.progress()).isEqualTo(new BatchProgress(true, 0, 0, 1, 0, 0, 2));
    }

    @Test
    void aCallThatOutlastsTheGraceDoesNotHoldTheWaiterAndHasNoResult() throws InterruptedException {
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        ConcurrentRun run =
                ConcurrentRun.cancellable(
                        List.of(one("a"), one("b")),
                        1,
                        (group, cancelled) -> {
                            if (group.get(0).id().equals("a")) {
                                inside.countDown();
                                try {
                                    release.await();
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            return answer(group);
                        });

        // the call must be in flight before the wait times out: a cancel that comes before the pool's
        // thread has even started "a" rightly answers it Cancelled, which is not what this test is about
        assertThat(inside.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        long started = System.nanoTime();
        run.awaitDone(Duration.ofMillis(1), Duration.ofMillis(50));
        long waitedMillis = (System.nanoTime() - started) / 1_000_000;
        try {
            assertThat(waitedMillis).isLessThan(10_000);
            // the one worker is still inside "a", so "b" has not started either: no result yet
            assertThat(run.result("a")).isNull();
            assertThat(run.result("b")).isNull();
        } finally {
            release.countDown();
        }
    }

    @Test
    void aTaskThatThrowsIsReportedAsAnUnexpectedFailureWithItsCause() {
        IllegalStateException bug = new IllegalStateException("bug in the work");
        ConcurrentRun run =
                new ConcurrentRun(
                        List.of(one("a")),
                        1,
                        group -> {
                            throw bug;
                        });

        assertThatThrownBy(() -> run.awaitDone(Duration.ofMinutes(1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unexpectedly")
                .hasCause(bug);
    }
}
