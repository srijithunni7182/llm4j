package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.budget.Budget;
import io.github.llm4j.budget.BudgetExceeded;
import io.github.llm4j.budget.BudgetSet;
import io.github.llm4j.budget.BudgetedLLMClient;
import io.github.llm4j.budget.Charge;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.privacy.MaskingLLMClient;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** R9, B3: a budget reserves a whole batch or none of it, and charges each item as it is read. */
class BudgetedBatchTest {

    private static final BatchCapability TWO_PER_PART =
            BatchCapability.of(2, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
    private static final PriceTable.Price STANDARD =
            new PriceTable.Price(new BigDecimal("10"), new BigDecimal("20"));
    private static final PriceTable.Price BATCH =
            new PriceTable.Price(new BigDecimal("5"), new BigDecimal("10"));

    private final TestTime time = new TestTime();

    /** A provider that reports 1000 prompt and 500 completion tokens for every item. */
    private static FakeBatchProvider provider() {
        return new FakeBatchProvider("fake")
                .supporting(TWO_PER_PART)
                .answering(
                        item ->
                                new BatchResult.Succeeded(
                                        item.id(),
                                        LLMResponse.builder()
                                                .content("answer " + item.id())
                                                .tokenUsage(1000, 500, 1500)
                                                .build()));
    }

    private static List<BatchItem> items(int n) {
        List<BatchItem> items = new ArrayList<>();
        for (int i = 0; i < n; i++) items.add(FakeClient.item("i" + i, "m"));
        return items;
    }

    private BudgetedLLMClient budgeted(BatchProvider provider, Budget budget, PriceTable prices) {
        BudgetedLLMClient.Builder b =
                BudgetedLLMClient.builder(new FakeClient(provider)).budget(budget);
        if (prices != null) b.prices(prices);
        return b.build();
    }

    private Batches batches(io.github.llm4j.LLMClient client) {
        return Batches.builder(client).clock(time).sleeper(time).build();
    }

    @Test
    void aBatchThatDoesNotFitIsRefusedWholeAndNothingIsSent() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(2).build();

        assertThatThrownBy(() -> batches(budgeted(provider, budget, null)).submit(items(3)))
                .isInstanceOf(BudgetExceeded.class);

        assertThat(provider.submitted()).isEmpty();
        assertThat(budget.spent().calls()).isZero();
        BudgetSet.of(budget).reserve(1, 10L, null).release(); // the two held calls were given back
        BudgetSet.of(budget).reserve(1, 10L, null).release();
    }

    @Test
    void aFittingBatchHoldsEveryItemUntilItsResultsAreRead() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(3).build();
        Batches batches = batches(budgeted(provider, budget, null));

        BatchHandle handle = batches.submit(items(3));
        assertThatThrownBy(() -> BudgetSet.of(budget).reserve(1, 10L, null))
                .isInstanceOf(BudgetExceeded.class);

