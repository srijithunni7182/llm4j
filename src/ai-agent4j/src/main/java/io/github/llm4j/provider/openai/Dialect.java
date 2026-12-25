package io.github.llm4j.provider.openai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * How a vendor's chat-completions API differs from the plain protocol: where to call, how to
 * authenticate, which field limits the output, where reasoning text comes back, what static fields
 * every request carries, and which hosts a secret may be sent to. It is data, not a subclass, so a
 * new vendor is a constant (or a {@link #builder}) and a recorded fixture, and {@link
 * OpenAiCompatibleProvider} never names a vendor. Differences between one vendor's models are in
 * {@link ModelTraits}.
 *
 * <p>The built-ins are {@link #OPENAI}, {@link #XAI}, {@link #KIMI}, {@link #QWEN}, {@link
 * #SARVAM}, {@link #PERPLEXITY_ROUTER} and {@link #GENERIC}, which has no base URL of its own: give
 * it one (and, for gateways that want it, another header name or fixed query parameters) to reach
 * DeepSeek, Groq, Together, vLLM, LM Studio and the like.
 */
public final class Dialect {

    private final String name;
    private final String defaultBaseUrl;
    private final String chatPath;
    private final String modelsPath;
    private final String maxTokensField;
    private final String authHeader;
    private final String authScheme;
    private final boolean keyRequired;
    private final boolean toolCalling;
    private final boolean streamUsage;
    private final boolean thinkTags;
    private final List<String> reasoningFields;
    private final Map<String, Object> extraRequest;
    private final Map<String, String> queryParams;
    private final String keyEnv;
    private final String baseUrlEnv;
    private final List<String> hosts;
    private final Function<String, ModelTraits> traits;
    private final String fallbackModel;
    private final java.util.regex.Pattern structuredOutputModels;
    private final Map<io.github.llm4j.model.MediaKind, java.util.regex.Pattern> mediaModels;
    private final io.github.llm4j.batch.BatchCapability batchCapability;
    private final BatchFormat batchFormat;
    private final java.util.regex.Pattern batchModels;
    private final RetiredModels retiredModels;

    /** How a server takes a batch. */
    public enum BatchFormat {
        /**
         * OpenAI's: one JSONL file uploaded to {@code /files}, run by {@code /batches}, answered in
         * result files.
         */
        FILES,
        /**
         * A batch created empty, its requests added to {@code /batches/{id}/requests}, its answers
         * paged from {@code /batches/{id}/results}.
         */
        REQUESTS
    }

    private Dialect(Builder b) {
        this.name = Objects.requireNonNull(b.name, "name cannot be null");
        this.defaultBaseUrl = b.defaultBaseUrl;
        this.chatPath = b.chatPath;
        this.modelsPath = b.modelsPath;
        this.maxTokensField = b.maxTokensField;
        this.authHeader = b.authHeader;
        this.authScheme = b.authScheme;
        this.keyRequired = b.keyRequired;
        this.toolCalling = b.toolCalling;
        this.streamUsage = b.streamUsage;
        this.thinkTags = b.thinkTags;
        this.reasoningFields = List.copyOf(b.reasoningFields);
        this.extraRequest = Map.copyOf(b.extraRequest);
        this.queryParams = Map.copyOf(b.queryParams);
        this.keyEnv = b.keyEnv;
        this.baseUrlEnv = b.baseUrlEnv;
        this.hosts = List.copyOf(b.hosts);
        this.traits = b.traits;
        this.fallbackModel = b.fallbackModel;
        this.structuredOutputModels = b.structuredOutputModels;
        this.mediaModels = Map.copyOf(b.mediaModels);
        this.batchCapability = b.batchCapability;
        this.batchFormat = b.batchFormat;
        this.batchModels = b.batchModels;
        this.retiredModels = b.retiredModels;
    }

    /**
     * What this server accepts in a batch for {@code model}: {@link #batchCapability()} when the
     * model is one the dialect batches (every model unless a pattern was declared), {@link
     * io.github.llm4j.batch.BatchCapability#NONE} otherwise.
     */
    public io.github.llm4j.batch.BatchCapability batchCapability(String model) {
        if (batchModels == null) return batchCapability;
        return model != null && batchModels.matcher(model).matches()
                ? batchCapability
                : io.github.llm4j.batch.BatchCapability.NONE;
    }

    /** How this server takes a batch; {@link BatchFormat#FILES} unless declared otherwise. */
    public BatchFormat batchFormat() {
        return batchFormat;
    }

    /**
     * What this server accepts in OpenAI's batch format (files and {@code /batches}), for every
     * model; {@link io.github.llm4j.batch.BatchCapability#NONE} (the default) when nobody declared
     * it, and then a batch runs as ordinary calls only if the caller opts in.
     */
    public io.github.llm4j.batch.BatchCapability batchCapability() {
        return batchCapability;
    }

    /**
     * The provider name ({@code openai}, {@code xai}, …) as {@link
     * io.github.llm4j.provider.LLMProvider#getProviderName()} reports it.
     */
    public String name() {
        return name;
    }

    /**
     * Where the vendor's API lives, or null when there is none (the generic dialect needs a
     * configured base URL).
     */
    public String defaultBaseUrl() {
        return defaultBaseUrl;
    }

    /**
     * The path appended to the base URL for a chat request, for example {@code /chat/completions}.
     */
    public String chatPath() {
        return chatPath;
    }

    /**
     * The path that lists the vendor's models, for example {@code /models}, or null when the vendor
     * has no such endpoint.
     */
    public String modelsPath() {
        return modelsPath;
    }

    /**
     * The request field that limits the output: {@code max_tokens}, or {@code
     * max_completion_tokens} where the vendor has moved to it.
     */
    public String maxTokensField() {
        return maxTokensField;
    }

    /** The header that carries the key, {@code Authorization} by default. */
    public String authHeader() {
        return authHeader;
    }

    /**
     * What goes before the key in that header: {@code Bearer } by default, empty for a bare key.
     */
    public String authScheme() {
        return authScheme;
    }

    /**
     * Whether a call without a key is refused (true for the hosted vendors; false for gateways such
     * as a local vLLM).
     */
    public boolean keyRequired() {
        return keyRequired;
    }

    /** Whether the vendor's models take native tool definitions and return tool calls. */
    public boolean toolCalling() {
        return toolCalling;
    }

    /** Whether a streamed request asks for token usage ({@code stream_options.include_usage}). */
    public boolean streamUsage() {
        return streamUsage;
    }

    /**
     * Whether models may write their reasoning into the answer as a leading {@code <think>} block,
     * which is then removed.
     */
    public boolean thinkTags() {
        return thinkTags;
    }

    /**
     * The response fields that hold the model's reasoning, in order of preference ({@code
     * reasoning_content}, …). Never part of the answer.
     */
    public List<String> reasoningFields() {
        return reasoningFields;
    }

    /**
     * Fields added to every request body, for example a vendor option that has no portable
     * equivalent.
     */
    public Map<String, Object> extraRequest() {
        return extraRequest;
    }

    /** Query parameters added to every request URL (an API version, say). */
    public Map<String, String> queryParams() {
        return queryParams;
    }

    /**
     * The environment variable that holds the API key, for configuration layers that read one (for
     * example {@code OPENAI_API_KEY}).
     */
    public String keyEnv() {
        return keyEnv;
    }

    /** The environment variable that overrides the base URL. */
    public String baseUrlEnv() {
        return baseUrlEnv;
    }

    /**
     * The hosts a stored secret for this vendor may be sent to (the host binding offered when the
     * secret is created).
     */
    public List<String> hosts() {
        return hosts;
    }

    /**
     * What the named model accepts; {@link ModelTraits#DEFAULT} for a name nothing is known about.
     */
    public ModelTraits traits(String model) {
        ModelTraits t = traits.apply(model);
        return t == null ? ModelTraits.DEFAULT : t;
    }

    /**
     * Whether {@code model} accepts a JSON-Schema response format, from the patterns recorded for
     * this vendor; {@link io.github.llm4j.model.StructuredOutput#NONE} for a model nobody recorded.
     */
    public io.github.llm4j.model.StructuredOutput structuredOutput(String model) {
        return model != null
                        && structuredOutputModels != null
                        && structuredOutputModels.matcher(model).matches()
                ? io.github.llm4j.model.StructuredOutput.JSON_SCHEMA
                : io.github.llm4j.model.StructuredOutput.NONE;
    }

    /**
     * The kinds of media {@code model} takes, from the patterns recorded for this vendor; {@link
     * io.github.llm4j.model.MediaCapabilities#NONE} for a model nobody recorded.
     */
    public io.github.llm4j.model.MediaCapabilities mediaCapabilities(String model) {
        if (model == null) return io.github.llm4j.model.MediaCapabilities.NONE;
        java.util.EnumSet<io.github.llm4j.model.MediaKind> kinds =
                java.util.EnumSet.noneOf(io.github.llm4j.model.MediaKind.class);
        mediaModels.forEach(
                (kind, pattern) -> {
                    if (pattern.matcher(model).matches()) kinds.add(kind);
                });
        return kinds.isEmpty()
                ? io.github.llm4j.model.MediaCapabilities.NONE
                : io.github.llm4j.model.MediaCapabilities.of(
                        kinds.iterator().next(),
                        kinds.toArray(new io.github.llm4j.model.MediaKind[0]));
    }

    /**
     * The model used when neither the request nor the configuration names one; null when there is
     * no sensible default.
     */
    public String fallbackModel() {
        return fallbackModel;
    }

    /**
     * The retirement of {@code model} when the vendor has shut it down ({@code gpt-5-mini} on
     * OpenAI), so that a call fails naming the replacement; empty for a model still served, and
     * always for a dialect with no list (the generic one).
     */
    public java.util.Optional<RetiredModel> retirement(String model) {
        return retiredModels.find(model);
    }

    /** The vendor's retired models; {@link RetiredModels#NONE} when none were declared. */
    RetiredModels retiredModels() {
        return retiredModels;
    }

    /**
     * A builder holding everything of this dialect, to derive a variant (another base URL, header
     * or query parameters).
     */
    public Builder toBuilder() {
        return new Builder(name)
                .defaultBaseUrl(defaultBaseUrl)
                .chatPath(chatPath)
                .modelsPath(modelsPath)
                .maxTokensField(maxTokensField)
                .authHeader(authHeader, authScheme)
                .keyRequired(keyRequired)
                .toolCalling(toolCalling)
                .streamUsage(streamUsage)
                .thinkTags(thinkTags)
                .reasoningFields(reasoningFields)
                .extraRequest(extraRequest)
                .queryParams(queryParams)
                .keyEnv(keyEnv)
                .baseUrlEnv(baseUrlEnv)
                .hosts(hosts)
                .traits(traits)
                .fallbackModel(fallbackModel)
                .structuredOutputModels(structuredOutputModels)
                .copyMediaModels(mediaModels)
                .batch(batchCapability, batchFormat, batchModels)
                .retiredModels(retiredModels);
    }

    /**
     * The generic dialect with the key sent in a header of another name, as some gateways expect
     * ({@code api-key}, {@code x-api-key}).
     */
    public Dialect withAuthHeader(String header, String scheme) {
        return toBuilder().authHeader(header, scheme).build();
    }

    /**
     * This dialect with fixed query parameters on every request, for example {@code api-version}.
     */
    public Dialect withQueryParams(Map<String, String> params) {
        return toBuilder().queryParams(params).build();
    }

    /**
     * This dialect, declaring that the server accepts OpenAI's batch format with these limits
     * (decision B7): {@code Dialect.OPENAI.withBatch(BatchLimits.OPENAI)}.
     */
    public Dialect withBatch(io.github.llm4j.batch.BatchCapability capability) {
        return toBuilder().batch(capability).build();
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    @Override
    public String toString() {
        return "Dialect{" + name + "}";
    }

    // ── the built-in vendors ────────────────────────────────────────────────────────────────

    /** OpenAI chat completions. */
    public static final Dialect OPENAI =
            builder("openai")
                    .defaultBaseUrl("https://api.openai.com/v1")
                    .maxTokensField("max_completion_tokens")
                    .keyEnv("OPENAI_API_KEY")
                    .baseUrlEnv("OPENAI_BASE_URL")
                    .hosts(List.of("api.openai.com"))
                    .traits(ModelTraits::openai)
                    .retiredModels(RetiredModels.OPENAI)
                    // gpt-4o and later, o1/o3/o4 (docs: structured outputs); not gpt-4-turbo,
                    // gpt-3.5 or gpt-oss
                    .structuredOutputModels(
                            java.util.regex.Pattern.compile(
                                    "^(?:gpt-(?:4o|4\\.1|[5-9])|o[134])(?:[-.].*)?$"))
                    .mediaModels(io.github.llm4j.model.MediaKind.IMAGE, MediaModels.OPENAI_SEES)
                    .mediaModels(io.github.llm4j.model.MediaKind.DOCUMENT, MediaModels.OPENAI_SEES)
                    .mediaModels(io.github.llm4j.model.MediaKind.AUDIO, MediaModels.OPENAI_HEARS)
                    .build();

    /** xAI (Grok) chat completions. */
    public static final Dialect XAI =
            builder("xai")
                    .defaultBaseUrl("https://api.x.ai/v1")
                    .maxTokensField("max_completion_tokens")
                    .keyEnv("XAI_API_KEY")
                    .baseUrlEnv("XAI_BASE_URL")
                    .hosts(List.of("api.x.ai"))
                    .traits(ModelTraits::xai)
                    // the Grok 4 family (docs: structured outputs with tools is Grok 4 only)
                    .structuredOutputModels(java.util.regex.Pattern.compile("^grok-4(?:[-.].*)?$"))
                    .mediaModels(io.github.llm4j.model.MediaKind.IMAGE, MediaModels.XAI_SEES)
                    // switched on after a recorded batch (2026-12-19, grok-4.20-0309-non-reasoning,
                    // fixtures providers/xai/batch-*.fixture); only the Grok 4 family is declared
                    .batch(
                            io.github.llm4j.batch.BatchLimits.XAI,
                            BatchFormat.REQUESTS,
                            java.util.regex.Pattern.compile("^grok-4(?:[-.].*)?$"))
                    .build();

    /** Moonshot's Kimi chat completions (preview: documentation-derived fixtures only). */
    public static final Dialect KIMI =
            builder("kimi")
                    .defaultBaseUrl("https://api.moonshot.ai/v1")
                    .maxTokensField("max_completion_tokens")
                    .keyEnv("MOONSHOT_API_KEY")
                    .baseUrlEnv("MOONSHOT_BASE_URL")
                    .hosts(List.of("api.moonshot.ai"))
                    .traits(ModelTraits::kimi)
                    .mediaModels(io.github.llm4j.model.MediaKind.IMAGE, MediaModels.KIMI_SEES)
                    .build();

    /**
     * Alibaba's Qwen through DashScope's compatible mode (preview: documentation-derived fixtures
     * only).
     */
    public static final Dialect QWEN =
            builder("qwen")
                    .defaultBaseUrl("https://dashscope-intl.aliyuncs.com/compatible-mode/v1")
                    .maxTokensField("max_tokens")
                    .keyEnv("DASHSCOPE_API_KEY")
                    .baseUrlEnv("DASHSCOPE_BASE_URL")
                    .hosts(List.of("dashscope-intl.aliyuncs.com", "dashscope.aliyuncs.com"))
                    .traits(ModelTraits::qwen)
                    .mediaModels(io.github.llm4j.model.MediaKind.IMAGE, MediaModels.QWEN_SEES)
                    .build();

    /**
     * Perplexity's Orchestrator API, an OpenAI chat-completions gateway in private preview
     * (documentation-derived, no live fixtures).
     */
    public static final Dialect PERPLEXITY_ROUTER =
            builder("perplexity-router")
                    .defaultBaseUrl("https://api.perplexity.ai/router/v1")
                    .maxTokensField("max_tokens")
                    .keyEnv("PERPLEXITY_API_KEY")
                    .baseUrlEnv("PERPLEXITY_ROUTER_BASE_URL")
                    .modelsPath(null)
                    .hosts(List.of("api.perplexity.ai"))
                    .build();

    /**
     * Sarvam AI's chat completions (V2), which serves Sarvam's own {@code sarvam-105b} and the
     * open-weight models of its Token Factory ({@code glm5.3}, {@code gemma4}, {@code
     * deepseekv4.1-flash-1017}, {@code kimi-k3.1-pro}, {@code qwen38-27b}, …) on the same key. The
     * base URL is the host ({@code https://api.sarvam.ai}) and the version is in the path, so a
     * {@code SARVAM_BASE_URL} written for the older V1 provider still works. Its fixtures are
     * recorded from the real API.
     */
    public static final Dialect SARVAM =
            builder("sarvam")
                    .defaultBaseUrl("https://api.sarvam.ai")
                    .chatPath("/v2/chat/completions")
                    .modelsPath("/v2/models")
                    .maxTokensField("max_tokens")
                    .authHeader("api-subscription-key", "")
                    .thinkTags(true)
                    .keyEnv("SARVAM_API_KEY")
                    .baseUrlEnv("SARVAM_BASE_URL")
                    .hosts(List.of("api.sarvam.ai"))
                    .traits(ModelTraits::sarvam)
                    .fallbackModel("sarvam-105b")
                    .structuredOutputModels(MediaModels.SARVAM_CHAT)
                    .mediaModels(io.github.llm4j.model.MediaKind.IMAGE, MediaModels.SARVAM_SEES)
                    .build();

    /**
     * Any OpenAI-style server (DeepSeek, Groq, Together, vLLM, LM Studio, …): give it a base URL;
     * the key is optional.
     */
    public static final Dialect GENERIC =
            builder("openai-compatible")
                    .maxTokensField("max_tokens")
                    .keyRequired(false)
                    .thinkTags(true)
                    .reasoningFields(List.of("reasoning_content", "reasoning"))
                    .keyEnv("OPENAI_COMPATIBLE_API_KEY")
                    .baseUrlEnv("OPENAI_COMPATIBLE_BASE_URL")
                    .build();

    /** Builds a {@link Dialect}. */
    public static final class Builder {
        private final String name;
        private String defaultBaseUrl;
        private String chatPath = "/chat/completions";
        private String modelsPath = "/models";
        private String maxTokensField = "max_tokens";
        private String authHeader = "Authorization";
        private String authScheme = "Bearer ";
        private boolean keyRequired = true;
        private boolean toolCalling = true;
        private boolean streamUsage = true;
        private boolean thinkTags;
        private List<String> reasoningFields = List.of("reasoning_content");
        private Map<String, Object> extraRequest = Map.of();
        private Map<String, String> queryParams = Map.of();
        private String keyEnv;
        private String baseUrlEnv;
        private List<String> hosts = new ArrayList<>();
        private Function<String, ModelTraits> traits = m -> ModelTraits.DEFAULT;
        private String fallbackModel;
        private io.github.llm4j.batch.BatchCapability batchCapability =
                io.github.llm4j.batch.BatchCapability.NONE;
        private BatchFormat batchFormat = BatchFormat.FILES;
        private java.util.regex.Pattern batchModels;
        private RetiredModels retiredModels = RetiredModels.NONE;
        private java.util.regex.Pattern structuredOutputModels;
        private final Map<io.github.llm4j.model.MediaKind, java.util.regex.Pattern> mediaModels =
                new java.util.EnumMap<>(io.github.llm4j.model.MediaKind.class);

        private Builder(String name) {
            this.name = name;
        }

        public Builder defaultBaseUrl(String url) {
            this.defaultBaseUrl = url;
            return this;
        }

        public Builder chatPath(String path) {
            this.chatPath = path;
            return this;
        }

        /** The path that lists models; null for a vendor that has no such endpoint. */
        public Builder modelsPath(String path) {
            this.modelsPath = path;
            return this;
        }

        public Builder maxTokensField(String field) {
            this.maxTokensField = field;
            return this;
        }

        /**
         * The header that carries the key and what precedes the key in it ({@code "Bearer "}, or
         * {@code ""} for a bare key).
         */
        public Builder authHeader(String header, String scheme) {
            this.authHeader = header;
            this.authScheme = scheme == null ? "" : scheme;
            return this;
        }

        public Builder keyRequired(boolean keyRequired) {
            this.keyRequired = keyRequired;
            return this;
        }

        public Builder toolCalling(boolean toolCalling) {
            this.toolCalling = toolCalling;
            return this;
        }

        public Builder streamUsage(boolean streamUsage) {
            this.streamUsage = streamUsage;
            return this;
        }

        public Builder thinkTags(boolean thinkTags) {
            this.thinkTags = thinkTags;
            return this;
        }

        public Builder reasoningFields(List<String> fields) {
            this.reasoningFields = fields == null ? List.of() : fields;
            return this;
        }

        public Builder extraRequest(Map<String, Object> fields) {
            this.extraRequest = fields == null ? Map.of() : new LinkedHashMap<>(fields);
            return this;
        }

        public Builder queryParams(Map<String, String> params) {
            this.queryParams = params == null ? Map.of() : new LinkedHashMap<>(params);
            return this;
        }

        public Builder keyEnv(String env) {
            this.keyEnv = env;
            return this;
        }

        public Builder baseUrlEnv(String env) {
            this.baseUrlEnv = env;
            return this;
        }

        public Builder hosts(List<String> hosts) {
            this.hosts = hosts == null ? new ArrayList<>() : new ArrayList<>(hosts);
            return this;
        }

        public Builder traits(Function<String, ModelTraits> traits) {
            this.traits = traits == null ? m -> ModelTraits.DEFAULT : traits;
            return this;
        }

        /**
         * The models that accept a JSON-Schema response format, by pattern over the whole model
         * name; none (the default) for a vendor whose support is not recorded. Unknown models are
         * never assumed to support it.
         */
        public Builder structuredOutputModels(java.util.regex.Pattern models) {
            this.structuredOutputModels = models;
            return this;
        }

        /**
         * The models that take this kind of media, by pattern over the whole model name; none (the
         * default) for a vendor whose support is not recorded. Unknown models are never assumed to
         * take any.
         */
        public Builder mediaModels(
                io.github.llm4j.model.MediaKind kind, java.util.regex.Pattern models) {
            this.mediaModels.put(kind, models);
            return this;
        }

        private Builder copyMediaModels(
                Map<io.github.llm4j.model.MediaKind, java.util.regex.Pattern> models) {
            this.mediaModels.putAll(models);
            return this;
        }

        /**
         * Declares that the server accepts OpenAI's batch format with these limits (decision B7).
         * Declare it only for a server whose documentation says so: a batch sent to a server that
         * does not is refused by it. {@link io.github.llm4j.batch.BatchLimits#OPENAI} holds
         * OpenAI's.
         */
        public Builder batch(io.github.llm4j.batch.BatchCapability capability) {
            return batch(capability, BatchFormat.FILES, null);
        }

        /**
         * Declares how the server takes batches, with these limits, for the models matching {@code
         * models} (every model when null); others run as ordinary calls if the caller opts in.
         */
        public Builder batch(
                io.github.llm4j.batch.BatchCapability capability,
                BatchFormat format,
                java.util.regex.Pattern models) {
            this.batchCapability =
                    capability == null ? io.github.llm4j.batch.BatchCapability.NONE : capability;
            this.batchFormat = format == null ? BatchFormat.FILES : format;
            this.batchModels = models;
            return this;
        }

        public Builder fallbackModel(String model) {
            this.fallbackModel = model;
            return this;
        }

        /** The models this vendor has shut down ({@link RetiredModels#OPENAI}). */
        public Builder retiredModels(RetiredModels retired) {
            this.retiredModels = Objects.requireNonNull(retired, "retired");
            return this;
        }

        public Dialect build() {
            return new Dialect(this);
        }
    }
}
