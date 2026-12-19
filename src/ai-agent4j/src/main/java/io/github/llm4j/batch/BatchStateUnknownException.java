package io.github.llm4j.batch;

import io.github.llm4j.exception.LLMException;

/**
 * A batch may already have been submitted, and llm4j cannot tell, so it refuses to submit it again
 * (R13). It happens when a process stopped between submitting a batch and saving its id, and the
 * provider cannot be asked whether a batch with the recorded tag exists, or when a checkpoint holds
 * a batch for other work. Nothing was sent. Check the provider's console, then restart the batch
 * deliberately ({@link Batches#restart}).
 */
public class BatchStateUnknownException extends LLMException {

    /** With a message that says what is unknown and how to settle it. */
    public BatchStateUnknownException(String message) {
        super(message);
    }
}
