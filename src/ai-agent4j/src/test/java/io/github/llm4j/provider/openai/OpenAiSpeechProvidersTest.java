package io.github.llm4j.provider.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.config.RetryPolicy;
import io.github.llm4j.exception.AuthenticationException;
import io.github.llm4j.exception.LLMException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.http.HttpClientWrapper;
import io.github.llm4j.model.TextToSpeechRequest;
import io.github.llm4j.model.TextToSpeechResponse;
import io.github.llm4j.model.TranscriptionRequest;
import io.github.llm4j.model.TranscriptionResponse;
import io.github.llm4j.secret.InMemorySecretStore;
import io.github.llm4j.secret.SecretRef;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The OpenAI and xAI speech providers, against a local server speaking their wire formats. */
class OpenAiSpeechProvidersTest {

    private static final String FAKE_KEY = "sk-test-000";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final MockWebServer server = new MockWebServer();
    @TempDir Path dir;
    private File audio;

    @BeforeEach
    void start() throws Exception {
        server.start();
        audio = Files.write(dir.resolve("hello.mp3"), new byte[] {'I', 'D', '3', 1, 2}).toFile();
    }

    @AfterEach
    void stop() throws Exception {
        server.shutdown();
    }

    private LLMConfig config() {
        return LLMConfig.builder()
                .apiKey(FAKE_KEY)
                .baseUrl(server.url("/v1/").toString())
                .retryPolicy(RetryPolicy.noRetry())
                .build();
    }

    private OpenAiTextToSpeechProvider voice(OpenAiTextToSpeechProvider.Shape shape) {
        LLMConfig config = config();
        return new OpenAiTextToSpeechProvider(shape, config, new HttpClientWrapper(config));
    }

    private OpenAiTranscriptionProvider ears(OpenAiTranscriptionProvider.Shape shape) {
        LLMConfig config = config();
        return new OpenAiTranscriptionProvider(shape, config, new HttpClientWrapper(config));
    }

    private static MockResponse mp3() {
        return new MockResponse()
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(new Buffer().write(new byte[] {'I', 'D', '3', 9}));
    }

    private static JsonNode body(RecordedRequest request) throws Exception {
        return JSON.readTree(request.getBody().readUtf8());
    }

    // ---- text to speech ----

    @Test
    void openAiSpeaksWithItsDefaultsAndReturnsTheAudio() throws Exception {
        server.enqueue(mp3());

        TextToSpeechResponse audio =
                voice(OpenAiTextToSpeechProvider.Shape.OPENAI)
                        .generateSpeech(TextToSpeechRequest.builder().text("Hello").build());

        assertThat(audio.getAudioData()).containsExactly('I', 'D', '3', 9);
        assertThat(audio.getContentType()).contains("audio/mpeg");
        RecordedRequest sent = server.takeRequest();
        assertThat(sent.getPath()).isEqualTo("/v1/audio/speech");
        assertThat(sent.getHeader("Authorization")).isEqualTo("Bearer " + FAKE_KEY);
        assertThat(body(sent).toString())
                .isEqualTo(
                        "{\"model\":\"gpt-4o-mini-tts\",\"input\":\"Hello\",\"voice\":\"alloy\","
                                + "\"response_format\":\"mp3\"}");
    }

    @Test
    void openAiTakesTheModelVoiceAndPaceItIsGiven() throws Exception {
        server.enqueue(mp3());

        voice(OpenAiTextToSpeechProvider.Shape.OPENAI)
                .generateSpeech(
                        TextToSpeechRequest.builder()
                                .text("Hi")
                                .model("tts-1-hd")
                                .speaker("nova")
                                .pace(1.25)
                                .build());

        JsonNode sent = body(server.takeRequest());
        assertThat(sent.get("model").asText()).isEqualTo("tts-1-hd");
        assertThat(sent.get("voice").asText()).isEqualTo("nova");
        assertThat(sent.get("speed").asDouble()).isEqualTo(1.25);
    }

    @Test
    void xaiSpeaksInItsOwnShapeWithTheLanguageAloneAndNoModel() throws Exception {
        server.enqueue(mp3());

        voice(OpenAiTextToSpeechProvider.Shape.XAI)
                .generateSpeech(
                        TextToSpeechRequest.builder()
                                .text("Namaste")
                                .targetLanguageCode("hi-IN")
                                .model("ignored")
                                .speaker("rex")
                                .build());

        RecordedRequest sent = server.takeRequest();
        assertThat(sent.getPath()).isEqualTo("/v1/tts");
        assertThat(body(sent).toString())
                .isEqualTo("{\"text\":\"Namaste\",\"voice_id\":\"rex\",\"language\":\"hi\"}");
    }

