package io.github.llm4j.batch;

/**
 * How far a batch has got, as the provider reports it. For a batch split into parts, the parts'
 * progress added up; it has ended only when every part has.
 *
 * @param ended whether the batch has finished (every item has its result, or the batch was
 *     cancelled or expired)
 * @param queued items not yet started
 * @param running items being processed
 * @param succeeded items answered
 * @param failed items that failed
 * @param expired items that expired
 * @param cancelled items cancelled
 */
public record BatchProgress(
        boolean ended,
        int queued,
        int running,
        int succeeded,
        int failed,
        int expired,
        int cancelled) {

    /** Refuses negative counts. */
    public BatchProgress {
        if (queued < 0
                || running < 0
                || succeeded < 0
                || failed < 0
                || expired < 0
                || cancelled < 0) {
            throw new IllegalArgumentException("batch progress counts cannot be negative");
        }
    }

    /** This progress and another part's, added up. */
    public BatchProgress plus(BatchProgress other) {
        return new BatchProgress(
                ended && other.ended,
                queued + other.queued,
                running + other.running,
                succeeded + other.succeeded,
                failed + other.failed,
                expired + other.expired,
                cancelled + other.cancelled);
    }

    /** Every item counted. */
    public int total() {
        return queued + running + succeeded + failed + expired + cancelled;
    }
}
