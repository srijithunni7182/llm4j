package io.github.llm4j.batch;

import java.util.Objects;

/**
 * A text to embed in a batch, answered by one {@link BatchResult.Embedded} (or a failure).
 *
 * @param id the caller's id, see {@link BatchItem}
 * @param text the text to embed
 */
public record EmbeddingItem(String id, String text) implements BatchItem {

    /** Checks the id and the text. */
    public EmbeddingItem {
        ItemIds.require(id);
        Objects.requireNonNull(text, "text");
    }

    @Override
    public BatchKind kind() {
        return BatchKind.EMBEDDING;
    }

    /** The id only: the text never goes into a log line through an item. */
    @Override
    public String toString() {
        return "EmbeddingItem[" + id + "]";
    }
}