    @Test
    void xaiDefaultsToEveInEnglish() throws Exception {
        server.enqueue(mp3());

        voice(OpenAiTextToSpeechProvider.Shape.XAI)
                .generateSpeech(TextToSpeechRequest.builder().text("Hi").build());

        JsonNode sent = body(server.takeRequest());
        assertThat(sent.get("voice_id").asText()).isEqualTo("eve");
        assertThat(sent.get("language").asText()).isEqualTo("en");
    }

    @Test
    void anEmptyReplyIsAFailureNotSilence() {
        server.enqueue(new MockResponse().setHeader("Content-Type", "audio/mpeg"));

        assertThatThrownBy(
                        () ->
                                voice(OpenAiTextToSpeechProvider.Shape.XAI)
                                        .generateSpeech(
                                                TextToSpeechRequest.builder().text("Hi").build()))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("no audio");
    }

    @Test
    void aRefusedKeyIsReportedWithoutTheKey() {
        server.enqueue(
                new MockResponse()
                        .setResponseCode(401)
                        .setBody("{\"error\":\"bad key " + FAKE_KEY + "\"}"));

        assertThatThrownBy(
                        () ->
                                voice(OpenAiTextToSpeechProvider.Shape.OPENAI)
                                        .generateSpeech(
                                                TextToSpeechRequest.builder().text("Hi").build()))
                .isInstanceOf(LLMException.class)
                .hasMessageNotContaining(FAKE_KEY);
    }

    @Test
    void anOversizedReplyIsRefused() {
        LLMConfig config = config();
        HttpClientWrapper http = new HttpClientWrapper(config);
        server.enqueue(mp3());

        assertThatThrownBy(
                        () ->
                                http.postForBytes(
                                        server.url("/x").toString(), "{}", okhttp3.Headers.of(), 3))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("larger than 3 bytes");
    }

    @Test
    void namesItselfByVendor() {
        assertThat(voice(OpenAiTextToSpeechProvider.Shape.OPENAI).getProviderName())
                .isEqualTo("openai-tts");
        assertThat(voice(OpenAiTextToSpeechProvider.Shape.XAI).getProviderName())
                .isEqualTo("xai-tts");
        assertThat(ears(OpenAiTranscriptionProvider.Shape.OPENAI).getProviderName())
                .isEqualTo("openai-stt");
        assertThat(ears(OpenAiTranscriptionProvider.Shape.XAI).getProviderName())
                .isEqualTo("xai-stt");
    }

    @Test
    void theFactoriesNeedAKeyAndNameTheMissingSecret() {
        LLMConfig unkeyed = LLMConfig.builder().build();
        LLMConfig missingSecret =
                LLMConfig.builder()
                        .apiKey(SecretRef.of(new InMemorySecretStore(), "XAI_API_KEY"))
                        .build();

        assertThatThrownBy(() -> OpenAiTextToSpeechProvider.openai(unkeyed))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("OpenAI");
        assertThatThrownBy(() -> OpenAiTextToSpeechProvider.xai(missingSecret))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("XAI_API_KEY");
        assertThatThrownBy(() -> OpenAiTranscriptionProvider.openai(unkeyed))
                .isInstanceOf(AuthenticationException.class);
        assertThatThrownBy(() -> OpenAiTranscriptionProvider.xai(unkeyed))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("xAI");
    }

    @Test
    void theFactoriesUseTheVendorsOwnHosts() {
        LLMConfig keyed = LLMConfig.builder().apiKey(FAKE_KEY).build();

        assertThat(OpenAiTextToSpeechProvider.openai(keyed)).isNotNull();
        assertThat(OpenAiTextToSpeechProvider.xai(keyed)).isNotNull();
        assertThat(OpenAiTranscriptionProvider.openai(keyed)).isNotNull();
        assertThat(OpenAiTranscriptionProvider.xai(keyed)).isNotNull();
    }

    @Test
    void aKeyBoundToAnotherHostIsNeverSent() {
        InMemorySecretStore store = new InMemorySecretStore();
        store.put(
                "XAI_API_KEY",
                FAKE_KEY.toCharArray(),
                io.github.llm4j.secret.SecretMetadata.allowing("api.x.ai"));
        LLMConfig config =
                LLMConfig.builder()
                        .apiKey(SecretRef.of(store, "XAI_API_KEY"))
                        .baseUrl(server.url("/v1/").toString())
                        .retryPolicy(RetryPolicy.noRetry())
                        .build();
        OpenAiTextToSpeechProvider provider =
                new OpenAiTextToSpeechProvider(
                        OpenAiTextToSpeechProvider.Shape.XAI,
                        config,
                        new HttpClientWrapper(config));

        assertThatThrownBy(
                        () ->
                                provider.generateSpeech(
                                        TextToSpeechRequest.builder().text("Hi").build()))
                .isInstanceOf(AuthenticationException.class);
        assertThat(server.getRequestCount()).isZero();
    }

