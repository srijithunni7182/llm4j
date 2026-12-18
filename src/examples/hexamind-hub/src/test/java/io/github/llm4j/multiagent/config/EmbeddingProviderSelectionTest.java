package io.github.llm4j.multiagent.config;

import io.github.llm4j.agent.rag.embedding.EmbeddingProvider;
import io.github.llm4j.agent.rag.embedding.GeminiEmbeddingProvider;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** A local embedding provider that is missing its model settings falls back to Gemini instead of failing startup. */
class EmbeddingProviderSelectionTest {

    private static EmbeddingProvider select(String type, String onnxModel, String onnxTokenizer, String djlUrl) {
        AgentConfiguration config = new AgentConfiguration();
        ReflectionTestUtils.setField(config, "apiKey", "test-key");
        ReflectionTestUtils.setField(config, "embeddingProviderType", type);
        ReflectionTestUtils.setField(config, "onnxModelPath", onnxModel);
        ReflectionTestUtils.setField(config, "onnxTokenizerPath", onnxTokenizer);
        ReflectionTestUtils.setField(config, "djlModelUrl", djlUrl);
        ReflectionTestUtils.setField(config, "djlEngine", "");
        return config.embeddingProvider(null);
    }

    @Test
    void geminiIsTheDefault() {
        assertThat(select("gemini", "", "", "")).isInstanceOf(GeminiEmbeddingProvider.class);
    }

    @Test
    void onnxWithoutAModelPathFallsBackToGemini() {
        assertThat(select("onnx", "", "tokenizer.json", "")).isInstanceOf(GeminiEmbeddingProvider.class);
    }

    @Test
    void onnxWithoutATokenizerPathFallsBackToGemini() {
        assertThat(select("ONNX", "model.onnx", "", "")).isInstanceOf(GeminiEmbeddingProvider.class);
    }

    @Test
    void djlWithoutAModelUrlFallsBackToGemini() {
        assertThat(select("djl", "", "", "")).isInstanceOf(GeminiEmbeddingProvider.class);
    }
}
