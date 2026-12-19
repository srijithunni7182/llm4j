package io.github.llm4j.eval.batch;

import io.github.llm4j.batch.BatchCheckpoint;
import io.github.llm4j.batch.BatchHandle;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchMode;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.budget.BudgetedLLMClient;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.model.LLMResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * How an evaluation sends its judge or classifier calls as one batch (R11): the {@link Batches}
 * that sends them and, optionally, a {@link BatchCheckpoint} so that a crashed run resumes its
 * batch instead of paying for it again. Without a checkpoint there is no resume: a run that stops
 * while its batch is out leaves that batch at the provider, and the next run sends a new one.
 *
 * <p>Each run is summarised ({@link #lastSummary()}) with the mode, the counts and the cost, so a
 * report can say what the batch saved.
 */
public final class JudgeBatch {

    private final Batches batches;
    private final BatchCheckpoint checkpoint;
    private final String key;
    private final PriceTable prices;
    private volatile Summary last;

    private JudgeBatch(Batches batches, BatchCheckpoint checkpoint, String key, PriceTable prices) {
        this.batches = Objects.requireNonNull(batches, "batches");
        this.checkpoint = checkpoint;
        this.key = key;
        this.prices = prices;
    }

    /** Sends the calls through {@code batches}, with no resume after a crash. */
    public static JudgeBatch of(Batches batches) {
        return new JudgeBatch(batches, null, null, null);
    }

    /**
     * This batch journaled in {@code checkpoint} for the work named {@code key} (a dataset version
     * and the judge's settings, say): after a crash the next run with the same key and items
     * resumes the batch, and a run for other work is refused rather than mixed up with it.
     */
    public JudgeBatch checkpoint(BatchCheckpoint checkpoint, String key) {
        return new JudgeBatch(
                batches,
                Objects.requireNonNull(checkpoint, "checkpoint"),
                Objects.requireNonNull(key, "key"),
                prices);
    }

    /**
     * Ordinary prices, so {@link Summary#costAtStandardRate()} can say what the calls would have
     * cost unbatched.
     */
    public JudgeBatch prices(PriceTable prices) {
        return new JudgeBatch(batches, checkpoint, key, Objects.requireNonNull(prices, "prices"));
    }

    /**
     * Sends the items, waits, and returns one result per item in order. With a checkpoint, the
     * record is cleared once the results are read.
     */
    public List<BatchResult> run(List<? extends BatchItem> items) {
        BatchHandle handle =
                checkpoint == null
                        ? batches.submit(items)
                        : batches.submitOnce(items, checkpoint, key);
        List<BatchResult> results = batches.await(handle);
        if (checkpoint != null) checkpoint.clear();
        last = summarise(handle, results);
        io.github.llm4j.eval.export.EvalRun.get().recordBatch(last.toMap());
        return results;
    }

    /** The summary of the last {@link #run}, if there was one. */
    public Optional<Summary> lastSummary() {
        return Optional.ofNullable(last);
    }

    private Summary summarise(BatchHandle handle, List<BatchResult> results) {
        int succeeded = 0;
        BigDecimal charged = null;
        BigDecimal standard = prices == null ? null : BigDecimal.ZERO;
        for (BatchResult result : results) {
            if (!(result instanceof BatchResult.Succeeded ok)) continue;
            succeeded++;
            LLMResponse response = ok.response();
            Map<String, Object> meta = response.getMetadata();
            if (meta != null && meta.get(BudgetedLLMClient.COST) instanceof BigDecimal cost) {
                charged = charged == null ? cost : charged.add(cost);
            }
            standard = addStandard(standard, response);
        }
        return new Summary(
                handle.provider(),
                handle.mode(),
                results.size(),
                succeeded,
                results.size() - succeeded,
                charged,
                standard);
    }

    private BigDecimal addStandard(BigDecimal sum, LLMResponse response) {
        if (sum == null) return null;
        LLMResponse.TokenUsage usage = response.getTokenUsage();
        Optional<PriceTable.Price> price =
                response.getModel() == null ? Optional.empty() : prices.price(response.getModel());
        if (usage == null || price.isEmpty()) return null;
        return sum.add(price.get().cost(usage.getPromptTokens(), usage.getCompletionTokens()));
    }

    /**
     * What one batch of an evaluation did.
     *
     * @param provider the provider that ran it, or the fallback's name
     * @param mode native, or ordinary calls through the fallback
     * @param items how many calls were in it
     * @param succeeded how many were answered
     * @param failed how many failed, expired or were cancelled
     * @param costCharged what was charged (the items' {@code llm4j.cost}), or null when the client
     *     is not budgeted with prices
     * @param costAtStandardRate what the answered calls would have cost unbatched, or null without
     *     prices for every model
     */
    public record Summary(
            String provider,
            BatchMode mode,
            int items,
            int succeeded,
            int failed,
            BigDecimal costCharged,
            BigDecimal costAtStandardRate) {

        /** Checks the parts. */
        public Summary {
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(mode, "mode");
        }

        /** The summary as the report's bundle keeps it; absent costs are left out. */
        public Map<String, Object> toMap() {
            Map<String, Object> map = new java.util.LinkedHashMap<>();
            map.put("provider", provider);
            map.put("mode", mode.name());
            map.put("items", items);
            map.put("succeeded", succeeded);
            map.put("failed", failed);
            if (costCharged != null) map.put("costCharged", costCharged);
            if (costAtStandardRate != null) map.put("costAtStandardRate", costAtStandardRate);
            return map;
        }

        /**
         * The share saved against the standard rate (0.5 for half price), when both costs are known
         * and the standard one is not zero.
         */
        public Optional<BigDecimal> discount() {
            if (costCharged == null
                    || costAtStandardRate == null
                    || costAtStandardRate.signum() == 0) return Optional.empty();
            return Optional.of(
                    BigDecimal.ONE.subtract(
                            costCharged.divide(costAtStandardRate, 4, RoundingMode.HALF_UP)));
        }
    }
}
