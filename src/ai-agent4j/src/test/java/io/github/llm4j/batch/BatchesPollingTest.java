package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.exception.LLMException;
import io.github.llm4j.model.LLMResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** R4: waiting with backoff on an injected clock, and never past the deadline. */
class BatchesPollingTest {

    private static final BatchCapability DAY =
            BatchCapability.of(1000, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    private final TestTime time = new TestTime();

    @Test
    void pollsWithADoublingIntervalUpToItsMaximum() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(DAY).endingAfterPolls(6);
        Batches batches =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(time)
                        .pollEvery(Duration.ofSeconds(30), Duration.ofMinutes(5))
                        .build();

        batches.run(List.of(item("a", "m")));

        assertThat(time.sleeps())
                .containsExactly(
                        Duration.ofSeconds(30),
                        Duration.ofSeconds(60),
                        Duration.ofSeconds(120),
                        Duration.ofSeconds(240),
                        Duration.ofMinutes(5),
                        Duration.ofMinutes(5));
    }

    @Test
    void theDefaultPollingStartsAtThirtySecondsAndStopsAtFiveMinutes() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(DAY).endingAfterPolls(7);
        Batches.builder(new FakeClient(provider))
                .clock(time)
                .sleeper(time)
                .build()
                .run(List.of(item("a", "m")));
        assertThat(time.sleeps()).first().isEqualTo(Duration.ofSeconds(30));
        assertThat(time.sleeps()).last().isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aBatchThatHasEndedAtTheFirstLookIsNotWaitedFor() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(DAY);
        Batches.builder(new FakeClient(provider))
                .clock(time)
                .sleeper(time)
                .build()
                .run(List.of(item("a", "m")));
        assertThat(time.sleeps()).isEmpty();
    }

    @Test
    void pastTheDeadlineTheBatchIsCancelledAndWhatDidNotFinishComesBackCancelled() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(DAY)
                        .endingAfterPolls(1_000_000)
                        .resultsForPart(
                                1,
                                List.of(
                                        new BatchResult.Succeeded(
                                                "a", LLMResponse.builder().content("x").build())));
        Batches batches =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(time)
                        .deadline(Duration.ofHours(2))
                        .build();

        List<BatchResult> results = batches.run(List.of(item("a", "m"), item("b", "m")));

        assertThat(provider.cancelled()).containsExactly("part-1");
        assertThat(results.get(0)).isInstanceOf(BatchResult.Succeeded.class);
        assertThat(results.get(1)).isEqualTo(new BatchResult.Cancelled("b"));
        assertThat(Duration.between(TestTime.START, time.instant()))
                .isLessThan(Duration.ofHours(3));
    }

    @Test
    void theDefaultDeadlineIsTheProvidersWindow() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(
                                BatchCapability.of(
                                        10,
                                        10_000,
                                        Duration.ofHours(1),
                                        LocalDate.of(2026, 12, 19)))
                        .endingAfterPolls(1_000_000);
        Batches.builder(new FakeClient(provider))
                .clock(time)
                .sleeper(time)
                .build()
                .run(List.of(item("a", "m")));
        assertThat(provider.cancelled()).containsExactly("part-1");
        Duration waited = Duration.between(TestTime.START, time.instant());
        assertThat(waited)
                .isGreaterThanOrEqualTo(Duration.ofHours(1))
                .isLessThan(Duration.ofHours(2));
    }

    @Test
    void aProviderThatNeverEndsEvenAfterCancelDoesNotHoldTheCallerForever() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(DAY).neverEnding();
        List<BatchProgress> ended = new java.util.ArrayList<>();
        Batches batches =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(time)
                        .deadline(Duration.ofMinutes(10))
                        .listener(
                                new BatchListener() {
                                    @Override
                                    public void ended(BatchHandle handle, BatchProgress counts) {
                                        ended.add(counts);
                                    }
                                })
                        .build();

        List<BatchResult> results = batches.run(List.of(item("a", "m"), item("b", "m")));

        assertThat(results)
                .containsExactly(new BatchResult.Cancelled("a"), new BatchResult.Cancelled("b"));
        Duration waited = Duration.between(TestTime.START, time.instant());
        assertThat(waited)
                .isLessThan(Duration.ofHours(1))
                .isGreaterThanOrEqualTo(Duration.ofMinutes(10).plus(Batches.CANCEL_GRACE));
        assertThat(ended).containsExactly(new BatchProgress(true, 0, 0, 0, 0, 0, 2));
    }

    @Test
    void anErrorWhilePollingSurfacesToTheCaller() {
        FakeBatchProvider inner = new FakeBatchProvider("fake").supporting(DAY).endingAfterPolls(2);
        BatchProvider failing =
                new BatchProvider() {
                    @Override
                    public String providerName() {
                        return "fake";
                    }

                    @Override
                    public BatchCapability capability(BatchKind kind, String model) {
                        return DAY;
                    }

                    @Override
                    public String submit(
                            BatchKind kind, String model, List<BatchItem> part, String tag) {
                        return inner.submit(kind, model, part, tag);
                    }

                    @Override
                    public BatchProgress progress(String providerId) {
                        throw new LLMException("provider down", 503);
                    }

                    @Override
                    public java.util.stream.Stream<BatchResult> results(String providerId) {
                        return inner.results(providerId);
                    }

                    @Override
                    public void cancel(String providerId) {
                        inner.cancel(providerId);
                    }
                };
        Batches batches =
                Batches.builder(new FakeClient(failing)).clock(time).sleeper(time).build();
        assertThatThrownBy(() -> batches.run(List.of(item("a", "m"))))
                .isInstanceOf(LLMException.class)
                .hasMessageContaining("provider down");
    }

    @Test
    void anInterruptWhileWaitingIsKeptAndReported() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(DAY).endingAfterPolls(5);
        Batches batches =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(
                                d -> {
                                    throw new InterruptedException("stop");
                                })
                        .build();
        try {
            assertThatThrownBy(() -> batches.run(List.of(item("a", "m"))))
                    .isInstanceOf(LLMException.class)
                    .hasMessageContaining("interrupted")
                    .hasMessageContaining("part-1");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void refusesPollingSettingsThatMakeNoSense() {
        Batches.Builder builder = Batches.builder(new FakeClient(null));
        assertThatThrownBy(() -> builder.pollEvery(Duration.ZERO, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.pollEvery(Duration.ofMinutes(2), Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(builder.pollEvery(Duration.ofMinutes(2), Duration.ofMinutes(2)))
                .isSameAs(builder);
        assertThatThrownBy(() -> builder.deadline(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
