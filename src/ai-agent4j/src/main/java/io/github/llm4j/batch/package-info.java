/**
 * Batch requests: many independent requests submitted at once through a provider's batch API (at
 * about half the price, with results within a window, usually 24 hours), or, when the caller opts
 * in, as bounded ordinary calls.
 *
 * <p>{@link io.github.llm4j.batch.Batches} is the entry point. A provider that has a batch API
 * implements {@link io.github.llm4j.batch.BatchProvider}, which a client exposes through {@link
 * io.github.llm4j.LLMClient#batchProvider()} and an embedding provider through {@link
 * io.github.llm4j.agent.rag.embedding.EmbeddingProvider#batchProvider()}. A wrapper that does not
 * know about batches hides them, so a batch never goes around a guarantee a wrapper adds. See
 * {@code docs/specs/38-batch-requests/DESIGN.md}.
 */
package io.github.llm4j.batch;
