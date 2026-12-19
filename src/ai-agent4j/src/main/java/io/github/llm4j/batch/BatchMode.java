package io.github.llm4j.batch;

/** How a batch runs. */
public enum BatchMode {
    /** Through the provider's own batch API, at its batch price. */
    NATIVE,
    /**
     * As ordinary calls on a bounded pool in this process, at the standard price. Only when the
     * caller opted in with {@link Batches.Fallback#CONCURRENT}.
     */
    CONCURRENT
}
