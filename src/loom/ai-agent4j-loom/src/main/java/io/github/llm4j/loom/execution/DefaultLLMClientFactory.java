package io.github.llm4j.loom.execution;

import io.github.llm4j.LLMClient;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.provider.LLMProvider;
import io.github.llm4j.provider.google.GoogleProvider;
import io.github.llm4j.provider.ollama.OllamaProvider;
import io.github.llm4j.provider.openai.Vendor;
import io.github.llm4j.secret.SecretRef;
import io.github.llm4j.secret.SecretStore;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * Resolves model names to providers, with keys and endpoints from the environment:
 *
 * <ul>
 *   <li>{@code gemini-*} (any name containing {@code gemini}): Google, {@code GEMINI_API_KEY};
 *   <li>{@code ollama/<model>}, or a name containing llama, gemma or mistral: Ollama at {@code
 *       OLLAMA_BASE_URL} (default {@code http://localhost:11434});
 *   <li>{@code anthropic/<model>} or {@code claude-*}: Anthropic, {@code ANTHROPIC_API_KEY},
 *       optionally {@code ANTHROPIC_BASE_URL};
 *   <li>{@code openai/<model>}, {@code xai/<model>}, {@code kimi/<model>}, {@code qwen/<model>},
 *       {@code sarvam/<model>} (Sarvam's V2 chat, with the Token Factory's models) and {@code
 *       perplexity/<creator>/<model>} (the Agent API): the vendor's key ({@code OPENAI_API_KEY},
 *       {@code XAI_API_KEY}, {@code MOONSHOT_API_KEY}, {@code DASHSCOPE_API_KEY}, {@code
 *       SARVAM_API_KEY}, {@code PERPLEXITY_API_KEY}) and optionally its {@code *_BASE_URL}. A bare name works when
 *       no other vendor could own it: {@code gpt-*}, {@code o1}/{@code o3}/{@code o4}, {@code
 *       chatgpt-*} (OpenAI), {@code grok-*} (xAI), {@code kimi-*}, {@code moonshot-*} (Kimi). A
 *       bare {@code qwen3} is not guessed: it usually means a local Ollama model.
 * </ul>
 *
 * <p>A model its vendor has shut down ({@code gpt-5-mini}, see {@link
 * io.github.llm4j.provider.openai.Vendor#retirement(String)}) is a {@link #problem(String)}, naming
 * the model to use instead, so {@code weave check} reports it before a run.
 */
public class DefaultLLMClientFactory implements LLMClientFactory {

    private final Function<String, String> env;
    private final SecretStore secrets;
    private final java.time.Duration timeout;

    public DefaultLLMClientFactory() {
        this(System::getenv);
    }

    /**
     * @param env where keys and endpoints are read (the process environment by default)
     */
    public DefaultLLMClientFactory(Function<String, String> env) {
        this(env, null);
    }

    /**
     * @param env where endpoints, and keys not found in the store, are read
     * @param secrets where keys are looked up first, by the name of the variable they replace
     *     ({@code GEMINI_API_KEY}); null for none. A key found there is fetched for each request
     *     and keeps the host binding it was stored with.
     */
    public DefaultLLMClientFactory(Function<String, String> env, SecretStore secrets) {
        this(env, secrets, null);
    }

    private DefaultLLMClientFactory(
            Function<String, String> env, SecretStore secrets, java.time.Duration timeout) {
        this.env = env;
        this.secrets = secrets;
        this.timeout = timeout;
    }

    /**
     * The same factory with a longer (or shorter) wait for each reply, for work such as writing a
     * whole project in one answer; null keeps the provider default.
     */
    public DefaultLLMClientFactory withTimeout(java.time.Duration timeout) {
        return new DefaultLLMClientFactory(env, secrets, timeout);
    }

    /**
     * The key called {@code name}: from the store when it has one, else from the environment (null
     * when neither does).
     */
    private ProviderSpec spec(String provider, String baseUrl, String name) {
        if (secrets != null && secrets.contains(name))
            return new ProviderSpec(provider, provider, baseUrl, null, SecretRef.of(secrets, name));
        String key = env(name);
        return key == null ? null : new ProviderSpec(provider, provider, baseUrl, key);
    }

    private boolean hasKey(String name) {
        return (secrets != null && secrets.contains(name)) || env(name) != null;
    }

    private enum Kind {
        GEMINI,
        OLLAMA,
        ANTHROPIC,
        VENDOR
    }

    private static Kind kindOf(String modelName) {
        String m = modelName.toLowerCase(Locale.ROOT);
        if (m.startsWith("anthropic/") || m.startsWith("claude-")) return Kind.ANTHROPIC;
        // before the contains() rules: a Perplexity slug such as perplexity/google/gemini-3.7-flash
        // is Perplexity's
        if (io.github.llm4j.provider.openai.Vendor.ofModel(modelName).isPresent())
            return Kind.VENDOR;
        if (m.contains("gemini")) return Kind.GEMINI;
        if (m.startsWith("ollama/")
                || m.contains("llama")
                || m.contains("gemma")
                || m.contains("mistral")) return Kind.OLLAMA;
        return null;
    }

    /**
     * The name of the key a model needs (the environment variable or the secret it is read from),
     * worked out from the model's name alone: {@code GEMINI_API_KEY} for {@code gemini-2.5-flash},
     * {@code OPENAI_API_KEY} for {@code gpt-4.1-mini}. Empty for a model that needs no key (one
     * served on this computer).
     *
     * @throws IllegalArgumentException for a name this factory cannot place, with what it takes
     */
    public static Optional<String> keyNameOf(String modelName) {
        Kind kind = modelName == null || modelName.isBlank() ? null : kindOf(modelName);
        if (kind == null)
            throw new IllegalArgumentException(new DefaultLLMClientFactory(name -> null).problem(modelName));
        return switch (kind) {
            case GEMINI -> Optional.of("GEMINI_API_KEY");
            case ANTHROPIC -> Optional.of("ANTHROPIC_API_KEY");
            case OLLAMA -> Optional.empty();
            case VENDOR -> {
                Vendor vendor = Vendor.ofModel(modelName).orElseThrow().vendor();
                yield vendor.keyOptional() ? Optional.empty() : Optional.ofNullable(vendor.keyEnv());
            }
        };
    }

    /**
     * What the named model takes, worked out from its name alone: no key, no provider, no network.
     * Empty for a model this factory cannot place (a provider declared in the script), because
     * guessing would be worse than saying nothing.
     */
    static java.util.Optional<io.github.llm4j.model.MediaCapabilities> mediaCapabilitiesOf(
            String modelName) {
        if (modelName == null || modelName.isBlank()) return java.util.Optional.empty();
        Kind kind = kindOf(modelName);
        if (kind == null) return java.util.Optional.empty();
        String lower = modelName.toLowerCase(Locale.ROOT);
        return java.util.Optional.of(
                switch (kind) {
                    case GEMINI -> io.github.llm4j.provider.google.GoogleProvider
                            .mediaCapabilitiesOf(modelName);
                    case ANTHROPIC -> io.github.llm4j.provider.anthropic.AnthropicProvider
                            .mediaCapabilitiesOf(
                                    lower.startsWith("anthropic/")
                                            ? modelName.substring("anthropic/".length())
                                            : modelName);
                    case OLLAMA -> io.github.llm4j.provider.ollama.OllamaProvider
                            .mediaCapabilitiesOf(
                                    lower.startsWith("ollama/")
                                            ? modelName.substring("ollama/".length())
                                            : modelName);
                    case VENDOR -> {
                        var resolved =
                                io.github.llm4j.provider.openai.Vendor.ofModel(modelName)
                                        .orElseThrow();
                        yield resolved.vendor().mediaCapabilities(resolved.model());
                    }
                });
    }

    private String env(String name) {
        String v = env.apply(name);
        return v == null || v.isBlank() ? null : v;
    }

    private boolean hasGeminiKey() {
        return hasKey("GEMINI_API_KEY") || System.getProperty("google.api.key") != null;
    }

    @Override
    public String problem(String modelName) {
        if (modelName == null || modelName.isBlank()) return "no model given";
        Kind kind = kindOf(modelName);
        if (kind == null) {
            return "unknown model \""
                    + modelName
                    + "\": use gemini-…, claude-… (or anthropic/<model>), ollama/<model>, sarvam/<model>, "
                    + "openai/<model>, xai/<model>, kimi/<model>, qwen/<model>, perplexity/<creator>/<model>, "
                    + "or a provider declared in the script (provider Name { use: … }, then \"Name/<model>\")";
        }
        if (kind == Kind.GEMINI && !hasGeminiKey())
            return "model "
                    + modelName
                    + " needs GEMINI_API_KEY in the environment or the secret store";
        if (kind == Kind.ANTHROPIC && !hasKey("ANTHROPIC_API_KEY"))
            return "model "
                    + modelName
                    + " needs ANTHROPIC_API_KEY in the environment or the secret store";
        if (kind == Kind.VENDOR) {
            io.github.llm4j.provider.openai.Vendor.Resolved resolved =
                    io.github.llm4j.provider.openai.Vendor.ofModel(modelName).orElseThrow();
            io.github.llm4j.provider.openai.Vendor vendor = resolved.vendor();
            // a shut-down model fails on every call, key or not: say so at load, with its successor
            var retired = vendor.retirement(resolved.model());
            if (retired.isPresent()) return "model " + modelName + ": " + retired.get().message();
            if (!hasKey(vendor.keyEnv()))
                return "model "
                        + modelName
                        + " needs "
                        + vendor.keyEnv()
                        + " in the environment or the secret store";
        }
        return null;
    }

    @Override
    public LLMClient createClient(String modelName) {
        Kind kind = kindOf(modelName);
        if (kind == null) throw new IllegalArgumentException(problem(modelName));
        return switch (kind) {
            case GEMINI -> {
                ProviderSpec spec = spec("gemini", null, "GEMINI_API_KEY");
                if (spec == null && System.getProperty("google.api.key") != null)
                    spec =
                            new ProviderSpec(
                                    "gemini", "gemini", null, System.getProperty("google.api.key"));
                if (spec == null)
                    throw new IllegalStateException(
                            "GEMINI_API_KEY (an environment variable or a secret) is required for model: "
                                    + modelName);
                yield forProvider(spec, timeout, modelName);
            }
            case OLLAMA -> forProvider(
                    new ProviderSpec(
                            "ollama",
                            "ollama",
                            env("OLLAMA_BASE_URL") != null
                                    ? env("OLLAMA_BASE_URL")
                                    : "http://localhost:11434",
                            null),
                    timeout,
                    modelName.toLowerCase(Locale.ROOT).startsWith("ollama/")
                            ? modelName.substring("ollama/".length())
                            : modelName);
            case VENDOR -> {
                var resolved =
                        io.github.llm4j.provider.openai.Vendor.ofModel(modelName).orElseThrow();
                var vendor = resolved.vendor();
                ProviderSpec spec = spec(vendor.kind(), env(vendor.baseUrlEnv()), vendor.keyEnv());
                if (spec == null)
                    throw new IllegalStateException(
                            vendor.keyEnv()
                                    + " (an environment variable or a secret) is required for model: "
                                    + modelName);
                yield forProvider(spec, timeout, resolved.model());
            }
            case ANTHROPIC -> {
                ProviderSpec spec =
                        spec("anthropic", env("ANTHROPIC_BASE_URL"), "ANTHROPIC_API_KEY");
                if (spec == null)
                    throw new IllegalStateException(
                            "ANTHROPIC_API_KEY (an environment variable or a secret) is required for model: "
                                    + modelName);
                yield forProvider(
                        spec,
                        timeout,
                        modelName.startsWith("anthropic/")
                                ? modelName.substring("anthropic/".length())
                                : modelName);
            }
        };
    }

    /** The real client for a model at a provider. */
    public static LLMClient forProvider(ProviderSpec spec, String model) {
        return forProvider(spec, null, model);
    }

    static LLMClient forProvider(ProviderSpec spec, java.time.Duration timeout, String model) {
        LLMConfig.Builder config = LLMConfig.builder().defaultModel(model);
        if (timeout != null) config.timeout(timeout);
        if (spec.baseUrl() != null)
            config.baseUrl(
                    spec.kind().equals("ollama") ? ollamaApi(spec.baseUrl()) : spec.baseUrl());
        if (spec.apiKeyRef() != null) config.apiKey(spec.apiKeyRef());
        else if (spec.apiKey() != null) config.apiKey(spec.apiKey());
        LLMProvider provider =
                switch (spec.kind()) {
                    case "gemini" -> new GoogleProvider(config.build());
                    case "ollama" -> new OllamaProvider(config.build());
                    case "anthropic" -> new io.github.llm4j.provider.anthropic.AnthropicProvider(
                            config.build());
                    case "jev", "perplexity_decisions" -> throw new IllegalArgumentException(
                            spec.kind()
                                    + " answers typed questions; it does not chat. Use it in an intentclassifier (model: \""
                                    + spec.name()
                                    + "/<model>\").");
                    default -> {
                        var vendor = io.github.llm4j.provider.openai.Vendor.ofKind(spec.kind());
                        if (vendor.isEmpty())
                            throw new IllegalArgumentException(
                                    "unknown provider kind "
                                            + spec.kind()
                                            + "; use one of "
                                            + ProviderSpec.KINDS);
                        yield vendor.get().create(config.build(), spec.options());
                    }
                };
        return wrap(provider);
    }

    /**
     * Ollama's API lives under /api; people write the server's address ({@code http://host:11434}).
     */
    static String ollamaApi(String baseUrl) {
        String b = baseUrl.replaceAll("/+$", "");
        return b.endsWith("/api") ? b : b + "/api";
    }

    private static LLMClient wrap(LLMProvider provider) {
        return new io.github.llm4j.DefaultLLMClient(provider);
    }
}
