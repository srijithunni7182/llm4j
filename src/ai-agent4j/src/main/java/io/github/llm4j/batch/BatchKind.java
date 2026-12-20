package io.github.llm4j.batch;

/** What a batch holds: chat requests or texts to embed. A batch holds one kind only. */
public enum BatchKind {
    /** {@link ChatItem}s: one {@link io.github.llm4j.model.LLMRequest} each. */
    CHAT,
    /** {@link EmbeddingItem}s: one text to embed each. */
    EMBEDDING
}
