package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.budget.Budget;
import io.github.llm4j.budget.BudgetExceeded;
import io.github.llm4j.budget.BudgetSet;
import io.github.llm4j.budget.BudgetedLLMClient;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.privacy.MaskingLLMClient;
import io.github.llm4j.privacy.PIIType;
import io.github.llm4j.privacy.RegexPIIDetector;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * R8, R9: the masking and budget wrappers' batch providers used directly, the way a caller other
 * than {@link Batches} (or a crash between steps) can use them: without a preparation, after an
 * abandoned one, with a preparation the provider refuses, and reading a batch it did not submit.
 */
class BatchWrapperEdgesTest {

    private static final BatchCapability CAPABILITY =
            BatchCapability.of(10, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
    private static final String EMAIL = "alice.secret@example.com";

    private static FakeBatchProvider provider() {
        return new FakeBatchProvider("fake")
                .supporting(CAPABILITY)
                .answering(
                        item ->
                                new BatchResult.Succeeded(
                                        item.id(),
                                        LLMResponse.builder()
                                                .content("ok")
                                                .tokenUsage(100, 50, 150)
                                                .build()));
    }

    private static BatchItem chat(String id) {
        return FakeClient.item(id, "m");
    }

    private static BatchProvider budgeted(FakeBatchProvider provider, Budget budget) {
        return BudgetedLLMClient.builder(new FakeClient(provider))
                .budget(budget)
                .build()
                .batchProvider()
                .orElseThrow();
    }

    private static void assertOneCallStillFits(Budget budget) {
        BudgetSet.of(budget).reserve(1, 10L, null).release();
    }

    // --- budget

    @Test
    void aPartSubmittedWithoutPreparationIsReservedAllOrNothing() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(1).build();
        BatchProvider batches = budgeted(provider, budget);

        assertThatThrownBy(
                        () ->
                                batches.submit(
                                        BatchKind.CHAT, "m", List.of(chat("a"), chat("b")), null))
                .isInstanceOf(BudgetExceeded.class);
        assertThat(provider.submitted()).isEmpty();
        assertOneCallStillFits(budget);
    }

    @Test
    void aPartMixingPreparedAndUnpreparedItemsReservesOnlyTheUnpreparedOnes() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(2).build();
        BatchProvider batches = budgeted(provider, budget);
        BatchItem a = chat("a");
        BatchItem b = chat("b");

        batches.prepare(BatchKind.CHAT, List.of(a));
        String id = batches.submit(BatchKind.CHAT, "m", List.of(a, b), null);
        List<BatchResult> results = batches.results(id).toList();

