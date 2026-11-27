package io.github.llm4j.examples.tinker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.model.TextToSpeechRequest;
import io.github.llm4j.model.TextToSpeechResponse;
import io.github.llm4j.secret.InMemorySecretStore;
import io.github.llm4j.secret.SecretRef;
import java.util.Map;
import org.junit.jupiter.api.Test;

class XaiVoiceTest {

    private static final String FAKE_KEY = "xai-test-000";
    private final FakeWeb web = new FakeWeb();
    private final InMemorySecretStore store = new InMemorySecretStore();

    private XaiVoice voice(String name) {
        store.put("XAI_API_KEY", FAKE_KEY);
        return new XaiVoice(web, SecretRef.of(store, "XAI_API_KEY"), name);
    }

    @Test
    void speaksThroughTheTtsEndpointWithTheChosenVoice() throws Exception {
        web.answer(XaiVoice.ENDPOINT, new Web.Reply(200, Map.of("content-type", "audio/mpeg"), new byte[] {1, 2, 3}));

        TextToSpeechResponse audio = voice("eve").generateSpeech(TextToSpeechRequest.builder().text("Bzzt!").build());

        assertThat(audio.getAudioData()).containsExactly(1, 2, 3);
        assertThat(audio.getContentType()).contains("audio/mpeg");
        FakeWeb.Call call = web.calls.get(0);
        assertThat(call.method()).isEqualTo("POST");
        assertThat(call.headers()).containsEntry("Authorization", "Bearer " + FAKE_KEY);
        assertThat(new ObjectMapper().readTree(call.body()).toString())
                .isEqualTo("{\"text\":\"Bzzt!\",\"voice_id\":\"eve\",\"language\":\"en\"}");
    }

    @Test
    void aBlankVoiceFallsBackToTheDefault() {
        assertThat(voice(" ").voice()).isEqualTo(XaiVoice.DEFAULT_VOICE);
        assertThat(voice(null).voice()).isEqualTo(XaiVoice.DEFAULT_VOICE);
    }

    @Test
    void aRefusalNamesTheStatusButNeverTheKey() {
        web.answer(XaiVoice.ENDPOINT, 401, "{\"error\":\"bad key\"}");

        assertThatThrownBy(() -> voice("rex").generateSpeech(TextToSpeechRequest.builder().text("hi").build()))
                .hasMessageContaining("HTTP 401")
                .hasMessageNotContaining(FAKE_KEY);
    }

    @Test
    void longTextIsCutAtASentenceEnd() {
        String text = "Short sentence. ".repeat(200);

        String clipped = XaiVoice.clip(text);

        assertThat(clipped.length()).isLessThanOrEqualTo(XaiVoice.MAX_CHARS);
        assertThat(clipped).endsWith("sentence.");
        assertThat(XaiVoice.clip("Hello.")).isEqualTo("Hello.");
    }

    @Test
    void validationFailsWithoutAKeyAndNamesOnlyTheSecret() {
        XaiVoice unkeyed = new XaiVoice(web, SecretRef.of(new InMemorySecretStore(), "XAI_API_KEY"), "rex");

        assertThatThrownBy(unkeyed::validate).hasMessageContaining("secret:XAI_API_KEY");
        assertThat(unkeyed.getProviderName()).isEqualTo("xai-tts");
    }
}
