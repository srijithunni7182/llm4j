package io.github.llm4j.examples.tinker;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.model.TextToSpeechRequest;
import io.github.llm4j.model.TextToSpeechResponse;
import io.github.llm4j.provider.TextToSpeechProvider;
import io.github.llm4j.secret.SecretRef;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Tinker's voice: xAI's text-to-speech endpoint behind llm4j's {@link TextToSpeechProvider} SPI,
 * so a {@code ReActAgent} can {@code speak()} with it like any other voice.
 *
 * <p>The key is a {@link SecretRef} resolved for {@code api.x.ai} on every call and never kept in a
 * field, a log line or an exception message.
 */
final class XaiVoice implements TextToSpeechProvider {

    static final String HOST = "api.x.ai";
    static final String ENDPOINT = "https://" + HOST + "/v1/tts";
    static final String DEFAULT_VOICE = "rex";
    /** The longest text Tinker reads out in one breath. Longer replies are cut at a sentence. */
    static final int MAX_CHARS = 1500;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int ERROR_SNIPPET = 200;

    private final Web web;
    private final SecretRef key;
    private final String voice;

    XaiVoice(Web web, SecretRef key, String voice) {
        this.web = Objects.requireNonNull(web, "web");
        this.key = Objects.requireNonNull(key, "key");
        this.voice = voice == null || voice.isBlank() ? DEFAULT_VOICE : voice.strip();
    }

    String voice() {
        return voice;
    }

    @Override
    public TextToSpeechResponse generateSpeech(TextToSpeechRequest request) {
        Objects.requireNonNull(request, "request");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", clip(request.getText()));
        body.put("voice_id", request.getSpeaker().orElse(voice));
        body.put("language", request.getTargetLanguageCode().orElse("en"));
        try {
            Web.Reply reply =
                    web.post(
                            ENDPOINT,
                            Map.of(
                                    "Authorization", "Bearer " + key.resolveFor(HOST),
                                    "Content-Type", "application/json",
                                    "Accept", "audio/mpeg"),
                            JSON.writeValueAsBytes(body));
            if (!reply.ok()) {
                String said = reply.text();
                throw new IllegalStateException(
                        "xAI's voice said HTTP "
                                + reply.status()
                                + ": "
                                + said.substring(0, Math.min(ERROR_SNIPPET, said.length())));
            }
            String type = reply.header("content-type");
            return new TextToSpeechResponse(reply.body(), type == null ? "audio/mpeg" : type);
        } catch (IOException e) {
            throw new UncheckedIOException("could not reach xAI's voice: " + e.getMessage(), e);
        }
    }

    /** Cuts long text at the last sentence end before {@link #MAX_CHARS}. */
    static String clip(String text) {
        if (text.length() <= MAX_CHARS) return text;
        String head = text.substring(0, MAX_CHARS);
        int end = Math.max(head.lastIndexOf(". "), Math.max(head.lastIndexOf("! "), head.lastIndexOf("? ")));
        return end > 0 ? head.substring(0, end + 1) : head;
    }

    @Override
    public String getProviderName() {
        return "xai-tts";
    }

    @Override
    public void validate() {
        if (!key.exists()) {
            throw new IllegalStateException(
                    "Tinker needs XAI_API_KEY in the environment to speak (secret " + key + ")");
        }
    }
}
