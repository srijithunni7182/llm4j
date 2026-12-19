package io.github.llm4j.spring;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The {@code llm4j.batch.*} settings: whether the starter offers a {@code Batches} bean, which sends
 * many independent requests as one provider batch at the provider's batch price (docs/specs
 * 38-batch-requests, R16). Off unless {@code enabled} is true, so no bean appears unasked.
 *
 * @param enabled Register a {@code Batches} bean over the {@code LLMClient} bean's chain (budget,
 *     masking and your customizers), so a batch is held to the same rules as a call.
 * @param fallback What happens when the client cannot batch natively: {@code refuse} (the default:
 *     nothing is sent, so nobody pays the full price thinking it is the batch price) or {@code
 *     concurrent} (ordinary calls at the standard price).
 * @param concurrency How many ordinary calls the {@code concurrent} fallback runs at once (1 to 64,
 *     default 4).
 * @param pollFirst The first wait between progress checks (default 30 seconds).
 * @param pollMax The longest wait between progress checks (default 5 minutes).
 */
@ConfigurationProperties(prefix = "llm4j.batch")
public record Llm4jBatchProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("refuse") String fallback,
        Integer concurrency,
        Duration pollFirst,
        Duration pollMax) {}
