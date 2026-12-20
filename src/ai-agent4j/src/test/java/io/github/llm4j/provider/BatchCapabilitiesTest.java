package io.github.llm4j.provider;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.provider.openai.Dialect;
import org.junit.jupiter.api.Test;

/** R22: what a provider kind batches, read offline as the provider would build it. */
class BatchCapabilitiesTest {

    @Test
    void answersWhatTheKindsDialectDeclaresForTheModel() {
        assertThat(BatchCapabilities.of("openai", "gpt-4o-mini"))
                .isEqualTo(Dialect.OPENAI.batchCapability("gpt-4o-mini"));
        assertThat(BatchCapabilities.of("xai", "grok-4"))
                .isEqualTo(Dialect.XAI.batchCapability("grok-4"));
    }

    @Test
    void aKindWithNoDefaultBatchSettingCannotBatch() {
        assertThat(BatchCapabilities.of("anthropic", "claude-x")).isEqualTo(BatchCapability.NONE);
        assertThat(BatchCapabilities.of("gemini", "gemini-x")).isEqualTo(BatchCapability.NONE);
        assertThat(BatchCapabilities.of("ollama", "llama3")).isEqualTo(BatchCapability.NONE);
        assertThat(BatchCapabilities.of(null, "m")).isEqualTo(BatchCapability.NONE);
    }
}
