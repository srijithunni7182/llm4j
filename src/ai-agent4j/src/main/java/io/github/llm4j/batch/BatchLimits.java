package io.github.llm4j.batch;

import java.time.Duration;
import java.time.LocalDate;

/**
 * The batch limits each vendor documents, with the date its documentation was read. A provider
 * offers batches only when one of these is declared to it ({@code withBatch}), or when it has been
 * confirmed by a recorded real batch and the provider declares it itself (decision B6): what a
 * vendor writes is not always what its API does.
 */
public final class BatchLimits {

    private static final LocalDate READ_ON = LocalDate.of(2026, 12, 19);

    /**
     * OpenAI's batch API: up to 50,000 requests and 200 MB in one input file, answered within 24
     * hours, at half the price. Not yet confirmed by a recorded batch.
     */
    public static final BatchCapability OPENAI =
            BatchCapability.of(50_000, 200L * 1024 * 1024, Duration.ofHours(24), READ_ON);

    /**
     * Anthropic's Message Batches: up to 100,000 requests or 256 MB in one batch, answered within
     * 24 hours, at half the price; results are kept 29 days. Not yet confirmed by a recorded batch.
     */
    public static final BatchCapability ANTHROPIC =
            BatchCapability.of(100_000, 256L * 1024 * 1024, Duration.ofHours(24), READ_ON);

    /**
     * Gemini batch mode with inline requests: about 20 MB of requests in one batch, a 24-hour
     * target, and pending jobs expire after 48 hours, at half the price. The item count is not
     * documented; 10,000 keeps the inline answers small. Not yet confirmed by a recorded batch.
     */
    public static final BatchCapability GEMINI =
            BatchCapability.of(10_000, 20L * 1024 * 1024, Duration.ofHours(48), READ_ON);

    /**
     * xAI's batch API for the models it batches: no item limit (over 100,000 may be throttled), 25
     * MB per call that adds requests (so 24 MB per part here), most answers within 24 hours, best
     * effort, at 20% off for the models its pricing page lists.
     */
    public static final BatchCapability XAI =
            BatchCapability.of(10_000, 24L * 1024 * 1024, Duration.ofHours(24), READ_ON);

    private BatchLimits() {}
}
