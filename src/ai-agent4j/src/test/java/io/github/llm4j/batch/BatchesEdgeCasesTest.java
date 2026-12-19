package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.agent.rag.embedding.EmbeddingProvider;
import io.github.llm4j.exception.LLMException;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.ratelimit.RateLimitInfo;
import io.github.llm4j.ratelimit.RateLimited;
import io.github.llm4j.telemetry.ErrorCategory;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The less travelled paths of Batches: messages, interrupts and providers that answer badly. */
class BatchesEdgeCasesTest {

    private static final BatchCapability CAPABILITY =
            BatchCapability.of(100, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    private final TestTime time = new TestTime();

    @Test
    void aRefusalNamesTheDefaultModelAndEveryUnsupportedModel() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting("m1", CAPABILITY);
        Batches batches = Batches.builder(new FakeClient(provider)).build();

        assertThatThrownBy(
                        () ->
                                batches.submit(
                                        List.of(item("a", null), item("b", "m2"), item("c", "m1"))))
                .isInstanceOf(BatchNotSupportedException.class)
                .hasMessageContaining("models (the default model), m2");
    }

    @Test
    void aNativeHandleCannotBeReadThroughAClientWithNoBatchApi() {
        BatchHandle handle =
                new BatchHandle(
                        "fake",
                        BatchKind.CHAT,
                        BatchMode.NATIVE,
                        List.of("part-1"),
                        TestTime.START,
                        1,
                        List.of("a"));
        Batches batches = Batches.builder(new FakeClient(null)).build();

        assertThatThrownBy(() -> batches.progress(handle))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("provider fake")
                .hasMessageContaining("a client with no native batch API");
    }

    @Test
    void anInterruptWhileWaitingForAFallbackBatchKeepsTheFlagAndSaysSo() {
        CountDownLatch release = new CountDownLatch(1);
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            awaitQuietly(release);
                            return LLMResponse.builder().content("ok").build();
                        });
        Batches batches = Batches.builder(client).fallback(Batches.Fallback.CONCURRENT).build();
        BatchHandle handle = batches.submit(List.of(item("a", "m")));
        try {
            Thread.currentThread().interrupt();
            assertThatThrownBy(() -> batches.await(handle))
                    .isInstanceOf(LLMException.class)
                    .hasMessageContaining("interrupted");
            assertThat(Thread.interrupted()).isTrue();
        } finally {
            release.countDown();
        }
        assertThat(batches.await(handle)).singleElement().isInstanceOf(BatchResult.Succeeded.class);
    }

    @Test
    void theResultsOfAFallbackBatchStillRunningAreRefused() {
        CountDownLatch release = new CountDownLatch(1);
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            awaitQuietly(release);
                            return LLMResponse.builder().content("ok").build();
                        });
        Batches batches = Batches.builder(client).fallback(Batches.Fallback.CONCURRENT).build();
        BatchHandle handle = batches.submit(List.of(item("a", "m")));
        try {
            assertThatThrownBy(() -> batches.results(handle))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("has not ended");
        } finally {
            release.countDown();
        }
        batches.await(handle);
    }

    @Test
    void anInterruptWhileWaitingOutARateLimitFailsTheItem() {
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            throw new RateLimited(
                                    RateLimitInfo.at(
                                            time.instant().plusSeconds(10),
                                            RateLimitInfo.Scope.REQUESTS,
                                            "fake",
                                            "per minute"),
                                    RateLimited.Reason.PROVIDER_LIMIT);
                        });
        List<BatchResult> results =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(time)
                        .sleeper(
                                d -> {
                                    throw new InterruptedException();
                                })
                        .build()
                        .run(List.of(item("a", "m")));

        assertThat(results.get(0))
                .isInstanceOfSatisfying(
                        BatchResult.Failed.class,
                        f -> {
                            assertThat(f.error().category()).isEqualTo(ErrorCategory.OTHER);
                            assertThat(f.error().message()).isEqualTo("InterruptedException");
                        });
    }

    @Test
    void aFailureWithNoMessageIsDescribedByItsType() {
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            throw new IllegalStateException();
                        });
        List<BatchResult> results =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(List.of(item("a", "m")));

        assertThat(((BatchResult.Failed) results.get(0)).error().message())
                .isEqualTo("IllegalStateException");
    }

    @Test
    void anEmbeddingProviderReturningNothingFailsTheChunk() {
        List<BatchResult> results =
                Batches.builder(embedder(null, 2))
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(List.of(new EmbeddingItem("a", "x")));

        assertThat(((BatchResult.Failed) results.get(0)).error().message())
                .contains("0 vectors for 1 texts");
    }

    @Test
    void anEmbeddingProviderOfUnknownDimensionsHasItsVectorsTakenAsTheyCome() {
        float[] vector = {1f, 2f, 3f};
        List<BatchResult> results =
                Batches.builder(embedder(List.of(vector), 0))
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(List.of(new EmbeddingItem("a", "x")));

        assertThat(results.get(0)).isEqualTo(new BatchResult.Embedded("a", vector));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void pollIntervalsAndDeadlinesMustBePositive(int seconds) {
        Batches.Builder builder = Batches.builder(new FakeClient(null));
        Duration value = Duration.ofSeconds(seconds);
        assertThatThrownBy(() -> builder.pollEvery(value, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.deadline(value))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static EmbeddingProvider embedder(List<float[]> answer, int dimensions) {
        return new EmbeddingProvider() {
            @Override
            public float[] embed(String text) {
                return new float[0];
            }

            @Override
            public List<float[]> embedBatch(List<String> texts) {
                return answer;
            }

            @Override
            public int getDimensions() {
                return dimensions;
            }
        };
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("test call interrupted", e);
        }
    }
}
