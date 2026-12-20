package io.github.llm4j.batch;

import io.github.llm4j.exception.LLMException;

/**
 * The provider refused a part of a split batch after earlier parts were accepted. The accepted
 * parts were cancelled; a cancel that failed is attached as a suppressed exception.
 */
public class BatchSubmissionException extends LLMException {

    private final boolean outcomeUnknown;

    /** With a message saying which part failed and what was undone, and the provider's error. */
    public BatchSubmissionException(String message, Throwable cause) {
        this(message, cause, false);
    }

    /**
     * As above, saying whether the failed part may nonetheless have been created at the provider:
     * its reply was lost, or it answered with a server error.
     */
    public BatchSubmissionException(String message, Throwable cause, boolean outcomeUnknown) {
        super(message, cause);
        this.outcomeUnknown = outcomeUnknown;
    }

    /**
     * True when the failed part may exist at the provider (and be billed): the connection failed or
     * the provider answered with a server error. False when it clearly refused the part.
     */
    public boolean outcomeUnknown() {
        return outcomeUnknown;
    }
}
