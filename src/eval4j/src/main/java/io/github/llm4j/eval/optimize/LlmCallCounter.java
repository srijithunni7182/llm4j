package io.github.llm4j.eval.optimize;

import io.github.llm4j.LLMClient;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Wraps an {@link LLMClient} and counts the calls made through it, so the optimizer's LLM-call
 * budget can include judge and agent calls. A provider batch counts one call per item, before each
 * part is sent (a provider may bill a part it refused after reading it):
 *
 * <pre>{@code
 * LlmCallCounter judge = LlmCallCounter.wrap(judgeClient);
 * var presets = LlmJudgePresets.using(judge);            // criteria use the counting client
 * PromptOptimizer.builder()...trackCalls(judge)...       // and the budget sees its calls
 * }</pre>
 */
public final class LlmCallCounter implements LLMClient {

    private final LLMClient delegate;
    private final AtomicLong calls = new AtomicLong();

    private LlmCallCounter(LLMClient delegate) {
        this.delegate = delegate;
    }

    public static LlmCallCounter wrap(LLMClient delegate) {
        return new LlmCallCounter(Objects.requireNonNull(delegate, "delegate cannot be null"));
    }

    @Override
    public LLMResponse chat(LLMRequest request) {
        calls.incrementAndGet();
        return delegate.chat(request);
    }

    @Override
    public Stream<LLMResponse> chatStream(LLMRequest request) {
        calls.incrementAndGet();
        return delegate.chatStream(request);
    }

    @Override
    public io.github.llm4j.model.StructuredOutput structuredOutput(String model) {
        return delegate.structuredOutput(model);
    }

    @Override
    public boolean supportsToolCalling() {
        return delegate.supportsToolCalling();
    }

    /** The wrapped client's batch API, counting one call per item before each part is sent. */
    @Override
    public java.util.Optional<io.github.llm4j.batch.BatchProvider> batchProvider() {
        return delegate.batchProvider().map(Counting::new);
    }

    private final class Counting extends io.github.llm4j.batch.ForwardingBatchProvider {
        Counting(io.github.llm4j.batch.BatchProvider inner) {
            super(inner);
        }

        @Override
        public String submit(
                io.github.llm4j.batch.BatchKind kind,
                String model,
                java.util.List<io.github.llm4j.batch.BatchItem> part,
                String tag) {
            calls.addAndGet(part.size());
            return super.submit(kind, model, part, tag);
        }
    }

    /** Calls made through this wrapper so far. */
    public long count() {
        return calls.get();
    }
}
