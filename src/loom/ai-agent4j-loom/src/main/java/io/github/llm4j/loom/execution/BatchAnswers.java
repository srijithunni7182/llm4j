package io.github.llm4j.loom.execution;

import io.github.llm4j.telemetry.ModelCallEvent;
import io.github.llm4j.LLMClient;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * The answers a {@code batch for each} fetched in one batch, read by its items as they run
 * (docs/specs/38-batch-requests, R22). A client wrapped here answers a request the batch answered
 * from the batch, and refuses one whose batch item failed, expired or was cancelled with that
 * reason, so the item's {@code on_failure} sees it and no ordinary call is paid for instead. Any
 * other request (a correction after a bad answer) goes to the wrapped client as usual.
 *
 * <p>The wrapper sits above the metered client: the batch was charged when it was read, so an
 * answer read here is not charged again.
 */
final class BatchAnswers {

    /** What the batch said for one request. */
    private sealed interface Outcome {}

    private record Answer(LLMResponse response, ModelCallEvent.Batched batch) implements Outcome {}

    private record Refusal(String reason) implements Outcome {}

    private final Map<LLMRequest, Outcome> outcomes = new ConcurrentHashMap<>();

    /**
     * The batch that answered this thread's last call through a wrapped client, or null when the
     * last call was an ordinary one. Each item of a loop runs its step on one thread, so the step
     * that made the call reads the mark of its own call.
     */
    private final ThreadLocal<ModelCallEvent.Batched> lastCall = new ThreadLocal<>();

    void answered(LLMRequest request, LLMResponse response, ModelCallEvent.Batched batch) {
        outcomes.put(
                request,
                new Answer(
                        Objects.requireNonNull(response, "response"),
                        Objects.requireNonNull(batch, "batch")));
    }

    /**
     * Adds {@code batch_mode}, {@code batch_provider} and {@code batch_id} to a step's trace data
     * when this thread's last call was answered by the batch, so the trace, inspect and Fabric keep
     * it out of latency and price it at the batch rate (R15); clears the mark either way.
     */
    void describeLastCall(Map<String, Object> data) {
        ModelCallEvent.Batched batch = lastCall.get();
        lastCall.remove();
        if (batch == null) return;
        data.put("batch_mode", batch.mode().name().toLowerCase(java.util.Locale.ROOT));
        data.put("batch_provider", batch.provider());
        if (batch.id() != null) data.put("batch_id", batch.id());
    }

    void refused(LLMRequest request, String reason) {
        outcomes.put(request, new Refusal(Objects.requireNonNull(reason, "reason")));
    }

    /** Forgets these requests' answers, once the loop that fetched them has ended. */
    void forget(java.util.Collection<LLMRequest> requests) {
        requests.forEach(outcomes::remove);
    }

    boolean isEmpty() {
        return outcomes.isEmpty();
    }

    /** {@code client}, answering from the batch first. */
    LLMClient wrap(LLMClient client) {
        if (client == null) return null;
        return new LLMClient() {
            @Override
            public LLMResponse chat(LLMRequest request) {
                Outcome outcome = outcomes.isEmpty() ? null : outcomes.get(request);
                lastCall.remove();
                if (outcome instanceof Answer a) {
                    lastCall.set(a.batch());
                    return a.response();
                }
                if (outcome instanceof Refusal r) throw new IllegalStateException(r.reason());
                return client.chat(request);
            }

            @Override
            public Stream<LLMResponse> chatStream(LLMRequest request) {
                return client.chatStream(request);
            }

            @Override
            public boolean supportsToolCalling() {
                return client.supportsToolCalling();
            }

            @Override
            public io.github.llm4j.model.StructuredOutput structuredOutput(String model) {
                return client.structuredOutput(model);
            }

            @Override
            public io.github.llm4j.model.MediaCapabilities mediaCapabilities(String model) {
                return client.mediaCapabilities(model);
            }

            @Override
            public io.github.llm4j.grounding.GroundingSupport groundingSupport() {
                return client.groundingSupport();
            }

            @Override
            public java.util.Set<io.github.llm4j.grounding.GroundingOption> groundingOptions() {
                return client.groundingOptions();
            }

            @Override
            public java.util.Optional<io.github.llm4j.batch.BatchProvider> batchProvider() {
                return client.batchProvider();
            }
        };
    }
}
