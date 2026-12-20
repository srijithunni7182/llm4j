package io.github.llm4j.batch;

import io.github.llm4j.exception.LLMException;

/**
 * The provider answered in a way the batch contract does not allow: a result for an id that was
 * never sent, or two results for one id. Never turned into a result.
 */
public class BatchProtocolException extends LLMException {

    /** With a message that names the provider and the id. */
    public BatchProtocolException(String message) {
        super(message);
    }
}
