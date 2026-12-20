package io.github.llm4j.eval.batch;

import static io.github.llm4j.eval.judge.LlmJudgeCondition.llmJudged;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchCheckpoint;
import io.github.llm4j.batch.BatchError;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchMode;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.budget.Budget;
import io.github.llm4j.budget.BudgetedLLMClient;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.classify.LlmClassifier;
import io.github.llm4j.eval.compare.ClassifierComparison;
import io.github.llm4j.eval.judge.InMemoryJudgeCache;
import io.github.llm4j.eval.judge.JudgeEvaluationException;
import io.github.llm4j.eval.judge.JudgeVerdict;
import io.github.llm4j.eval.judge.LlmJudgeCondition;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.telemetry.ErrorCategory;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R11: eval4j's judges and classifier comparison send their calls as one batch. */
class JudgeBatchTest {

    @TempDir Path dir;

    /** A provider batch API that answers each item with a function, at once. */
    private static final class Answering implements BatchProvider {
        final List<List<String>> parts = new ArrayList<>();
        final Map<String, List<BatchItem>> items = new HashMap<>();
        final Function<ChatItem, BatchResult> answer;

        Answering(Function<ChatItem, BatchResult> answer) {
            this.answer = answer;
        }

        @Override
        public String providerName() {
            return "fake";
        }

        @Override
        public BatchCapability capability(BatchKind kind, String model) {
            return BatchCapability.of(
                    1000, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
        }

        @Override
        public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
            String id = "part-" + (parts.size() + 1);
            parts.add(part.stream().map(BatchItem::id).toList());
            items.put(id, List.copyOf(part));
            return id;
        }

        @Override
        public BatchProgress progress(String id) {
            return new BatchProgress(true, 0, 0, 0, 0, 0, 0);
        }

        @Override
        public Stream<BatchResult> results(String id) {
            return items.get(id).stream().map(i -> answer.apply((ChatItem) i));
        }

        @Override
        public void cancel(String id) {}
    }

    private static LLMClient clientWith(BatchProvider batches) {
        return new LLMClient() {
            @Override
            public LLMResponse chat(LLMRequest request) {
                throw new AssertionError("a batched judge makes no ordinary call");
            }

            @Override
            public Stream<LLMResponse> chatStream(LLMRequest request) {
                throw new AssertionError("no streaming");
            }

            @Override
            public Optional<BatchProvider> batchProvider() {
                return Optional.of(batches);
            }
        };
    }

    private static LLMResponse rating(int rating) {
        return LLMResponse.builder()
                .content("{\"reasoning\": \"r\", \"rating\": " + rating + "}")
                .model("m")
                .tokenUsage(1_000_000, 0, 1_000_000)
                .build();
    }

    private static Batches batches(LLMClient client) {
        return Batches.builder(client).sleeper(d -> {}).build();
    }

    private static LlmJudgeCondition judge(String input, InMemoryJudgeCache cache) {
        LlmJudgeCondition.Builder b =
                llmJudged("Correctness")
                        .criteria("Is it right?")
                        .input(input)
                        .judge(clientWith(new Answering(i -> null)))
                        .threshold(0.5);
        if (cache != null) b.cache(cache);
        return b.build();
    }

    @Test
    void everyJudgmentIsOneItemOfOneBatch() {
        Answering provider = new Answering(i -> new BatchResult.Succeeded(i.id(), rating(5)));
        JudgeBatch batch = JudgeBatch.of(batches(clientWith(provider)));

        List<JudgeVerdict> verdicts =
                LlmJudgeCondition.evaluateAll(
                        List.of(
                                new LlmJudgeCondition.Judgment(judge("q1", null), "a1"),
                                new LlmJudgeCondition.Judgment(judge("q2", null), "a2")),
                        batch);

        assertThat(provider.parts).containsExactly(List.of("j0-0", "j1-0"));
        assertThat(verdicts).extracting(JudgeVerdict::score).containsExactly(1.0, 1.0);
        JudgeBatch.Summary summary = batch.lastSummary().orElseThrow();
        assertThat(summary.mode()).isEqualTo(BatchMode.NATIVE);
        assertThat(summary.provider()).isEqualTo("fake");
        assertThat(summary.items()).isEqualTo(2);
        assertThat(summary.succeeded()).isEqualTo(2);
    }

    @Test
    void cachedVerdictsAreNotSentAgain() {
        InMemoryJudgeCache cache = InMemoryJudgeCache.create();
        Answering provider = new Answering(i -> new BatchResult.Succeeded(i.id(), rating(3)));
        JudgeBatch batch = JudgeBatch.of(batches(clientWith(provider)));
        List<LlmJudgeCondition.Judgment> judgments =
                List.of(new LlmJudgeCondition.Judgment(judge("q1", cache), "a1"));

        LlmJudgeCondition.evaluateAll(judgments, batch);
        List<JudgeVerdict> again = LlmJudgeCondition.evaluateAll(judgments, batch);

        assertThat(provider.parts).hasSize(1);
        assertThat(again.get(0).score()).isEqualTo(0.5);
    }