        batches.await(handle);
        assertThat(budget.spent().calls()).isEqualTo(3);
        assertThat(budget.spent().promptTokens()).isEqualTo(3000);
        assertThat(budget.spent().completionTokens()).isEqualTo(1500);
        assertThat(budget.spent().estimated()).isFalse();
    }

    @Test
    void eachItemIsChargedAtTheBatchPriceAndCarriesItsCost() {
        PriceTable prices =
                PriceTable.of(Map.of("m", STANDARD, "m" + PriceTable.BATCH_SUFFIX, BATCH));
        Budget budget = Budget.builder().name("run").cost("10").build();

        List<BatchResult> results = batches(budgeted(provider(), budget, prices)).run(items(2));

        // 1000 prompt tokens at 5 and 500 completion tokens at 10 per million, twice
        assertThat(budget.spent().cost()).isEqualByComparingTo("0.02");
        assertThat(
                        (BigDecimal)
                                ((BatchResult.Succeeded) results.get(0))
                                        .response()
                                        .getMetadata()
                                        .get(BudgetedLLMClient.COST))
                .isEqualByComparingTo("0.01");
    }

    @Test
    void withoutABatchPriceTheStandardRateIsUsed() {
        PriceTable prices = PriceTable.of(Map.of("m", STANDARD));
        Budget budget = Budget.builder().name("run").cost("10").build();

        batches(budgeted(provider(), budget, prices)).run(items(1));

        assertThat(budget.spent().cost()).isEqualByComparingTo("0.02");
    }

    @Test
    void aCostBudgetWithNoPriceForTheModelRefusesTheBatch() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").cost("10").build();
        assertThatThrownBy(
                        () ->
                                batches(budgeted(provider, budget, PriceTable.of(Map.of())))
                                        .submit(items(1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'m'");
        assertThat(provider.submitted()).isEmpty();
    }

    @Test
    void expiredAndCancelledItemsChargeNothingAndAFailedItemChargesAsAFailedCall() {
        FakeBatchProvider provider =
                provider()
                        .resultsForPart(
                                1,
                                List.of(
                                        new BatchResult.Succeeded(
                                                "i0",
                                                LLMResponse.builder()
                                                        .content("x")
                                                        .tokenUsage(1000, 500, 1500)
                                                        .build()),
                                        new BatchResult.Failed(
                                                "i1",
                                                new BatchError(
                                                        io.github.llm4j.telemetry.ErrorCategory
                                                                .SERVER_ERROR,
                                                        "no"))))
                        .resultsForPart(2, List.of(new BatchResult.Cancelled("i2")));
        Budget budget = Budget.builder().name("run").calls(10).build();

        List<BatchResult> results = batches(budgeted(provider, budget, null)).run(items(4));

        assertThat(results)
                .extracting(r -> r.getClass().getSimpleName())
                .containsExactly("Succeeded", "Failed", "Cancelled", "Expired");
        assertThat(budget.spent().calls()).isEqualTo(2);
        assertThat(budget.spent().completionTokens()).isEqualTo(500);
        assertThat(budget.spent().promptTokens())
                .isGreaterThan(1000); // the failed item's prompt, estimated
        assertThat(budget.spent().estimated()).isTrue();
        for (int i = 0; i < 8; i++)
            BudgetSet.of(budget).reserve(1, 10L, null); // nothing still held
    }

    @Test
    void aPartRefusedAfterReservationGivesEveryReservationBack() {
        FakeBatchProvider provider = provider().refusingSubmission(2);
        Budget budget = Budget.builder().name("run").calls(3).build();

        assertThatThrownBy(() -> batches(budgeted(provider, budget, null)).submit(items(3)))
                .isInstanceOf(BatchSubmissionException.class);

        assertThat(budget.spent().calls()).isZero();
        for (int i = 0; i < 3; i++) BudgetSet.of(budget).reserve(1, 10L, null);
    }

    @Test
    void aBatchReadAfterARestartIsChargedWhatTheProviderReports() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(10).build();
        String token = batches(budgeted(provider, budget, null)).submit(items(2)).token();

        Budget afterRestart = Budget.builder().name("run").calls(10).build();
        List<Charge> charges = new ArrayList<>();
        BudgetedLLMClient fresh = budgeted(provider, afterRestart, null);
        fresh.addChargeListener((model, charge) -> charges.add(charge));
        batches(fresh).results(BatchHandle.parse(token).withItemIds(List.of("i0", "i1")));

        assertThat(afterRestart.spent().calls()).isEqualTo(2);
        assertThat(afterRestart.spent().promptTokens()).isEqualTo(2000);
        assertThat(charges).hasSize(2);
    }

    @Test
    void readingTheResultsTwiceChargesOnce() {
        Budget budget = Budget.builder().name("run").calls(10).build();
        Batches batches = batches(budgeted(provider(), budget, null));
        BatchHandle handle = batches.submit(items(2));

        batches.results(handle);
        batches.results(handle);

        assertThat(budget.spent().calls()).isEqualTo(2);
    }

    @Test
    void eachItemsAnswerIsCappedToWhatTheBudgetCanStillAfford() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").tokens(5_000).build();
        List<BatchItem> items =
                List.of(
                        new ChatItem(
                                "a",
                                LLMRequest.builder()
                                        .model("m")
                                        .addUserMessage("one")
                                        .maxTokens(3_000)
                                        .build()),
                        new ChatItem(
                                "b",
                                LLMRequest.builder()
                                        .model("m")
                                        .addUserMessage("two")
                                        .maxTokens(3_000)
                                        .build()));

        batches(budgeted(provider, budget, null)).submit(items);

        List<Integer> caps =
                provider.itemsOf("part-1").stream()
                        .map(i -> ((ChatItem) i).request().getMaxTokens())
                        .toList();
        assertThat(caps.get(0)).isEqualTo(3_000);
        assertThat(caps.get(1)).isLessThan(2_000).isGreaterThan(1_900);
    }

    @Test
    void underMaskingTheBudgetSeesMaskedItemsAndHoldsThemAll() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(3).build();
        MaskingLLMClient masking = new MaskingLLMClient(budgeted(provider, budget, null));
        ChatItem personal =
                new ChatItem(
                        "p",
                        LLMRequest.builder()
                                .model("m")
                                .addUserMessage("mail bob@example.com")
                                .build());

        batches(masking)
                .run(List.of(personal, FakeClient.item("q", "m"), FakeClient.item("r", "m")));

        assertThat(
                        ((ChatItem) provider.itemsOf("part-1").get(0))
                                .request()
                                .getMessages()
                                .get(0)
                                .getContent())
                .isEqualTo("mail [EMAIL]");
        assertThat(budget.spent().calls()).isEqualTo(3);
    }

    @Test
    void aClientWhoseDelegateHasNoBatchApiHasNone() {
        assertThat(BudgetedLLMClient.builder(new FakeClient(null)).build().batchProvider())
                .isEmpty();
    }

    @Test
    void aCancelledBatchGivesItsReservationsBackAtOnceEvenIfItsResultsAreNeverRead() {
        FakeBatchProvider provider = provider().neverEnding();
        Budget budget = Budget.builder().name("run").calls(2).build();
        Batches batches = batches(budgeted(provider, budget, null));
        BatchHandle handle = batches.submit(items(2));

        batches.cancel(handle);

        // both held calls are free again, though nobody read the results
        BudgetSet.of(budget).reserve(2, 10L, null).release();
        assertThat(budget.spent().calls()).isZero();
    }

    @Test
    void aBatchReadAfterItsCancelIsChargedForWhatItAnsweredAndNotRefused() {
        FakeBatchProvider provider = provider();
        Budget budget = Budget.builder().name("run").calls(2).build();
        Batches batches = batches(budgeted(provider, budget, null));
        BatchHandle handle = batches.submit(items(2));
        batches.cancel(handle);

        List<BatchResult> results = batches.await(handle);

        assertThat(results).allMatch(r -> r instanceof BatchResult.Succeeded);
        assertThat(budget.spent().calls()).isEqualTo(2);
    }
}
