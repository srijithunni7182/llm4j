package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.exception.RateLimitException;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.ratelimit.RateLimitInfo;
import io.github.llm4j.ratelimit.RateLimited;
import io.github.llm4j.telemetry.ErrorCategory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * R5: off the native route the default refuses, and the opt-in fallback is bounded and reported.
 */
class BatchesFallbackTest {

    private final TestTime time = new TestTime();

    @Test
    void byDefaultAClientWithoutABatchApiIsRefusedAndNothingIsSent() {
        FakeClient client = new FakeClient(null);
        Batches batches = Batches.builder(client).clock(time).sleeper(time).build();
        assertThatThrownBy(() -> batches.submit(List.of(item("a", "gpt-x"))))
                .isInstanceOf(BatchNotSupportedException.class)
                .hasMessageContaining("gpt-x")
                .hasMessageContaining("no native batch API")
                .hasMessageContaining("fallback(Batches.Fallback.CONCURRENT)");
        assertThat(client.calls).isEmpty();
    }

    @Test
    void theRefusalNamesTheProviderWhenThereIsOne() {
        Batches batches = Batches.builder(new FakeClient(new FakeBatchProvider("acme"))).build();
        assertThatThrownBy(() -> batches.submit(List.of(item("a", "m"))))
                .isInstanceOf(BatchNotSupportedException.class)
                .hasMessageContaining("acme")
                .hasMessageContaining("m");
    }

    @Test
    void theOptInFallbackRunsEveryItemAsAnOrdinaryCallThroughTheSameClient() {
        FakeClient client = new FakeClient(null);
        List<String> reasons = new ArrayList<>();
        Batches batches =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .listener(
                                new BatchListener() {
                                    @Override
                                    public void fallback(String reason) {
                                        reasons.add(reason);
                                    }
                                })
                        .build();

        List<BatchResult> results = batches.run(List.of(item("a", "m"), item("b", "m")));

        assertThat(client.calls).hasSize(2);
        assertThat(results).extracting(BatchResult::id).containsExactly("a", "b");
        assertThat(((BatchResult.Succeeded) results.get(0)).response().getContent())
                .isEqualTo("call text a");
        assertThat(reasons)
                .singleElement()
                .asString()
                .contains("no native batch API")
                .contains("m");
    }

