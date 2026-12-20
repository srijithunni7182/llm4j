package io.github.llm4j.loom.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchError;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.telemetry.ErrorCategory;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** R7: a judge's batched calls count toward its cost as its calls do, at the batch price. */
class JudgeMeterBatchTest {

    /** Answers every item at once with 100 prompt and 50 completion tokens; item "bad" fails. */
    static final class AnsweringBatches implements BatchProvider {
        final Map<String, List<BatchItem>> parts = new HashMap<>();

        @Override public String providerName() { return "fake"; }
        @Override public BatchCapability capability(BatchKind kind, String model) {
            return BatchCapability.of(100, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
        }
        @Override public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
            String id = "part-" + (parts.size() + 1);
            parts.put(id, List.copyOf(part));
            return id;
        }
        @Override public BatchProgress progress(String id) {
            return new BatchProgress(true, 0, 0, parts.get(id).size(), 0, 0, 0);
        }
        @Override public Stream<BatchResult> results(String id) {
            return parts.get(id).stream().map(item -> item.id().equals("bad")
                    ? new BatchResult.Failed(item.id(), new BatchError(ErrorCategory.SERVER_ERROR, "no"))
                    : new BatchResult.Succeeded(item.id(), LLMResponse.builder()
                            .content("ok").model("served-model").tokenUsage(100, 50, 150).build()));
        }
        @Override public void cancel(String id) {}
    }

    static LLMClient clientWith(BatchProvider batches) {
        return new LLMClient() {
            @Override public LLMResponse chat(LLMRequest request) {
                return LLMResponse.builder().content("ok").model("served-model").tokenUsage(100, 50, 150).build();
            }
            @Override public Stream<LLMResponse> chatStream(LLMRequest request) { return Stream.of(chat(request)); }
            @Override public Optional<BatchProvider> batchProvider() { return Optional.ofNullable(batches); }
        };
    }

    static List<BatchItem> items(String... ids) {
        List<BatchItem> items = new ArrayList<>();
        for (String id : ids) items.add(new ChatItem(id, LLMRequest.builder().model("judge-m").addUserMessage("judge " + id).build()));
        return items;
    }

    @Test
    void batchedJudgeCallsCountAsTheSameCallsMadeOneByOne() {
        JudgeMeter batched = new JudgeMeter(clientWith(new AnsweringBatches()), "judge-m");
        Batches.builder(batched).build().run(items("a", "b", "bad"));

        JudgeMeter oneByOne = new JudgeMeter(clientWith(null), "judge-m");
        oneByOne.chat(((ChatItem) items("a").get(0)).request());
        oneByOne.chat(((ChatItem) items("b").get(0)).request());

        EvalReport.JudgeFacts facts = batched.facts(null);
        EvalReport.JudgeFacts expected = oneByOne.facts(null);
        assertThat(facts.calls()).isEqualTo(expected.calls()).isEqualTo(2);
        assertThat(facts.promptTokens()).isEqualTo(expected.promptTokens());
        assertThat(facts.completionTokens()).isEqualTo(expected.completionTokens());
    }

    @Test
    void batchedTokensArePricedAtTheBatchRateAndCallsAtTheStandardOne() {
        PriceTable prices = PriceTable.of(Map.of(
                "judge-m", new PriceTable.Price(new BigDecimal("10"), new BigDecimal("20")),
                "judge-m" + PriceTable.BATCH_SUFFIX, new PriceTable.Price(new BigDecimal("5"), new BigDecimal("10"))));
        JudgeMeter meter = new JudgeMeter(clientWith(new AnsweringBatches()), "judge-m");

        Batches.builder(meter).build().run(items("a"));
        meter.chat(((ChatItem) items("b").get(0)).request());

        // batched: 100 x 5 + 50 x 10 = 1000 per million; the call: 100 x 10 + 50 x 20 = 2000 per million
        assertThat(meter.facts(prices).cost()).isEqualByComparingTo("0.003");
    }

    @Test
    void withoutABatchPriceBatchedTokensUseTheStandardRate() {
        PriceTable prices = PriceTable.of(Map.of(
                "judge-m", new PriceTable.Price(new BigDecimal("10"), new BigDecimal("20"))));
        JudgeMeter meter = new JudgeMeter(clientWith(new AnsweringBatches()), "judge-m");

        Batches.builder(meter).build().run(items("a"));

        assertThat(meter.facts(prices).cost()).isEqualByComparingTo("0.002");
    }

    @Test
    void resultsReadTwiceAreCountedOnce() {
        JudgeMeter meter = new JudgeMeter(clientWith(new AnsweringBatches()), "judge-m");
        Batches batches = Batches.builder(meter).build();
        var handle = batches.submit(items("a"));

        batches.results(handle);
        batches.results(handle);

        assertThat(meter.facts(null).calls()).isEqualTo(1);
    }

    @Test
    void aJudgeWhoseClientHasNoBatchApiHasNone() {
        assertThat(new JudgeMeter(clientWith(null), "judge-m").batchProvider()).isEmpty();
    }
}
