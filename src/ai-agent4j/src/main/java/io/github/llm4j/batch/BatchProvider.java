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
     * Called once with every item of a native batch, after each has passed {@link #check} and
     * before the first part is sent. A wrapper that must hold something for the whole batch takes
     * it here, such as a budget's reservation, and throws to refuse the whole batch with nothing
     * sent. A wrapper calls its delegate's {@code prepare} too, and gives back what it holds if
     * that throws. The default holds nothing.
     *
     * @return what was taken; {@link Batches} abandons it when the batch is not sent after all (a
     *     part was refused and the accepted parts were cancelled)
     */
    default Prepared prepare(BatchKind kind, List<BatchItem> items) {
        return Prepared.NOTHING;
    }

    /** What {@link #prepare} took for a batch, to be given back if the batch is not sent. */
    @FunctionalInterface
    interface Prepared {
        /** Holds nothing. */
        Prepared NOTHING = () -> {};

        /** Gives back what was taken; called at most once. */
        void abandon();
    }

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
     * @param tag the caller's label for the batch, or null: a provider that can store a label puts
     *     it there, so the batch can be found again with {@link #find} after a crash between the
     *     submit and the caller saving its id
     */
    String submit(BatchKind kind, String model, List<BatchItem> part, String tag);

    /** How far the provider batch has got. */
    BatchProgress progress(String providerId);

    /** The answered items of an ended provider batch. The caller closes the stream. */
    Stream<BatchResult> results(String providerId);

    /** Asks the provider to stop the batch; items already answered keep their results. */
    void cancel(String providerId);

    /**
     * Looks for the provider batches submitted with this tag, for a caller that crashed between a
     * submit and saving its id (R13). The default cannot tell: {@link Lookup.Unknown}. A provider
     * answers {@link Lookup.Absent} only when it has looked and is sure, because that lets the
     * caller submit again.
     */
    default Lookup find(String tag) {
        return Lookup.UNKNOWN;
    }

    /** What {@link #find} learned. */
    sealed interface Lookup {
        /** The answer of a provider that cannot look a batch up by its tag. */
        Lookup UNKNOWN = new Unknown();

        /** The answer of a provider that looked and found nothing with the tag. */
        Lookup ABSENT = new Absent();

        /**
         * Batches with the tag were found.
         *
         * @param providerIds their ids, oldest first
         */
        record Found(List<String> providerIds) implements Lookup {
            /** Copies the ids and refuses an empty list. */
            public Found {
                providerIds = List.copyOf(providerIds);
                if (providerIds.isEmpty())
                    throw new IllegalArgumentException("a found lookup names at least one batch");
            }
        }

        /** No batch has the tag; the provider is sure. */
        record Absent() implements Lookup {}

        /** The provider cannot tell. */
        record Unknown() implements Lookup {}
    }
}
