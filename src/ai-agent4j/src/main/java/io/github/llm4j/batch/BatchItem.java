package io.github.llm4j.batch;

/**
 * One independent request in a batch, and the id its result will carry. The id is chosen by the
 * caller, must match {@code ^[A-Za-z0-9_-]{1,64}$} (the strictest rule any provider documents) and
 * must be unique in its batch. It shows in the provider's console, so it should never hold the
 * request's text; an item's {@code toString} prints its id only.
 */
public sealed interface BatchItem permits ChatItem, EmbeddingItem {

    /** The caller's id for this item. */
    String id();

    /** The kind of batch this item belongs in. */
    BatchKind kind();
}
