package io.github.llm4j.loom.execution;

import io.github.llm4j.LLMClient;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Passes every call through and tells a listener which model the provider says answered it; for a
 * provider batch, which model answered each answered item, as its results are read.
 */
final class ServedModelRecorder implements LLMClient {

    private final LLMClient delegate;
    private final Consumer<String> served;

    ServedModelRecorder(LLMClient delegate, Consumer<String> served) {
        this.delegate = delegate;
        this.served = served;
    }

    private void note(LLMResponse response) {
        if (response != null && response.getModel() != null && !response.getModel().isBlank())
            served.accept(response.getModel());
    }

    @Override
    public LLMResponse chat(LLMRequest request) {
        LLMResponse response = delegate.chat(request);
        note(response);
        return response;
    }

    @Override
    public Stream<LLMResponse> chatStream(LLMRequest request) {
        return delegate.chatStream(request).peek(this::note);
    }

    @Override
    public java.util.Optional<io.github.llm4j.batch.BatchProvider> batchProvider() {
        return delegate.batchProvider().map(Recording::new);
    }

    /** Notes the served model of each answered batch item. */
    private final class Recording extends io.github.llm4j.batch.ForwardingBatchProvider {
        Recording(io.github.llm4j.batch.BatchProvider inner) {
            super(inner);
        }

        @Override
        public Stream<io.github.llm4j.batch.BatchResult> results(String providerId) {
            return super.results(providerId)
                    .peek(
                            result -> {
                                if (result instanceof io.github.llm4j.batch.BatchResult.Succeeded ok)
                                    note(ok.response());
                            });
        }
    }

    @Override
    public io.github.llm4j.model.StructuredOutput structuredOutput(String model) {
        return delegate.structuredOutput(model);
    }

    @Override
    public boolean supportsToolCalling() {
        return delegate.supportsToolCalling();
    }
}