    // ---- speech to text ----

    @Test
    void openAiTranscribesWithItsDefaultModelAndTheLanguageAlone() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"text\":\"hello there\"}"));

        TranscriptionResponse heard =
                ears(OpenAiTranscriptionProvider.Shape.OPENAI)
                        .transcribe(
                                audio,
                                TranscriptionRequest.builder()
                                        .languageCode("en-GB")
                                        .prompt("Tinker, Izzy")
                                        .build());

        assertThat(heard.getText()).isEqualTo("hello there");
        assertThat(heard.getLanguageCode()).isNull();
        RecordedRequest sent = server.takeRequest();
        String form = sent.getBody().readString(StandardCharsets.UTF_8);
        assertThat(sent.getPath()).isEqualTo("/v1/audio/transcriptions");
        assertThat(sent.getHeader("Authorization")).isEqualTo("Bearer " + FAKE_KEY);
        assertThat(form)
                .contains("filename=\"hello.mp3\"")
                .contains("name=\"model\"", "gpt-4o-mini-transcribe")
                .contains("name=\"language\"", "\r\n\r\nen\r\n")
                .contains("name=\"prompt\"", "Tinker, Izzy");
    }

    @Test
    void openAiTranslatesThroughItsTranslationEndpoint() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"text\":\"good morning\"}"));

        ears(OpenAiTranscriptionProvider.Shape.OPENAI)
                .transcribe(
                        audio,
                        TranscriptionRequest.builder()
                                .translateToEnglish(true)
                                .languageCode("hi-IN")
                                .model("ignored")
                                .build());

        RecordedRequest sent = server.takeRequest();
        String form = sent.getBody().readString(StandardCharsets.UTF_8);
        assertThat(sent.getPath()).isEqualTo("/v1/audio/translations");
        assertThat(form).contains("whisper-1").doesNotContain("name=\"language\"");
    }

    @Test
    void xaiTranscribesAndReportsTheLanguageItHeard() throws Exception {
        server.enqueue(
                new MockResponse()
                        .setBody("{\"text\":\"namaste\",\"language\":\"hi\",\"duration\":1.2}"));

        TranscriptionResponse heard =
                ears(OpenAiTranscriptionProvider.Shape.XAI)
                        .transcribe(audio, TranscriptionRequest.builder().build());

        assertThat(heard.getText()).isEqualTo("namaste");
        assertThat(heard.getLanguageCode()).isEqualTo("hi");
        RecordedRequest sent = server.takeRequest();
        assertThat(sent.getPath()).isEqualTo("/v1/stt");
        assertThat(sent.getBody().readString(StandardCharsets.UTF_8))
                .doesNotContain("name=\"model\"");
    }

    @Test
    void xaiSendsAModelOnlyWhenOneIsGiven() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"text\":\"hi\"}"));

        ears(OpenAiTranscriptionProvider.Shape.XAI)
                .transcribe(audio, TranscriptionRequest.builder().model("grok-stt").build());

        assertThat(server.takeRequest().getBody().readString(StandardCharsets.UTF_8))
                .contains("name=\"model\"", "grok-stt");
    }

    @Test
    void refusesWhatItCannotDoRatherThanIgnoringIt() {
        OpenAiTranscriptionProvider xai = ears(OpenAiTranscriptionProvider.Shape.XAI);
        OpenAiTranscriptionProvider openai = ears(OpenAiTranscriptionProvider.Shape.OPENAI);

        assertThatThrownBy(
                        () ->
                                xai.transcribe(
                                        audio,
                                        TranscriptionRequest.builder()
                                                .translateToEnglish(true)
                                                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not translate");
        assertThatThrownBy(
                        () ->
                                openai.transcribe(
                                        audio,
                                        TranscriptionRequest.builder()
                                                .withTimestamps(true)
                                                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timestamps");
        assertThatThrownBy(
                        () ->
                                openai.transcribe(
                                        new File(dir.toFile(), "missing.wav"),
                                        TranscriptionRequest.builder().build()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void aReplyWithoutATranscriptIsAFailure() {
        server.enqueue(new MockResponse().setBody("{\"duration\":1}"));
        server.enqueue(new MockResponse().setBody("not json"));
        OpenAiTranscriptionProvider xai = ears(OpenAiTranscriptionProvider.Shape.XAI);
        TranscriptionRequest request = TranscriptionRequest.builder().build();

        assertThatThrownBy(() -> xai.transcribe(audio, request))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("no transcript");
        assertThatThrownBy(() -> xai.transcribe(audio, request))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("not JSON");
    }
}
