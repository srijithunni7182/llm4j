package io.github.llm4j.telemetry;

import io.github.llm4j.model.LLMResponse;
import java.math.BigDecimal;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * What the calls to one model added up to.
 *
 * @param model the model's name
 * @param calls model calls, failed ones included
 * @param failures failed calls by why
 * @param promptTokens tokens sent
 * @param completionTokens tokens received
 * @param cost the sum of the calls that reported a cost, or null if none did
 * @param retries attempts beyond the first, summed
 * @param failovers clients that failed before one answered, summed
 * @param waitedMillis time spent sleeping between attempts, summed
 * @param finishReasons how the answers ended
 * @param truncated answers cut off by the token limit
 * @param latency how long unbatched calls took, failed ones included; batched calls are left out,
 *     because their duration is a queue wait
 * @param searches provider-side web searches, summed over the calls that reported a count
 * @param citations sources cited by the answers, summed
 * @param batched calls that were items of a batch (counted in {@code calls}, not in {@code
 *     latency})
 */
public record ModelStats(
        String model,
        long calls,
        Map<ErrorCategory, Long> failures,
        long promptTokens,
        long completionTokens,
        BigDecimal cost,
        long retries,
        long failovers,
        long waitedMillis,
        Map<LLMResponse.FinishReason, Long> finishReasons,
        long truncated,
        LatencyStats latency,
        long searches,
        long citations,
        long batched) {

    /** Statistics with no batched calls (the shape before batches existed). */
    public ModelStats(
            String model,
            long calls,
            Map<ErrorCategory, Long> failures,
            long promptTokens,
            long completionTokens,
            BigDecimal cost,
            long retries,
            long failovers,
            long waitedMillis,
            Map<LLMResponse.FinishReason, Long> finishReasons,
            long truncated,
            LatencyStats latency,
            long searches,
            long citations) {
        this(
                model,
                calls,
                failures,
                promptTokens,
                completionTokens,
                cost,
                retries,
                failovers,
                waitedMillis,
                finishReasons,
                truncated,
                latency,
                searches,
                citations,
                0);
    }

    /** Statistics with no searches or citations (the shape before grounding existed). */
    public ModelStats(
            String model,
            long calls,
            Map<ErrorCategory, Long> failures,
            long promptTokens,
            long completionTokens,
            BigDecimal cost,
            long retries,
            long failovers,
            long waitedMillis,
            Map<LLMResponse.FinishReason, Long> finishReasons,
            long truncated,
            LatencyStats latency) {
        this(
                model,
                calls,
                failures,
                promptTokens,
                completionTokens,
                cost,
                retries,
                failovers,
                waitedMillis,
                finishReasons,
                truncated,
                latency,
                0,
                0,
                0);
    }

    public ModelStats {
        failures = Map.copyOf(failures);
        finishReasons = Map.copyOf(finishReasons);
    }

    static ModelStats none(String model) {
        return new ModelStats(
                model, 0, Map.of(), 0, 0, null, 0, 0, 0, Map.of(), 0, LatencyStats.EMPTY, 0, 0, 0);
    }

    public long failed() {
        return failures.values().stream().mapToLong(Long::longValue).sum();
    }

    /** The share of calls that produced an answer; empty when there were no calls. */
    public OptionalDouble successRate() {
        return calls == 0
                ? OptionalDouble.empty()
                : OptionalDouble.of((calls - failed()) / (double) calls);
    }
}
