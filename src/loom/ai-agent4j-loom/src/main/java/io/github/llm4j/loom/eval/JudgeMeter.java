package io.github.llm4j.loom.eval;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.ForwardingBatchProvider;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Counts what the judge's model calls use, so the judge's cost is part of an evaluation's cost
 * instead of missing from it. Wraps the judge's client and changes nothing about the calls. A
 * provider batch of judge calls is counted the same way, one call per answered item, and its
 * tokens are priced at the model's batch rate.
 */
public final class JudgeMeter implements LLMClient {
    private final LLMClient delegate;
    private final String model;
    private final AtomicLong calls = new AtomicLong();
    private final AtomicLong promptTokens = new AtomicLong();
    private final AtomicLong completionTokens = new AtomicLong();
    private final AtomicLong batchedPromptTokens = new AtomicLong();
    private final AtomicLong batchedCompletionTokens = new AtomicLong();

    public JudgeMeter(LLMClient delegate, String model) {
        this.delegate = delegate;
        this.model = model;
    }

    @Override
    public LLMResponse chat(LLMRequest request) {
        LLMResponse response = delegate.chat(request);
        count(response);
        return response;
    }

    @Override
    public Stream<LLMResponse> chatStream(LLMRequest request) {
        LLMResponse[] last = new LLMResponse[1];
        return delegate.chatStream(request)
                .peek(chunk -> last[0] = chunk)
                .onClose(() -> count(last[0]));
    }

    /**
     * The judge client's batch API, counting each answered item as a call when its results are
     * read; empty when the client has none.
     */
    @Override
    public Optional<BatchProvider> batchProvider() {
        return delegate.batchProvider().map(Metered::new);
    }

    /** Counts what each answered batch item used, once per provider batch however often read. */
    private final class Metered extends ForwardingBatchProvider {
        private final java.util.Set<String> counted =
                java.util.concurrent.ConcurrentHashMap.newKeySet();

        Metered(BatchProvider inner) {
            super(inner);
        }

        @Override
        public Stream<BatchResult> results(String providerId) {
            Stream<BatchResult> results = super.results(providerId);
            return counted.add(providerId) ? results.peek(JudgeMeter.this::countBatched) : results;
        }
    }

    private void countBatched(BatchResult result) {
        if (!(result instanceof BatchResult.Succeeded ok)) return;
        calls.incrementAndGet();
        LLMResponse.TokenUsage usage = ok.response().getTokenUsage();
        if (usage != null) {
            batchedPromptTokens.addAndGet(usage.getPromptTokens());
            batchedCompletionTokens.addAndGet(usage.getCompletionTokens());
        }
    }

    private void count(LLMResponse response) {
        calls.incrementAndGet();
        if (response != null && response.getTokenUsage() != null) {
            promptTokens.addAndGet(response.getTokenUsage().getPromptTokens());
            completionTokens.addAndGet(response.getTokenUsage().getCompletionTokens());
        }
    }

    /** What the judge used so far; the cost is null when no price is known for its model. */
    public EvalReport.JudgeFacts facts(PriceTable prices) {
        BigDecimal cost = null;
        if (prices != null) {
            Optional<PriceTable.Price> standard = prices.price(model);
            Optional<PriceTable.Price> batch = prices.batchPrice(model).or(() -> standard);
            if (standard.isPresent() || batch.isPresent()) {
                BigDecimal called =
                        standard.map(p -> p.cost(promptTokens.get(), completionTokens.get()))
                                .orElse(BigDecimal.ZERO);
                BigDecimal batched =
                        batch.map(p -> p.cost(batchedPromptTokens.get(), batchedCompletionTokens.get()))
                                .orElse(BigDecimal.ZERO);
                cost = called.add(batched);
            }
        }
        return new EvalReport.JudgeFacts(
                model,
                calls.get(),
                promptTokens.get() + batchedPromptTokens.get(),
                completionTokens.get() + batchedCompletionTokens.get(),
                cost,
                false);
    }
}
