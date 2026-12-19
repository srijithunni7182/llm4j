package io.github.llm4j.batch;

/**
 * Hears what a batch does, with numbers a person can act on and never an item's text. Every method
 * does nothing by default. A listener that throws is logged and does not stop the batch.
 */
public interface BatchListener {

    /** A listener that hears nothing. */
    BatchListener NONE = new BatchListener() {};

    /** The batch was accepted (every part, for a split batch). */
    default void submitted(BatchHandle handle) {}

    /** The batch runs as ordinary calls, and why; heard before {@link #submitted}. */
    default void fallback(String reason) {}

    /** The provider reported progress. */
    default void progress(BatchHandle handle, BatchProgress progress) {}

    /** The results were read; {@code counts} counts each kind of result. */
    default void ended(BatchHandle handle, BatchProgress counts) {}
}
