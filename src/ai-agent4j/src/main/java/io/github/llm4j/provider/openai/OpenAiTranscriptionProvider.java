package io.github.llm4j.provider.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.AuthenticationException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.http.HttpClientWrapper;
import io.github.llm4j.model.TranscriptionRequest;
import io.github.llm4j.model.TranscriptionResponse;
import io.github.llm4j.provider.SpeechToTextProvider;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import okhttp3.Headers;

/**
 * Speech to text from OpenAI ({@code /v1/audio/transcriptions}, or {@code /v1/audio/translations}
 * to translate into English) or xAI ({@code /v1/stt}), over the shared HTTP layer and with no
 * vendor SDK.
 *
 * <pre>{@code
 * SpeechToTextProvider ears = OpenAiTranscriptionProvider.openai(
 *         LLMConfig.builder().apiKey(SecretRef.of(store, "OPENAI_API_KEY")).build());
 * String said = ReActAgent.builder().llmClient(client).sttProvider(ears).build().listen(audioFile);
 * }</pre>
 *
 * <p>Both accept MP3, WAV, M4A, WebM and other common formats. The request's language, when given
 * ({@code "hi-IN"} or {@code "hi"}), is passed on as a hint; its prompt (OpenAI only) guides
 * spelling. xAI does not translate, and neither returns timestamps through this interface: asking
 * for either is refused rather than ignored. The key is resolved for the endpoint's host on every
 * request.
 */
public final class OpenAiTranscriptionProvider implements SpeechToTextProvider {

    /** OpenAI's default transcription model. */
    public static final String OPENAI_DEFAULT_MODEL = "gpt-4o-mini-transcribe";

    /** The model OpenAI translates with: its translation endpoint takes only this one. */
    public static final String OPENAI_TRANSLATION_MODEL = "whisper-1";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** How each vendor's endpoint wants to be asked. */
    enum Shape {
        OPENAI("OpenAI", "https://api.openai.com/v1"),
        XAI("xAI", "https://api.x.ai/v1");

        final String vendor;
        final String defaultBaseUrl;

        Shape(String vendor, String defaultBaseUrl) {
            this.vendor = vendor;
            this.defaultBaseUrl = defaultBaseUrl;
        }
    }

    private final Shape shape;
    private final LLMConfig config;
    private final HttpClientWrapper http;
    private final String baseUrl;

    OpenAiTranscriptionProvider(Shape shape, LLMConfig config, HttpClientWrapper http) {
        this.shape = Objects.requireNonNull(shape, "shape");
        this.config = Objects.requireNonNull(config, "config");
        this.http = Objects.requireNonNull(http, "http");
        this.baseUrl =
                OpenAiTextToSpeechProvider.trimSlash(
                        config.getBaseUrl() != null ? config.getBaseUrl() : shape.defaultBaseUrl);
        validate();
    }

    /**
     * OpenAI's transcription, at {@code https://api.openai.com/v1} unless the config names another
     * base URL.
     *
     * @param config the key (required) and, optionally, the base URL, timeouts and retries
     * @return the provider
     * @throws AuthenticationException when the config has no key
     */
    public static OpenAiTranscriptionProvider openai(LLMConfig config) {
        return new OpenAiTranscriptionProvider(Shape.OPENAI, config, new HttpClientWrapper(config));
    }

    /**
     * xAI's transcription, at {@code https://api.x.ai/v1} unless the config names another base URL.
     *
     * @param config the key (required) and, optionally, the base URL, timeouts and retries
     * @return the provider
     * @throws AuthenticationException when the config has no key
     */
    public static OpenAiTranscriptionProvider xai(LLMConfig config) {
        return new OpenAiTranscriptionProvider(Shape.XAI, config, new HttpClientWrapper(config));
    }

    @Override
    public TranscriptionResponse transcribe(File audioFile, TranscriptionRequest request) {
        Objects.requireNonNull(request, "request");
        if (audioFile == null || !audioFile.isFile()) {
            throw new IllegalArgumentException("no audio file to transcribe at " + audioFile);
        }
        boolean translate = request.getTranslateToEnglish().orElse(false);
        if (request.getWithTimestamps().orElse(false)) {
            throw new IllegalArgumentException(
                    shape.vendor + " timestamps are not returned by this provider; leave them off");
        }
        if (translate && shape == Shape.XAI) {
            throw new IllegalArgumentException(
                    "xAI does not translate speech; transcribe it, then translate the text");
        }

        Map<String, Object> parts = new LinkedHashMap<>();
        parts.put("file", audioFile);
        String path;
        if (shape == Shape.OPENAI) {
            path = translate ? "/audio/translations" : "/audio/transcriptions";
            parts.put(
                    "model",
                    translate
                            ? OPENAI_TRANSLATION_MODEL
                            : request.getModel().orElse(OPENAI_DEFAULT_MODEL));
            request.getPrompt().ifPresent(prompt -> parts.put("prompt", prompt));
        } else {
            path = "/stt";
            request.getModel().ifPresent(model -> parts.put("model", model));
        }
        if (!translate) {
            request.getLanguageCode()
                    .ifPresent(
                            code ->
                                    parts.put(
                                            "language",
                                            OpenAiTextToSpeechProvider.primaryLanguage(code)));
        }
        Headers headers =
                new Headers.Builder()
                        .add(
                                "Authorization",
                                "Bearer " + config.requireApiKey(shape.vendor, baseUrl))
                        .build();
        return parse(http.postMultipart(baseUrl + path, parts, headers));
    }

    private TranscriptionResponse parse(String reply) {
        JsonNode root;
        try {
            root = JSON.readTree(reply);
        } catch (IOException e) {
            throw new ProviderException(getProviderName(), "the reply was not JSON", e);
        }
        if (root == null || !root.hasNonNull("text")) {
            throw new ProviderException(getProviderName(), "the reply held no transcript");
        }
        String language = root.hasNonNull("language") ? root.get("language").asText() : null;
        return new TranscriptionResponse(root.get("text").asText(), language);
    }

    @Override
    public String getProviderName() {
        return shape.name().toLowerCase(Locale.ROOT) + "-stt";
    }

    @Override
    public void validate() {
        if (!config.hasApiKey()) {
            throw new AuthenticationException(
                    config.missingApiKeyMessage(shape.vendor + " API key is required"));
        }
    }
}
