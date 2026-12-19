package io.github.llm4j.batch;

import io.github.llm4j.exception.LLMException;

/**
 * The provider refused a part of a split batch after earlier parts were accepted. The accepted
 * parts were cancelled; a cancel that failed is attached as a suppressed exception.
 */
public class BatchSubmissionException extends LLMException {

    /** With a message saying which part failed and what was undone, and the provider's error. */
    public BatchSubmissionException(String message, Throwable cause) {
        super(message, cause);
    }
}