    @Test
    void aFailedCallFailsTheRunButKeepsWhatWasRead() {
        InMemoryJudgeCache cache = InMemoryJudgeCache.create();
        Answering provider =
                new Answering(
                        i ->
                                i.id().startsWith("j1")
                                        ? new BatchResult.Failed(
                                                i.id(),
                                                new BatchError(ErrorCategory.SERVER_ERROR, "down"))
                                        : new BatchResult.Succeeded(i.id(), rating(5)));
        JudgeBatch batch = JudgeBatch.of(batches(clientWith(provider)));
        List<LlmJudgeCondition.Judgment> judgments =
                List.of(
                        new LlmJudgeCondition.Judgment(judge("q1", cache), "a1"),
                        new LlmJudgeCondition.Judgment(judge("q2", cache), "a2"));

        assertThatThrownBy(() -> LlmJudgeCondition.evaluateAll(judgments, batch))
                .isInstanceOf(JudgeEvaluationException.class)
                .hasMessageContaining("1 batched judge call(s) failed")
                .hasMessageContaining("down");
        assertThat(judgments.get(0).condition().evaluate("a1").score()).isEqualTo(1.0);
    }

    @Test
    void theSummaryComparesTheChargeWithTheStandardRate() {
        Answering provider = new Answering(i -> new BatchResult.Succeeded(i.id(), rating(5)));
        PriceTable prices =
                PriceTable.of(
                        Map.of(
                                "m",
                                new PriceTable.Price(new BigDecimal("2"), BigDecimal.ZERO),
                                "m" + PriceTable.BATCH_SUFFIX,
                                new PriceTable.Price(new BigDecimal("1"), BigDecimal.ZERO)));
        BudgetedLLMClient budgeted =
                BudgetedLLMClient.builder(clientWith(provider))
                        .budget(Budget.builder().name("eval").cost("100").build())
                        .prices(prices)
                        .model("m")
                        .build();
        JudgeBatch batch = JudgeBatch.of(batches(budgeted)).prices(prices);

        LlmJudgeCondition.evaluateAll(
                List.of(new LlmJudgeCondition.Judgment(judge("q1", null), "a1")), batch);

        JudgeBatch.Summary summary = batch.lastSummary().orElseThrow();
        assertThat(summary.costCharged()).isEqualByComparingTo("1");
        assertThat(summary.costAtStandardRate()).isEqualByComparingTo("2");
        assertThat(summary.discount()).hasValueSatisfying(d -> assertThat(d).isEqualByComparingTo("0.5"));
    }

    @Test
    void withACheckpointTheRecordIsClearedOnceTheResultsAreRead() {
        Answering provider = new Answering(i -> new BatchResult.Succeeded(i.id(), rating(5)));
        BatchCheckpoint checkpoint = BatchCheckpoint.file(dir.resolve("judges.json"));
        JudgeBatch batch =
                JudgeBatch.of(batches(clientWith(provider))).checkpoint(checkpoint, "dataset-v1");

        LlmJudgeCondition.evaluateAll(
                List.of(new LlmJudgeCondition.Judgment(judge("q1", null), "a1")), batch);

        assertThat(checkpoint.load()).isEmpty();
        assertThat(provider.parts).hasSize(1);
    }

    @Test
    void aClassifierContenderCanRunAsOneBatch() {
        Answering provider =
                new Answering(
                        i ->
                                new BatchResult.Succeeded(
                                        i.id(),
                                        LLMResponse.builder()
                                                .content(
                                                        "{\"answers\": {\"criterion\": {\"answer\": \"yes\", \"confidence\": 0.9}}}")
                                                .build()));
        LLMClient client = clientWith(provider);
        ClassifierComparison.Report report =
                ClassifierComparison.builder()
                        .cases(
                                List.of(
                                        ClassifierComparison.Case.yesNo(
                                                "c1", "easy", "one", "Is it good?", true),
                                        ClassifierComparison.Case.yesNo(
                                                "c2", "easy", "two", "Is it good?", false)))
                        .contender("batched", LlmClassifier.builder(client).build())
                        .batched("batched", JudgeBatch.of(batches(client)))
                        .build()
                        .run();

        assertThat(provider.parts).containsExactly(List.of("c0-r0-s0", "c1-r0-s0"));
        assertThat(report.rows().get(0).accuracy()).isEqualTo(0.5);
        assertThat(report.batches()).containsKey("batched");
        assertThat(report.toMarkdown()).contains("Batched:", "native on fake, 2 of 2 calls answered");
    }

    @Test
    void onlyAnLlmClassifierCanBeBatched() {
        JudgeBatch batch = JudgeBatch.of(batches(clientWith(new Answering(i -> null))));
        assertThatThrownBy(
                        () ->
                                ClassifierComparison.builder()
                                        .contender("other", r -> null)
                                        .batched("other", batch))
                .hasMessageContaining("not an LlmClassifier");
        assertThatThrownBy(() -> ClassifierComparison.builder().batched("missing", batch))
                .hasMessageContaining("before batching it");
    }
}
