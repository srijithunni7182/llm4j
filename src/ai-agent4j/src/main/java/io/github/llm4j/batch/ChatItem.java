package io.github.llm4j.batch;

import io.github.llm4j.model.LLMRequest;
import java.util.Objects;

/**
 * A chat request in a batch: one ordinary {@link LLMRequest}, answered by one {@link
 * BatchResult.Succeeded} (or a failure). A request may offer tools; the answer then holds the tool
 * calls the model asked for, since a batch makes one call per item and runs no tool loop.
 *
 * @param id the caller's id, see {@link BatchItem}
 * @param request the request, sent as it would be by {@code chat}
 */
public record ChatItem(String id, LLMRequest request) implements BatchItem {

    /** Checks the id and the request. */
    public ChatItem {
        ItemIds.require(id);
        Objects.requireNonNull(request, "request");
    }

    @Override
    public BatchKind kind() {
        return BatchKind.CHAT;
    }

    /** The id only: the request's text never goes into a log line through an item. */
    @Override
    public String toString() {
        return "ChatItem[" + id + "]";
    }
}
