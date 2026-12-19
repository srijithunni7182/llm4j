package io.github.llm4j.batch;

import java.util.List;
import java.util.stream.Stream;

/**
 * A provider's batch API. Implemented by a provider that has one; {@link Batches} does the
 * splitting, polling, matching and fallback, so an implementation only speaks the provider's wire
 * format for one provider batch at a time.
 *
 * <p>Contract: {@link #submit} either creates one provider batch and returns its id, or throws and
 * creates nothing. {@link #results} is called only after {@link #progress} reported the batch
 * ended, and returns each answered item at most once; it may leave out items the provider never
 * answered. Every call resolves its key per request, as an ordinary call does, and holds no
 * resolved key between calls.
 */
public interface BatchProvider {

    /** The provider's name, for messages and the handle. */
    String providerName();

    /**
     * What the batch API takes for this kind and model; {@link BatchCapability#NONE} if unknown.
     */
    BatchCapability capability(BatchKind kind, String model);

    /**
     * Checks one item before anything is sent, and throws to refuse it with a message that names
     * the item. The default accepts every item.
     */
    default void check(BatchItem item) {}

    /**
     * The item's size in bytes as the provider will count it against {@link
     * BatchCapability#maxBytes()}. The default estimates it from the text's UTF-8 length plus a
     * fixed overhead; a provider that knows its encoding should say exactly.
     */
    default long sizeOf(BatchItem item) {
        return Sizes.estimate(item);
    }

    /**
     * Creates one provider batch of these items, all of one kind and one model, and returns its id.
     *
     * @param kind the items' kind
     * @param model the items' model; null when the requests name none (embedding items never do)
     * @param part the items, within this model's limits
     */
    String submit(BatchKind kind, String model, List<BatchItem> part);

    /** How far the provider batch has got. */
    BatchProgress progress(String providerId);

    /** The answered items of an ended provider batch. The caller closes the stream. */
    Stream<BatchResult> results(String providerId);

    /** Asks the provider to stop the batch; items already answered keep their results. */
    void cancel(String providerId);
}
