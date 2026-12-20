package io.github.llm4j.batch;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Objects;

/**
 * What a provider's batch API takes for one model, recorded from the provider's documentation on a
 * date and answered without a network call. A model nobody recorded is {@link #NONE}: unknown means
 * not supported.
 *
 * @param supported whether the model can be batched natively
 * @param maxItems the most items in one provider batch
 * @param maxBytes the largest provider batch, in bytes as {@link BatchProvider#sizeOf} counts them
 * @param window how long the provider may take before unfinished items expire
 * @param readOn when the documentation these limits come from was read; null only for {@link #NONE}
 */
public record BatchCapability(
        boolean supported, int maxItems, long maxBytes, Duration window, LocalDate readOn) {

    /** Not supported. */
    public static final BatchCapability NONE =
            new BatchCapability(false, 0, 0, Duration.ZERO, null);

    /** Checks that a supported capability has limits and a date. */
    public BatchCapability {
        Objects.requireNonNull(window, "window");
        if (supported) {
            if (maxItems < 1)
                throw new IllegalArgumentException("maxItems must be at least 1, got " + maxItems);
            if (maxBytes < 1)
                throw new IllegalArgumentException("maxBytes must be at least 1, got " + maxBytes);
            if (window.isZero() || window.isNegative()) {
                throw new IllegalArgumentException("window must be positive, got " + window);
            }
            Objects.requireNonNull(
                    readOn, "readOn: the date the provider's documentation was read");
        }
    }

    /** A supported capability with these limits, read from the documentation on {@code readOn}. */
    public static BatchCapability of(
            int maxItems, long maxBytes, Duration window, LocalDate readOn) {
        return new BatchCapability(true, maxItems, maxBytes, window, readOn);
    }
}
