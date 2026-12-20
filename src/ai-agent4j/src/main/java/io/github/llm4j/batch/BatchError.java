package io.github.llm4j.batch;

import io.github.llm4j.telemetry.ErrorCategory;
import java.util.Objects;

/**
 * Why one item failed: a category from the shared vocabulary and the provider's or the call's
 * message. Never holds a key.
 *
 * @param category what kind of failure it was
 * @param message what the provider or the call said
 */
public record BatchError(ErrorCategory category, String message) {

    /** Checks both parts. */
    public BatchError {
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(message, "message");
    }
}