    @Test
    void theFallbackHandleSaysConcurrentAndCannotBeResumedElsewhere() {
        Batches batches =
                Batches.builder(new FakeClient(null)).fallback(Batches.Fallback.CONCURRENT).build();
        BatchHandle handle = batches.submit(List.of(item("a", "m")));
        assertThat(handle.mode()).isEqualTo(BatchMode.CONCURRENT);
        assertThat(handle.provider()).isEqualTo("concurrent");

        Batches elsewhere =
                Batches.builder(new FakeClient(null)).fallback(Batches.Fallback.CONCURRENT).build();
        BatchHandle parsed = BatchHandle.parse(handle.token()).withItemIds(List.of("a"));
        assertThatThrownBy(() -> elsewhere.progress(parsed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot be resumed");
        assertThatThrownBy(() -> elsewhere.results(parsed))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> elsewhere.cancel(parsed))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void neverMoreThanTheConcurrencyLimitIsInFlight() throws Exception {
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CountDownLatch twoStarted = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            most.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
                            twoStarted.countDown();
                            try {
                                release.await(10, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            inFlight.decrementAndGet();
                            return LLMResponse.builder().content("ok").build();
                        });
        Batches batches =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .concurrency(2)
                        .build();

        BatchHandle handle =
                batches.submit(
                        List.of(
                                item("a", "m"),
                                item("b", "m"),
                                item("c", "m"),
                                item("d", "m"),
                                item("e", "m")));
        assertThat(twoStarted.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(batches.progress(handle).ended()).isFalse();
        release.countDown();
        List<BatchResult> results = batches.await(handle);

        assertThat(results).hasSize(5).allMatch(r -> r instanceof BatchResult.Succeeded);
        assertThat(most.get()).isEqualTo(2);
        assertThat(batches.progress(handle).ended()).isTrue();
        assertThat(batches.progress(handle).succeeded()).isEqualTo(5);
    }

    @Test
    void aFailedCallIsAFailedItemWithItsCategory() {
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            if (FakeClient.text(r).endsWith("b"))
                                throw new RateLimitException("slow down");
                            return LLMResponse.builder().content("ok").build();
                        });
        List<BatchResult> results =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(List.of(item("a", "m"), item("b", "m")));
        assertThat(results.get(1))
                .isInstanceOfSatisfying(
                        BatchResult.Failed.class,
                        f -> {
                            assertThat(f.error().category()).isEqualTo(ErrorCategory.RATE_LIMITED);
                            assertThat(f.error().message()).contains("slow down");
                        });
    }

    @Test
    void aRateLimitWaitIsHonouredThroughTheSleeperThenTheCallIsMadeAgain() {
        AtomicInteger calls = new AtomicInteger();
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            if (calls.incrementAndGet() == 1) {
                                throw new RateLimited(
                                        RateLimitInfo.at(
                                                time.instant().plusSeconds(10),
                                                RateLimitInfo.Scope.REQUESTS,
                                                "fake",
                                                "per minute"),
                                        RateLimited.Reason.PROVIDER_LIMIT);
                            }
                            return LLMResponse.builder().content("ok").build();
                        });
        List<BatchResult> results =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .run(List.of(item("a", "m")));
        assertThat(results.get(0)).isInstanceOf(BatchResult.Succeeded.class);
        assertThat(time.sleeps()).containsExactly(Duration.ofSeconds(10));
    }

    @Test
    void aRateLimitOfExactlyTheLongestWaitIsWaitedOut() {
        AtomicInteger calls = new AtomicInteger();
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            if (calls.incrementAndGet() == 1) {
                                throw new RateLimited(
                                        RateLimitInfo.at(
                                                time.instant()
                                                        .plus(Batches.LONGEST_RATE_LIMIT_WAIT),
                                                RateLimitInfo.Scope.REQUESTS,
                                                "fake",
                                                "per minute"),
                                        RateLimited.Reason.PROVIDER_LIMIT);
                            }
                            return LLMResponse.builder().content("ok").build();
                        });
        List<BatchResult> results =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .run(List.of(item("a", "m")));
        assertThat(results.get(0)).isInstanceOf(BatchResult.Succeeded.class);
        assertThat(time.sleeps()).containsExactly(Batches.LONGEST_RATE_LIMIT_WAIT);
    }

    @Test
    void aRateLimitTooFarAwayOrRepeatedTooOftenFailsTheItem() {
        FakeClient far =
                new FakeClient(
                        null,
                        r -> {
                            throw new RateLimited(
                                    RateLimitInfo.at(
                                            time.instant().plus(Duration.ofHours(3)),
                                            RateLimitInfo.Scope.TOKENS,
                                            "fake",
                                            "daily"),
                                    RateLimited.Reason.PROVIDER_LIMIT);
                        });
        List<BatchResult> results =
                Batches.builder(far)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .run(List.of(item("a", "m")));
        assertThat(results.get(0))
                .isInstanceOfSatisfying(
                        BatchResult.Failed.class,
                        f ->
                                assertThat(f.error().category())
                                        .isEqualTo(ErrorCategory.RATE_LIMITED));
        assertThat(time.sleeps()).isEmpty();

        TestTime again = new TestTime();
        FakeClient always =
                new FakeClient(
                        null,
                        r -> {
                            throw new RateLimited(
                                    RateLimitInfo.at(
                                            again.instant().plusSeconds(1),
                                            RateLimitInfo.Scope.REQUESTS,
                                            "fake",
                                            "per second"),
                                    RateLimited.Reason.PROVIDER_LIMIT);
                        });
        List<BatchResult> repeated =
                Batches.builder(always)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(again)
                        .sleeper(again)
                        .build()
                        .run(List.of(item("a", "m")));
        assertThat(repeated.get(0)).isInstanceOf(BatchResult.Failed.class);
        assertThat(again.sleeps()).hasSize(3);
    }

    @Test
    void cancellingAFallbackBatchStopsItemsThatHaveNotStarted() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            firstStarted.countDown();
                            try {
                                release.await(10, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            return LLMResponse.builder().content("ok").build();
                        });
        Batches batches =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .concurrency(1)
                        .build();
        BatchHandle handle =
                batches.submit(List.of(item("a", "m"), item("b", "m"), item("c", "m")));
        assertThat(firstStarted.await(10, TimeUnit.SECONDS)).isTrue();
        batches.cancel(handle);
        release.countDown();
        List<BatchResult> results = batches.await(handle);
        assertThat(results.get(0)).isInstanceOf(BatchResult.Succeeded.class);
        assertThat(results.subList(1, 3))
                .containsExactly(new BatchResult.Cancelled("b"), new BatchResult.Cancelled("c"));
        assertThat(client.calls).hasSize(1);
    }

    @Test
    void refusesAConcurrencyOutsideOneToSixtyFour() {
        Batches.Builder builder = Batches.builder(new FakeClient(null));
        assertThatThrownBy(() -> builder.concurrency(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.concurrency(65))
                .isInstanceOf(IllegalArgumentException.class);
        builder.concurrency(64);
        builder.concurrency(1);
    }

    @Test
    void aFallbackBatchIsNeverMixedWithTheNativeRoute() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(
                                "m1",
                                BatchCapability.of(
                                        10,
                                        10_000,
                                        Duration.ofHours(1),
                                        java.time.LocalDate.of(2026, 12, 19)));
        FakeClient client = new FakeClient(provider);
        List<BatchResult> results =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .run(List.of(item("a", "m1"), item("b", "m2")));
        assertThat(provider.submitted()).as("one model cannot batch, so none does").isEmpty();
        assertThat(client.calls).hasSize(2);
        assertThat(results).hasSize(2);
    }

    @Test
    void aCancelledFallbackStopsRetryingAnItemThatWasWaitingOutARateLimit() {
        AtomicInteger calls = new AtomicInteger();
        FakeClient client =
                new FakeClient(
                        null,
                        r -> {
                            calls.incrementAndGet();
                            throw new RateLimited(
                                    RateLimitInfo.at(
                                            time.instant().plusSeconds(10),
                                            RateLimitInfo.Scope.REQUESTS,
                                            "fake",
                                            "per minute"),
                                    RateLimited.Reason.PROVIDER_LIMIT);
                        });
        java.util.concurrent.atomic.AtomicReference<Batches> self =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<BatchHandle> handle =
                new java.util.concurrent.atomic.AtomicReference<>();
        CountDownLatch waiting = new CountDownLatch(1);
        io.github.llm4j.ratelimit.Sleeper cancelWhileSleeping =
                d -> {
                    waiting.countDown();
                    while (handle.get() == null) Thread.onSpinWait();
                    self.get().cancel(handle.get());
                };
        Batches batches =
                Batches.builder(client)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(time)
                        .sleeper(cancelWhileSleeping)
                        .build();
        self.set(batches);

        handle.set(batches.submit(List.of(item("a", "m"))));
        List<BatchResult> results = batches.await(handle.get());

        assertThat(results.get(0)).isInstanceOf(BatchResult.Cancelled.class);
        assertThat(calls).hasValue(1); // it did not call again after the cancel
    }
}
