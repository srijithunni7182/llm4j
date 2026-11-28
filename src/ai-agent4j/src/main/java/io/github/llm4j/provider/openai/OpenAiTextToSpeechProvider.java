package io.github.llm4j.provider.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.AuthenticationException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.http.HttpClientWrapper;
import io.github.llm4j.model.TextToSpeechRequest;
import io.github.llm4j.model.TextToSpeechResponse;
import io.github.llm4j.provider.TextToSpeechProvider;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import okhttp3.Headers;

/**
 * Text to speech from OpenAI ({@code /v1/audio/speech}) or xAI ({@code /v1/tts}), over the shared
 * HTTP layer and with no vendor SDK. Both return MP3.
 *
 * <pre>{@code
 * TextToSpeechProvider voice = OpenAiTextToSpeechProvider.xai(
 *         LLMConfig.builder().apiKey(SecretRef.of(store, "XAI_API_KEY")).build());
 * ReActAgent agent = ReActAgent.builder().llmClient(client).ttsProvider(voice).ttsVoice("eve").build();
 * byte[] mp3 = agent.speak("Hello!");
 * }</pre>
 *
 * <p>The request's {@linkplain TextToSpeechRequest#getSpeaker() speaker} is the voice ({@code
 * alloy}, {@code nova}, ... for OpenAI; {@code eve}, {@code rex}, ... for xAI) and its {@linkplain
 * TextToSpeechRequest#getModel() model} is OpenAI's speech model; xAI has a single model and
 * ignores it. OpenAI speaks the language of the text; xAI is told the request's language. The key
 * is resolved for the endpoint's host on every request, so a key bound to other hosts is refused.
 */
public final class OpenAiTextToSpeechProvider implements TextToSpeechProvider {

    /** OpenAI's default speech model. */
    public static final String OPENAI_DEFAULT_MODEL = "gpt-4o-mini-tts";

    /** OpenAI's default voice. */
    public static final String OPENAI_DEFAULT_VOICE = "alloy";

    /** xAI's default voice. */
    public static final String XAI_DEFAULT_VOICE = "eve";

    /** The largest audio reply accepted: a few minutes of speech. */
    static final long MAX_AUDIO_BYTES = 25L * 1024 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();

    /** How each vendor's endpoint wants to be asked. */
    enum Shape {
        OPENAI("OpenAI", "https://api.openai.com/v1", "/audio/speech"),
        XAI("xAI", "https://api.x.ai/v1", "/tts");

        final String vendor;
        final String defaultBaseUrl;
        final String path;

        Shape(String vendor, String defaultBaseUrl, String path) {
            this.vendor = vendor;
            this.defaultBaseUrl = defaultBaseUrl;
            this.path = path;
        }

        Map<String, Object> body(TextToSpeechRequest request) {
            Map<String, Object> body = new LinkedHashMap<>();
            if (this == OPENAI) {
                body.put("model", request.getModel().orElse(OPENAI_DEFAULT_MODEL));
                body.put("input", request.getText());
                body.put("voice", request.getSpeaker().orElse(OPENAI_DEFAULT_VOICE));
                body.put("response_format", "mp3");
                request.getPace().ifPresent(pace -> body.put("speed", pace));
            } else {
                body.put("text", request.getText());
                body.put("voice_id", request.getSpeaker().orElse(XAI_DEFAULT_VOICE));
                body.put("language", primaryLanguage(request.getTargetLanguageCode().orElse("en")));
            }
            return body;
        }
    }

    private final Shape shape;
    private final LLMConfig config;
    private final HttpClientWrapper http;
    private final String baseUrl;

    OpenAiTextToSpeechProvider(Shape shape, LLMConfig config, HttpClientWrapper http) {
        this.shape = Objects.requireNonNull(shape, "shape");
        this.config = Objects.requireNonNull(config, "config");
        this.http = Objects.requireNonNull(http, "http");
        this.baseUrl =
                trimSlash(config.getBaseUrl() != null ? config.getBaseUrl() : shape.defaultBaseUrl);
        validate();
    }

    /**
     * OpenAI's voice, at {@code https://api.openai.com/v1} unless the config names another base
     * URL.
     *
     * @param config the key (required) and, optionally, the base URL, timeouts and retries
     * @return the provider
     * @throws AuthenticationException when the config has no key
     */
    public static OpenAiTextToSpeechProvider openai(LLMConfig config) {
        return new OpenAiTextToSpeechProvider(Shape.OPENAI, config, new HttpClientWrapper(config));
    }

    /**
     * xAI's voice, at {@code https://api.x.ai/v1} unless the config names another base URL.
     *
     * @param config the key (required) and, optionally, the base URL, timeouts and retries
     * @return the provider
     * @throws AuthenticationException when the config has no key
     */
    public static OpenAiTextToSpeechProvider xai(LLMConfig config) {
        return new OpenAiTextToSpeechProvider(Shape.XAI, config, new HttpClientWrapper(config));
    }

    @Override
    public TextToSpeechResponse generateSpeech(TextToSpeechRequest request) {
        Objects.requireNonNull(request, "request");
        String body;
        try {
            body = JSON.writeValueAsString(shape.body(request));
        } catch (JsonProcessingException e) {
            throw new ProviderException(getProviderName(), "could not write the speech request", e);
        }
        Headers headers =
                new Headers.Builder()
                        .add(
                                "Authorization",
                                "Bearer " + config.requireApiKey(shape.vendor, baseUrl))
                        .add("Accept", "audio/mpeg")
                        .build();
        HttpClientWrapper.Binary reply =
                http.postForBytes(baseUrl + shape.path, body, headers, MAX_AUDIO_BYTES);
        if (reply.body().length == 0) {
            throw new ProviderException(getProviderName(), "the reply held no audio");
        }
        return new TextToSpeechResponse(
                reply.body(), reply.contentType() != null ? reply.contentType() : "audio/mpeg");
    }

    @Override
    public String getProviderName() {
        return shape.name().toLowerCase(Locale.ROOT) + "-tts";
    }

    @Override
    public void validate() {
        if (!config.hasApiKey()) {
            throw new AuthenticationException(
                    config.missingApiKeyMessage(shape.vendor + " API key is required"));
        }
    }

    /** {@code "hi-IN"} to {@code "hi"}: the vendors take the language alone. */
    static String primaryLanguage(String code) {
        int dash = code.indexOf('-');
        return (dash > 0 ? code.substring(0, dash) : code).toLowerCase(Locale.ROOT);
    }

    static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
