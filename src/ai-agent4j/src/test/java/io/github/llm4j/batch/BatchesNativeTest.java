package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.model.LLMResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** R1 to R3 and R5 on the native route: what is sent, how it is split, and what comes back. */
class BatchesNativeTest {

    private static final LocalDate READ = LocalDate.of(2026, 12, 19);
    private static final BatchCapability ROOMY =
            BatchCapability.of(1000, 10_000_000, Duration.ofHours(24), READ);

    private final TestTime time = new TestTime();

    private Batches batchesOn(FakeBatchProvider provider) {
        return Batches.builder(new FakeClient(provider)).clock(time).sleeper(time).build();
    }

    @Test
    void sendsEveryItemOnceAndReturnsOneResultPerItemInItemOrder() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);
        FakeClient client = new FakeClient(provider);
        Batches batches = Batches.builder(client).clock(time).sleeper(time).build();

        List<BatchResult> results =
                batches.run(List.of(item("a", "m"), item("b", "m"), item("c", "m")));

        assertThat(provider.submitted()).hasSize(1);
        assertThat(provider.submitted().get(0).itemIds()).containsExactly("a", "b", "c");
        assertThat(results).extracting(BatchResult::id).containsExactly("a", "b", "c");
        assertThat(results).allMatch(r -> r instanceof BatchResult.Succeeded);
        assertThat(client.calls).as("the native route makes no ordinary calls").isEmpty();
    }

    @Test
    void refusesAnEmptyListADuplicateIdAndAMixOfKinds() {
        Batches batches = batchesOn(new FakeBatchProvider("fake").supporting(ROOMY));
        assertThatThrownBy(() -> batches.submit(List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one item");
        assertThatThrownBy(() -> batches.submit(List.of(item("a", "m"), item("a", "m"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate id 'a'");
        assertThatThrownBy(
                        () ->
                                batches.submit(
                                        List.of(item("a", "m"), new EmbeddingItem("b", "text"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("embedding item 'b'");
    }

    @Test
    void resultsMayArriveInAnyOrderAndAreMatchedById() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .resultsForPart(1, List.of(succeeded("c"), succeeded("a"), succeeded("b")));
        List<BatchResult> results =
                batchesOn(provider).run(List.of(item("a", "m"), item("b", "m"), item("c", "m")));
        assertThat(results).extracting(BatchResult::id).containsExactly("a", "b", "c");
    }

    @Test
    void anItemTheProviderNeverAnsweredIsExpired() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .resultsForPart(1, List.of(succeeded("b")));
        List<BatchResult> results =
                batchesOn(provider).run(List.of(item("a", "m"), item("b", "m")));
        assertThat(results.get(0)).isEqualTo(new BatchResult.Expired("a"));
        assertThat(results.get(1)).isInstanceOf(BatchResult.Succeeded.class);
    }

    @Test
    void aResultForAnIdThatWasNeverSentFailsLoudly() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .resultsForPart(1, List.of(succeeded("a"), succeeded("zz")));
        assertThatThrownBy(() -> batchesOn(provider).run(List.of(item("a", "m"))))
                .isInstanceOf(BatchProtocolException.class)
                .hasMessageContaining("'zz'")
                .hasMessageContaining("fake");
    }

    @Test
    void twoResultsForOneIdFailLoudly() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .resultsForPart(1, List.of(succeeded("a"), succeeded("a")));
        assertThatThrownBy(() -> batchesOn(provider).run(List.of(item("a", "m"))))
                .isInstanceOf(BatchProtocolException.class)
                .hasMessageContaining("two results for 'a'");
    }

    @Test
    void anUnknownModelIsNotBatchedNatively() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting("known", ROOMY);
        Batches batches = batchesOn(provider);
        assertThatThrownBy(() -> batches.submit(List.of(item("a", "unrecorded"))))
                .isInstanceOf(BatchNotSupportedException.class)
                .hasMessageContaining("unrecorded");
        assertThat(provider.submitted()).isEmpty();
    }

    @Test
    void aListOverTheItemLimitIsSplitIntoPartsThatFit() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(2, 10_000_000, Duration.ofHours(24), READ));
        BatchHandle handle =
                batchesOn(provider).submit(List.of(item("a", "m"), item("b", "m"), item("c", "m")));
        assertThat(provider.submitted())
                .extracting(FakeBatchProvider.Part::itemIds)
                .containsExactly(List.of("a", "b"), List.of("c"));
        assertThat(handle.providerIds()).containsExactly("part-1", "part-2");
        assertThat(handle.itemIds()).containsExactly("a", "b", "c");
        assertThat(handle.itemCount()).isEqualTo(3);
        assertThat(handle.mode()).isEqualTo(BatchMode.NATIVE);
        assertThat(handle.kind()).isEqualTo(BatchKind.CHAT);
        assertThat(handle.provider()).isEqualTo("fake");
        assertThat(handle.submittedAt()).isEqualTo(TestTime.START);
    }

    @Test
    void aListOverTheByteLimitIsSplitIntoPartsThatFit() {
        BatchProvider sized =
                new SizedProvider(
                        new FakeBatchProvider("fake")
                                .supporting(
                                        BatchCapability.of(1000, 250, Duration.ofHours(24), READ)),
                        100);
        Batches batches = Batches.builder(new FakeClient(sized)).clock(time).sleeper(time).build();
        BatchHandle handle =
                batches.submit(List.of(item("a", "m"), item("b", "m"), item("c", "m")));
        assertThat(handle.providerIds()).hasSize(2);
    }

    @Test
    void itemsThatExactlyFillTheLimitsGoInOnePart() {
        FakeBatchProvider inner =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(3, 300, Duration.ofHours(24), READ));
        Batches batches =
                Batches.builder(new FakeClient(new SizedProvider(inner, 100)))
                        .clock(time)
                        .sleeper(time)
                        .build();
        batches.submit(List.of(item("a", "m"), item("b", "m"), item("c", "m")));
        assertThat(inner.submitted())
                .singleElement()
                .satisfies(p -> assertThat(p.itemIds()).containsExactly("a", "b", "c"));
    }

    @Test
    void anItemExactlyAsLargeAsAWholeBatchIsAccepted() {
        FakeBatchProvider inner =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(10, 100, Duration.ofHours(24), READ));
        Batches batches =
                Batches.builder(new FakeClient(new SizedProvider(inner, 100)))
                        .clock(time)
                        .sleeper(time)
                        .build();
        batches.submit(List.of(item("a", "m"), item("b", "m")));
        assertThat(inner.submitted()).hasSize(2);
    }

    @Test
    void anItemLargerThanAWholeBatchIsRefusedBeforeAnythingIsSent() {
        FakeBatchProvider inner =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(1000, 50, Duration.ofHours(24), READ));
        Batches batches =
                Batches.builder(new FakeClient(new SizedProvider(inner, 100)))
                        .clock(time)
                        .sleeper(time)
                        .build();
        assertThatThrownBy(() -> batches.submit(List.of(item("a", "m"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'a'")
                .hasMessageContaining("50 bytes");
        assertThat(inner.submitted()).isEmpty();
    }

    @Test
    void aProviderCheckThatRefusesAnItemStopsTheBatchBeforeAnythingIsSent() {
        FakeBatchProvider inner =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(1, 10_000, Duration.ofHours(24), READ));
        BatchProvider checking =
                new SizedProvider(inner, 1) {
                    @Override
                    public void check(BatchItem item) {
                        if (item.id().equals("c"))
                            throw new IllegalArgumentException(
                                    "item 'c' asks for something this provider cannot batch");
                    }
                };
        Batches batches =
                Batches.builder(new FakeClient(checking)).clock(time).sleeper(time).build();
        assertThatThrownBy(
                        () ->
                                batches.submit(
                                        List.of(item("a", "m"), item("b", "m"), item("c", "m"))))
                .hasMessageContaining("'c'");
        assertThat(inner.submitted()).as("checked before the first part").isEmpty();
    }

    @Test
    void aRefusedLaterPartCancelsTheAcceptedOnesAndThrows() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(1, 10_000_000, Duration.ofHours(24), READ))
                        .refusingSubmission(3);
        assertThatThrownBy(
                        () ->
                                batchesOn(provider)
                                        .submit(
                                                List.of(
                                                        item("a", "m"),
                                                        item("b", "m"),
                                                        item("c", "m"))))
                .isInstanceOf(BatchSubmissionException.class)
                .hasMessageContaining("part 3 of 3")
                .hasMessageContaining("cancelled the 2 accepted")
                .hasRootCauseMessage("queue full");
        assertThat(provider.cancelled()).containsExactly("part-1", "part-2");
    }

    @Test
    void aCancelThatFailsWhileUndoingIsKeptOnTheException() {
        FakeBatchProvider inner =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(1, 10_000_000, Duration.ofHours(24), READ))
                        .refusingSubmission(2);
        BatchProvider failingCancel =
                new SizedProvider(inner, 1) {
                    @Override
                    public void cancel(String providerId) {
                        throw new IllegalStateException("cancel failed for " + providerId);
                    }
                };
        Batches batches =
                Batches.builder(new FakeClient(failingCancel)).clock(time).sleeper(time).build();
        assertThatThrownBy(() -> batches.submit(List.of(item("a", "m"), item("b", "m"))))
                .isInstanceOf(BatchSubmissionException.class)
                .satisfies(
                        e ->
                                assertThat(e.getSuppressed())
                                        .extracting(Throwable::getMessage)
                                        .containsExactly("cancel failed for part-1"));
    }

    @Test
    void itemsForTwoModelsBecomeOneNativeBatchPerModelUnderOneHandle() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);
        Batches batches = batchesOn(provider);
        BatchHandle handle =
                batches.submit(List.of(item("a", "m1"), item("b", "m2"), item("c", "m1")));
        assertThat(provider.submitted())
                .extracting(FakeBatchProvider.Part::model)
                .containsExactly("m1", "m2");
        assertThat(provider.submitted())
                .extracting(FakeBatchProvider.Part::itemIds)
                .containsExactly(List.of("a", "c"), List.of("b"));
        assertThat(handle.providerIds()).hasSize(2);
        assertThat(batches.results(handle))
                .extracting(BatchResult::id)
                .containsExactly("a", "b", "c");
    }

    @Test
    void oneUnsupportedModelSendsTheWholeBatchOffTheNativeRoute() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting("m1", ROOMY);
        Batches batches = batchesOn(provider);
        assertThatThrownBy(() -> batches.submit(List.of(item("a", "m1"), item("b", "m2"))))
                .isInstanceOf(BatchNotSupportedException.class)
                .hasMessageContaining("m2")
                .hasMessageNotContaining("m1,");
        assertThat(provider.submitted()).isEmpty();
    }

    @Test
    void resultsBeforeTheBatchHasEndedAreRefused() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(ROOMY).endingAfterPolls(3);
        Batches batches = batchesOn(provider);
        BatchHandle handle = batches.submit(List.of(item("a", "m")));
        assertThatThrownBy(() -> batches.results(handle))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has not ended");
    }

    @Test
    void progressAddsUpEveryPart() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(1, 10_000_000, Duration.ofHours(24), READ))
                        .endingAfterPolls(1);
        Batches batches = batchesOn(provider);
        BatchHandle handle = batches.submit(List.of(item("a", "m"), item("b", "m")));
        BatchProgress first = batches.progress(handle);
        assertThat(first.ended()).isFalse();
        assertThat(first.queued()).isEqualTo(2);
        BatchProgress second = batches.progress(handle);
        assertThat(second.ended()).isTrue();
        assertThat(second.succeeded()).isEqualTo(2);
    }

    @Test
    void cancelReachesEveryPartAndUnansweredItemsComeBackCancelled() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(BatchCapability.of(1, 10_000_000, Duration.ofHours(24), READ))
                        .runningUntilCancelled()
                        .resultsForPart(1, List.of(succeeded("a")))
                        .resultsForPart(2, List.of());
        Batches batches = batchesOn(provider);
        BatchHandle handle = batches.submit(List.of(item("a", "m"), item("b", "m")));
        batches.cancel(handle);
        assertThat(provider.cancelled()).containsExactly("part-1", "part-2");
        assertThat(batches.results(handle))
                .containsExactly(succeeded("a"), new BatchResult.Cancelled("b"));
    }

    @Test
    void failedItemsKeepTheProvidersCategory() {
        BatchResult.Failed failed =
                new BatchResult.Failed(
                        "a",
                        new BatchError(
                                io.github.llm4j.telemetry.ErrorCategory.CONTENT_BLOCKED,
                                "refused"));
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(ROOMY).resultsForPart(1, List.of(failed));
        assertThat(batchesOn(provider).run(List.of(item("a", "m")))).containsExactly(failed);
    }

    private static BatchResult succeeded(String id) {
        return new BatchResult.Succeeded(id, LLMResponse.builder().content("answer " + id).build());
    }

    /** Wraps a provider and gives every item a fixed size, for the byte-limit tests. */
    private static class SizedProvider implements BatchProvider {
        private final BatchProvider inner;
        private final long size;
        final List<String> checked = new ArrayList<>();

        SizedProvider(BatchProvider inner, long size) {
            this.inner = inner;
            this.size = size;
        }

        @Override
        public String providerName() {
            return inner.providerName();
        }

        @Override
        public BatchCapability capability(BatchKind kind, String model) {
            return inner.capability(kind, model);
        }

        @Override
        public long sizeOf(BatchItem item) {
            return size;
        }

        @Override
        public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
            return inner.submit(kind, model, part, tag);
        }

        @Override
        public BatchProgress progress(String providerId) {
            return inner.progress(providerId);
        }

        @Override
        public java.util.stream.Stream<BatchResult> results(String providerId) {
            return inner.results(providerId);
        }

        @Override
        public void cancel(String providerId) {
            inner.cancel(providerId);
        }
    }
}
