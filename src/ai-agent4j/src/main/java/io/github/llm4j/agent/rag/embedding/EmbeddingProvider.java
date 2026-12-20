package io.github.llm4j.agent.rag.embedding;

import java.util.List;

/** Interface for generating embeddings from text. */
public interface EmbeddingProvider {

    /**
     * Generates an embedding vector for the given text.
     *
     * @param text the text to embed
     * @return the embedding vector
     */
    float[] embed(String text);

    /**
     * Generates embedding vectors for several texts in one synchronous call, at the standard price.
     * Implementations may optimize batch processing. For the provider's asynchronous batch API
     * (discounted, results within a window), use {@link io.github.llm4j.batch.Batches} with {@link
     * #batchProvider()}.
     *
     * @param texts the texts to embed
     * @return list of embedding vectors
     */
    List<float[]> embedBatch(List<String> texts);

    /**
     * Returns the dimensionality of the embedding vectors.
     *
     * @return embedding dimension
     */
    int getDimensions();

    /**
     * The provider's batch API for embeddings, for {@link io.github.llm4j.batch.Batches}; empty
     * when there is none (local providers never have one).
     */
    default java.util.Optional<io.github.llm4j.batch.BatchProvider> batchProvider() {
        return java.util.Optional.empty();
    }
}
