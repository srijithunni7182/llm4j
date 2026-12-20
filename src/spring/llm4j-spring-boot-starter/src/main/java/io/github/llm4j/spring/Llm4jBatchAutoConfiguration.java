package io.github.llm4j.spring;

import io.github.llm4j.LLMClient;
import io.github.llm4j.audit.AuditLogger;
import io.github.llm4j.batch.BatchListener;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.ratelimit.Sleeper;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * A {@link Batches} bean, only when {@code llm4j.batch.enabled=true} (docs/specs 38-batch-requests,
 * R16 and R18). It is built on the {@link LLMClient} bean, the same chain a call goes through, so
 * masking, budgets and the secret store apply to a batch as they do to a call. A wrapper that does
 * not know batches (a router, or a customizer that keeps the default) hides the provider's batch
 * API, and the batch then takes the configured fallback or is refused. With an {@link AuditLogger}
 * bean, submit, cancel and end are audited, with counts and ids and never an item's text.
 */
@AutoConfiguration(after = Llm4jClientsAutoConfiguration.class)
@ConditionalOnProperty(prefix = "llm4j", name = "enabled", matchIfMissing = true)
public class Llm4jBatchAutoConfiguration {

    /**
     * The settings and the bean, registered only when batches are asked for, so a context that does
     * not ask holds nothing of this (the starter's zero-magic rule).
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "llm4j.batch", name = "enabled", havingValue = "true")
    @EnableConfigurationProperties(Llm4jBatchProperties.class)
    static class Enabled {

        private static final Duration DEFAULT_POLL_FIRST = Duration.ofSeconds(30);
        private static final Duration DEFAULT_POLL_MAX = Duration.ofMinutes(5);

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnBean(LLMClient.class)
        Batches llm4jBatches(
                LLMClient client,
                Llm4jBatchProperties properties,
                ObjectProvider<AuditLogger> audit,
                ObjectProvider<BatchListener> listener,
                ObjectProvider<Clock> clock,
                ObjectProvider<Sleeper> sleeper) {
            Batches.Builder b = Batches.builder(client).fallback(fallback(properties.fallback()));
            try {
                if (properties.concurrency() != null) b.concurrency(properties.concurrency());
                if (properties.pollFirst() != null || properties.pollMax() != null) {
                    Duration first =
                            properties.pollFirst() == null
                                    ? DEFAULT_POLL_FIRST
                                    : properties.pollFirst();
                    Duration max =
                            properties.pollMax() == null
                                    ? first.compareTo(DEFAULT_POLL_MAX) > 0
                                            ? first
                                            : DEFAULT_POLL_MAX
                                    : properties.pollMax();
                    b.pollEvery(first, max);
                }
            } catch (IllegalArgumentException e) {
                throw new Llm4jConfigurationException(
                        "llm4j.batch: " + e.getMessage(),
                        "Set llm4j.batch.concurrency to 1 to 64, and llm4j.batch.poll-first to a"
                                + " positive duration no longer than llm4j.batch.poll-max.");
            }
            audit.ifAvailable(b::auditLogger);
            listener.ifAvailable(b::listener);
            clock.ifAvailable(b::clock);
            sleeper.ifAvailable(b::sleeper);
            return b.build();
        }
    }

    private static Batches.Fallback fallback(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (v.equals("refuse")) return Batches.Fallback.REFUSE;
        if (v.equals("concurrent")) return Batches.Fallback.CONCURRENT;
        throw new Llm4jConfigurationException(
                "llm4j.batch.fallback=" + value + " is not known",
                "Use refuse (nothing is sent when the provider cannot batch) or concurrent"
                        + " (ordinary calls at the standard price).");
    }
}
