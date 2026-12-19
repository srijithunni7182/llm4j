package io.github.llm4j.batch;

import io.github.llm4j.telemetry.ModelCallEvent;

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

    /**
     * One chat item's result was read, as a call event {@linkplain ModelCallEvent#batched() marked
     * batched}: its start is the submit time, its duration the wait until the result was read, and
     * its cost the charge at the batch price when a budgeted client charged one. Heard once per
     * item, the first time the results are read in this process, and before {@link #ended}.
     */
    default void call(ModelCallEvent event) {}
}