        assertThat(provider.itemsOf(id)).extracting(BatchItem::id).containsExactly("a", "b");
        assertThat(results).hasSize(2).allMatch(r -> r instanceof BatchResult.Succeeded);
        assertThat(budget.spent().calls()).isEqualTo(2);
    }

    @Test
    void aRefusedSubmitGivesItsReservationsBack() {
        FakeBatchProvider provider = provider().refusingSubmission(1);
        Budget budget = Budget.builder().name("run").calls(1).build();
        BatchProvider batches = budgeted(provider, budget);
        BatchItem a = chat("a");

        batches.prepare(BatchKind.CHAT, List.of(a));
        assertThatThrownBy(() -> batches.submit(BatchKind.CHAT, "m", List.of(a), null));

        assertOneCallStillFits(budget);
    }

    @Test
    void aPreparationTheProviderRefusesGivesItsReservationsBack() {
        FakeBatchProvider provider =
                provider().refusingPreparation(new IllegalStateException("no"));
        Budget budget = Budget.builder().name("run").calls(1).build();

        assertThatThrownBy(
                        () ->
                                budgeted(provider, budget)
                                        .prepare(BatchKind.CHAT, List.of(chat("a"))))
                .hasMessage("no");
        assertOneCallStillFits(budget);
    }

    @Test
    void anAbandonedPreparationIsForgottenAndPassedDown() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(1).build();
        BatchProvider batches = budgeted(provider, budget);
        BatchItem a = chat("a");

        batches.prepare(BatchKind.CHAT, List.of(a)).abandon();
        batches.prepare(BatchKind.CHAT, List.of(chat("b"))); // takes the only call back

        assertThat(provider.abandoned()).isEqualTo(1);
        // a's old reservation is gone, so sending a now needs a call the budget no longer has
        assertThatThrownBy(() -> batches.submit(BatchKind.CHAT, "m", List.of(a), null))
                .isInstanceOf(BudgetExceeded.class);
    }

    @Test
    void embeddingItemsAreNotMetered() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(CAPABILITY);
        Budget budget = Budget.builder().name("run").calls(1).build();
        BatchProvider batches = budgeted(provider, budget);
        List<BatchItem> items = List.of(new EmbeddingItem("e1", "x"), new EmbeddingItem("e2", "y"));

        batches.prepare(BatchKind.EMBEDDING, items);
        String id = batches.submit(BatchKind.EMBEDDING, "m", items, null);

        assertThat(provider.itemsOf(id)).isEqualTo(items);
        assertOneCallStillFits(budget);
    }

    @Test
    void anAnswerForAnIdThisBatchNeverSentPassesThroughAndTheSentItemIsCharged() {
        BatchResult stray =
                new BatchResult.Succeeded("stray", LLMResponse.builder().content("?").build());
        BatchResult mine =
                new BatchResult.Succeeded(
                        "a", LLMResponse.builder().content("ok").tokenUsage(100, 50, 150).build());
        FakeBatchProvider provider = provider().resultsForPart(1, List.of(stray, mine));
        Budget budget = Budget.builder().name("run").calls(5).build();
        BatchProvider batches = budgeted(provider, budget);

        String id = batches.submit(BatchKind.CHAT, "m", List.of(chat("a")), null);
        List<BatchResult> results = batches.results(id).toList();

        assertThat(results.get(0)).isSameAs(stray);
        assertThat(results.get(1).id()).isEqualTo("a");
        assertThat(budget.spent().calls()).isEqualTo(1);
        assertThat(budget.spent().promptTokens()).isEqualTo(100);
    }

    @Test
    void resultsReadTwiceAreReturnedBothTimes() {
        BatchProvider batches = budgeted(provider(), Budget.builder().name("run").calls(5).build());
        String id = batches.submit(BatchKind.CHAT, "m", List.of(chat("a"), chat("b")), null);

        assertThat(batches.results(id).toList()).hasSize(2);
        assertThat(batches.results(id).toList()).hasSize(2);
    }

    @Test
    void afterARestartAFailedItemIsChargedOneCallAndEveryResultIsReturned() {
        BatchResult failed =
                new BatchResult.Failed(
                        "a",
                        new BatchError(
                                io.github.llm4j.telemetry.ErrorCategory.INVALID_ARGUMENTS, "bad"));
        BatchResult ok =
                new BatchResult.Succeeded(
                        "b", LLMResponse.builder().content("ok").tokenUsage(100, 50, 150).build());
        FakeBatchProvider provider = provider().resultsForPart(1, List.of(failed, ok));
        String id =
                provider.submit(
                        BatchKind.CHAT,
                        "m",
                        List.of(chat("a"), chat("b")),
                        null); // submitted before the restart

        Budget budget = Budget.builder().name("run").calls(5).build();
        List<BatchResult> results = budgeted(provider, budget).results(id).toList();

        assertThat(results.get(0)).isSameAs(failed);
        assertThat(results.get(1).id()).isEqualTo("b");
        assertThat(budget.spent().calls()).isEqualTo(2);
        assertThat(budget.spent().promptTokens()).isEqualTo(100);
    }

    @Test
    void afterARestartAnAnswerIsPricedForTheModelThatGaveIt() {
        LLMResponse answer =
                LLMResponse.builder()
                        .content("ok")
                        .model("served")
                        .tokenUsage(1_000_000, 0, 1_000_000)
                        .build();
        FakeBatchProvider provider =
                provider().resultsForPart(1, List.of(new BatchResult.Succeeded("a", answer)));
        String id = provider.submit(BatchKind.CHAT, "m", List.of(chat("a")), null);
        PriceTable prices =
                PriceTable.of(
                        Map.of(
                                "m@batch",
                                        new PriceTable.Price(new BigDecimal("1"), BigDecimal.ZERO),
                                "served@batch",
                                        new PriceTable.Price(
                                                new BigDecimal("3"), BigDecimal.ZERO)));
        Budget budget = Budget.builder().name("run").cost("100").build();

        BudgetedLLMClient.builder(new FakeClient(provider))
                .budget(budget)
                .prices(prices)
                .build()
                .batchProvider()
                .orElseThrow()
                .results(id)
                .toList();

        assertThat(budget.spent().cost()).isEqualByComparingTo("3");
    }

    @Test
    void afterARestartAnAnswerWithoutUsageIsEstimatedFromItsText() {
        LLMResponse answer =
                LLMResponse.builder()
                        .content("a fairly long answer with several words in it")
                        .build();
        FakeBatchProvider provider =
                provider().resultsForPart(1, List.of(new BatchResult.Succeeded("a", answer)));
        String id = provider.submit(BatchKind.CHAT, "m", List.of(chat("a")), null);
        Budget budget = Budget.builder().name("run").calls(5).build();

        budgeted(provider, budget).results(id).toList();

        assertThat(budget.spent().promptTokens()).isZero();
        assertThat(budget.spent().completionTokens()).isPositive();
    }

    @Test
    void aCancelledItemChargesNothingAndGivesItsCallBack() {
        FakeBatchProvider provider =
                provider().resultsForPart(1, List.of(new BatchResult.Cancelled("a")));
        Budget budget = Budget.builder().name("run").calls(1).build();
        BatchProvider batches = budgeted(provider, budget);

        batches.results(batches.submit(BatchKind.CHAT, "m", List.of(chat("a")), null)).toList();

        assertThat(budget.spent().calls()).isZero();
        assertOneCallStillFits(budget);
    }

    // --- forwarding

    @Test
    void aForwardingProviderPassesThePreparationThroughAndAFailingAbandonIsKeptWithTheRefusal() {
        FakeBatchProvider fake = provider().refusingSubmission(2);
        IllegalStateException abandonFailed = new IllegalStateException("abandon failed");
        BatchProvider bottom =
                new ForwardingBatchProvider(fake) {
                    @Override
                    public Prepared prepare(BatchKind kind, List<BatchItem> items) {
                        super.prepare(kind, items);
                        return () -> {
                            throw abandonFailed;
                        };
                    }
                };
        BatchProvider forwarding = new ForwardingBatchProvider(bottom) {};
        BatchCapability twoPerPart =
                BatchCapability.of(2, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
        fake.supporting(twoPerPart);

        assertThat(forwarding.prepare(BatchKind.CHAT, List.of(chat("x")))).isNotNull();
        assertThatThrownBy(
                        () ->
                                Batches.builder(new FakeClient(forwarding))
                                        .build()
                                        .submit(List.of(chat("a"), chat("b"), chat("c"))))
                .isInstanceOf(BatchSubmissionException.class)
                .satisfies(e -> assertThat(e.getSuppressed()).contains(abandonFailed));
        assertThat(fake.prepared()).hasSize(2);
    }

    // --- masking

    private static ChatItem withEmail(String id) {
        return new ChatItem(
                id, LLMRequest.builder().model("m").addUserMessage("Write to " + EMAIL).build());
    }

    @Test
    void theProviderSizesTheMaskedItem() {
        BatchProvider masked =
                new MaskingLLMClient(new FakeClient(provider())).batchProvider().orElseThrow();
        ChatItem item = withEmail("a");

        long size = masked.sizeOf(item);

        assertThat(size).isPositive().isLessThan(Sizes.estimate(item));
    }

    @Test
    void anAbandonedMaskedPreparationIsForgottenAndPassedDown() {
        FakeBatchProvider provider = provider();
        List<Map<PIIType, Integer>> reports = new ArrayList<>();
        BatchProvider masked =
                new MaskingLLMClient(
                                new FakeClient(provider),
                                new RegexPIIDetector(),
                                MaskingLLMClient.PERSONAL,
                                reports::add)
                        .batchProvider()
                        .orElseThrow();
        ChatItem item = withEmail("a");

        BatchProvider.Prepared prepared = masked.prepare(BatchKind.CHAT, List.of(item));
        prepared.abandon();
        masked.submit(BatchKind.CHAT, "m", List.of(item), null); // masked afresh, so reported again

        assertThat(provider.abandoned()).isEqualTo(1);
        assertThat(reports).hasSize(2);
    }

    @Test
    void aMaskedPreparationTheProviderRefusesIsForgotten() {
        FakeBatchProvider provider =
                provider().refusingPreparation(new IllegalStateException("no"));
        List<Map<PIIType, Integer>> reports = new ArrayList<>();
        BatchProvider masked =
                new MaskingLLMClient(
                                new FakeClient(provider),
                                new RegexPIIDetector(),
                                MaskingLLMClient.PERSONAL,
                                reports::add)
                        .batchProvider()
                        .orElseThrow();
        ChatItem item = withEmail("a");

        assertThatThrownBy(() -> masked.prepare(BatchKind.CHAT, List.of(item))).hasMessage("no");
        masked.submit(BatchKind.CHAT, "m", List.of(item), null);

        assertThat(reports).hasSize(2);
    }

    @Test
    void aPreparedMaskedItemIsSentAsPreparedWithoutMaskingItAgain() {
        FakeBatchProvider provider = provider();
        List<Map<PIIType, Integer>> reports = new ArrayList<>();
        BatchProvider masked =
                new MaskingLLMClient(
                                new FakeClient(provider),
                                new RegexPIIDetector(),
                                MaskingLLMClient.PERSONAL,
                                reports::add)
                        .batchProvider()
                        .orElseThrow();
        ChatItem item = withEmail("a");

        masked.prepare(BatchKind.CHAT, List.of(item));
        String id = masked.submit(BatchKind.CHAT, "m", List.of(item), null);

        assertThat(reports).hasSize(1);
        assertThat(
                        ((ChatItem) provider.itemsOf(id).get(0))
                                .request()
                                .getMessages()
                                .get(0)
                                .getContent())
                .doesNotContain(EMAIL);
    }
}
