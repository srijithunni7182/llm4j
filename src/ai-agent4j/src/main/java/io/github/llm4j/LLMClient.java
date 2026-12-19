package io.github.llm4j;

import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.util.stream.Stream;

/**
 * Main interface for interacting with LLM providers. Implementations of this interface provide a
 * unified API for making requests to different LLM services.
 */
public interface LLMClient {

    /**
     * Sends a chat request to the LLM and returns the complete response. This method blocks until
     * the full response is received.
     *
     * @param request the LLM request containing messages and configuration
     * @return the LLM response containing the generated content
     * @throws io.github.llm4j.exception.LLMException if an error occurs during the request
     */
    LLMResponse chat(LLMRequest request);

    /**
     * Sends a chat request to the LLM and returns a stream of response chunks. This enables
     * streaming responses for real-time output.
     *
     * @param request the LLM request containing messages and configuration
     * @return a stream of LLM responses, each containing a chunk of generated content
     * @throws io.github.llm4j.exception.LLMException if an error occurs during the request
     */
    Stream<LLMResponse> chatStream(LLMRequest request);

    /**
     * Whether this client can offer tools to the model natively ({@link LLMRequest#getTools()}).
     * When false, a request that carries tools is refused with an {@code InvalidRequestException},
     * and agents use the text protocol instead.
     */
    default boolean supportsToolCalling() {
        return false;
    }

    /**
     * Whether this client can make the model {@code model} answer with JSON that follows a schema
     * ({@link io.github.llm4j.model.LLMRequest#getResponseFormat()}). {@link
     * io.github.llm4j.model.StructuredOutput#NONE} unless the client knows the model supports it:
     * an unknown model is never assumed to.
     *
     * @param model the model name the request will use, or null for the model this client is
     *     configured with
     */
    default io.github.llm4j.model.StructuredOutput structuredOutput(String model) {
        return io.github.llm4j.model.StructuredOutput.NONE;
    }

    /**
     * Which kinds of media ({@link io.github.llm4j.model.Media}) this client can send the model
     * {@code model}. {@link io.github.llm4j.model.MediaCapabilities#NONE} unless it is recorded
     * that the model takes them: an unknown model is never assumed to see or hear anything.
     *
     * @param model the model name the request will use, or null for the model this client is
     *     configured with
     */
    default io.github.llm4j.model.MediaCapabilities mediaCapabilities(String model) {
        return io.github.llm4j.model.MediaCapabilities.NONE;
    }

    /**
     * Whether this client can ground a request (search the web and return its sources); {@link
     * io.github.llm4j.grounding.GroundingSupport#NONE} unless it says so.
     */
    default io.github.llm4j.grounding.GroundingSupport groundingSupport() {
        return io.github.llm4j.grounding.GroundingSupport.NONE;
    }

    /** The grounding settings this client can honour; empty unless it says so. */
    default java.util.Set<io.github.llm4j.grounding.GroundingOption> groundingOptions() {
        return java.util.Set.of();
    }

    /**
     * The provider's batch API, for {@link io.github.llm4j.batch.Batches}; empty when there is
     * none.
     *
     * <p>A wrapper must keep this default (empty) unless it applies its own guarantee to batches
     * too: passing the delegate's batch API through would let a batch go around the wrapper.
     * Without one, a batch through the wrapper is refused or, when the caller allows it, runs as
     * ordinary calls that do go through the wrapper.
     */
    default java.util.Optional<io.github.llm4j.batch.BatchProvider> batchProvider() {
        return java.util.Optional.empty();
    }
}
