package io.github.llm4j.agent.rag.embedding;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.EmbeddingItem;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.http.HttpClientWrapper;
import io.github.llm4j.provider.openai.OpenAiStyleBatches;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import okhttp3.Headers;

/**
 * OpenAI's embeddings ({@code POST <base>/embeddings}), or those of any server that speaks the same
 * API at another base URL. {@link #embedBatch(List)} sends the texts as one array in one ordinary
 * call; {@link #batchProvider()} offers OpenAI's asynchronous batch API for {@link
 * io.github.llm4j.batch.Batches}, but only when declared with {@link Builder#batch}, since no real
 * batch has been recorded against it yet (decisions B6 and B7).
 *
 * <p>The key comes from the configuration and is resolved for the request's host on every call.
 */
public final class OpenAiEmbeddingProvider implements EmbeddingProvider {

    /** OpenAI's address. */
    public static final String OPENAI_BASE_URL = "https://api.openai.com/v1";

    /** The model used when the builder names none. */
    public static final String DEFAULT_MODEL = "text-embedding-3-small";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Integer> KNOWN_DIMENSIONS =
            Map.of(
                    "text-embedding-3-small", 1536,
                    "text-embedding-3-large", 3072,
                    "text-embedding-ada-002", 1536);

    private final LLMConfig config;
    private final HttpClientWrapper http;
    private final String baseUrl;
    private final String model;
    private final int dimensions;
    private final boolean sendDimensions;
    private final BatchCapability batch;

    private OpenAiEmbeddingProvider(Builder b, HttpClientWrapper http) {
        this.config = b.config;
        this.http = http;
        String url = b.config.getBaseUrl() != null ? b.config.getBaseUrl() : OPENAI_BASE_URL;
        this.baseUrl = url.replaceAll("/+$", "");
        this.model = b.model;
        Integer known = KNOWN_DIMENSIONS.get(b.model);
        if (b.dimensions == null && known == null) {
            throw new IllegalArgumentException(
                    "the dimensions of model " + b.model + " are not known: set dimensions(n)");
        }
        this.dimensions = b.dimensions != null ? b.dimensions : known;
        this.sendDimensions = b.dimensions != null && !b.dimensions.equals(known);
        this.batch = b.batch;
    }

    /** A builder for this configuration (its base URL, key and HTTP settings). */
    public static Builder builder(LLMConfig config) {
        return new Builder(config);
    }

    @Override
    public float[] embed(String text) {
        return embedBatch(List.of(text)).get(0);
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        Objects.requireNonNull(texts, "texts");
        if (texts.isEmpty()) return List.of();
        ObjectNode body = request();
        ArrayNode input = body.putArray("input");
        texts.forEach(t -> input.add(Objects.requireNonNull(t, "a text is null")));
        JsonNode reply = parse(http.post(baseUrl + "/embeddings", body.toString(), headers()));
        JsonNode data = reply.path("data");
        if (!data.isArray() || data.size() != texts.size()) {
            throw new ProviderException(
                    "openai", "expected " + texts.size() + " embeddings, got " + data.size());
        }
        float[][] out = new float[texts.size()][];
        for (JsonNode item : data) {
            int index = item.path("index").asInt(-1);
            if (index < 0 || index >= out.length || out[index] != null) {
                throw new ProviderException("openai", "an embedding had an unexpected index");
            }
            out[index] = vector(item.path("embedding"));
        }
        return List.of(out);
    }

    @Override
    public int getDimensions() {
        return dimensions;
    }

    /**
     * OpenAI's batch API on {@code /embeddings}, when declared with {@link Builder#batch}; empty
     * otherwise, and then {@link io.github.llm4j.batch.Batches} refuses or falls back to {@link
     * #embedBatch(List)} as the caller chose.
     */
    @Override
    public Optional<BatchProvider> batchProvider() {
        if (!batch.supported()) return Optional.empty();
        return Optional.of(
                new OpenAiStyleBatches(
                        "openai",
                        baseUrl,
                        "/embeddings",
                        new Codec(),
                        m -> m == null || m.equals(model) ? batch : BatchCapability.NONE,
                        http,
                        this::headers,
                        false));
    }

    private ObjectNode request() {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", model);
        if (sendDimensions) body.put("dimensions", dimensions);
        return body;
    }

    private float[] vector(JsonNode embedding) {
        if (!embedding.isArray() || embedding.size() != dimensions) {
            throw new ProviderException(
                    "openai",
                    "expected an embedding of " + dimensions + " numbers, got " + embedding.size());
        }
        float[] v = new float[embedding.size()];
        for (int i = 0; i < v.length; i++) v[i] = (float) embedding.get(i).asDouble();
        return v;
    }

    private Headers headers() {
        Headers.Builder h = new Headers.Builder().add("Content-Type", "application/json");
        if (config.hasApiKey()) {
            h.add("Authorization", "Bearer " + config.requireApiKey("openai", baseUrl));
        }
        return h.build();
    }

    private static JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new ProviderException("openai", "could not read the embeddings reply", e);
        }
    }

    /** One text per line, read back as one vector. */
    private final class Codec implements OpenAiStyleBatches.LineCodec {
        @Override
        public BatchKind kind() {
            return BatchKind.EMBEDDING;
        }

        @Override
        public String body(BatchItem item, String requestedModel) {
            if (!(item instanceof EmbeddingItem text)) {
                throw new InvalidRequestException("only embedding items go to /embeddings");
            }
            ObjectNode body = request();
            body.put("input", text.text());
            return body.toString();
        }

        @Override
        public BatchResult read(String id, JsonNode body, String requestedModel) {
            JsonNode data = body.path("data");
            if (!data.isArray() || data.size() != 1) {
                throw new ProviderException("openai", "expected one embedding for item " + id);
            }
            return new BatchResult.Embedded(id, vector(data.get(0).path("embedding")));
        }
    }

    /** Settings for an {@link OpenAiEmbeddingProvider}. */
    public static final class Builder {
        private final LLMConfig config;
        private String model = DEFAULT_MODEL;
        private Integer dimensions;
        private BatchCapability batch = BatchCapability.NONE;
        private HttpClientWrapper http;

        private Builder(LLMConfig config) {
            this.config = Objects.requireNonNull(config, "config");
        }

        /** The embedding model; {@value OpenAiEmbeddingProvider#DEFAULT_MODEL} by default. */
        public Builder model(String model) {
            if (model == null || model.isBlank()) throw new IllegalArgumentException("model");
            this.model = model;
            return this;
        }

        /**
         * The vector size. Needed for a model whose size is not known here; for OpenAI's {@code
         * text-embedding-3-*} models a smaller size is sent as {@code dimensions} and the server
         * shortens the vectors.
         */
        public Builder dimensions(int dimensions) {
            if (dimensions < 1) throw new IllegalArgumentException("dimensions must be positive");
            this.dimensions = dimensions;
            return this;
        }

        /**
         * Declares that the server takes OpenAI's batch format for embeddings with these limits
         * (decision B7). {@link io.github.llm4j.batch.BatchLimits#OPENAI} holds OpenAI's documented
         * limits.
         */
        public Builder batch(BatchCapability capability) {
            this.batch = capability == null ? BatchCapability.NONE : capability;
            return this;
        }

        /** The HTTP layer to share; a new one from the configuration by default. */
        public Builder http(HttpClientWrapper http) {
            this.http = Objects.requireNonNull(http, "http");
            return this;
        }

        /** The provider. */
        public OpenAiEmbeddingProvider build() {
            return new OpenAiEmbeddingProvider(
                    this, http != null ? http : new HttpClientWrapper(config));
        }
    }
}
