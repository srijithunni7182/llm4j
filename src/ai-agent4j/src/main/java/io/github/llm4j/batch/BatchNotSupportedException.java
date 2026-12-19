package io.github.llm4j.batch;

import io.github.llm4j.exception.LLMException;

/**
 * The batch cannot run on the provider's batch API and the caller did not allow the fallback.
 * Nothing was sent.
 */
public class BatchNotSupportedException extends LLMException {

    /** With a message that names the provider and models and says how to allow the fallback. */
    public BatchNotSupportedException(String message) {
        super(message);
    }
}
