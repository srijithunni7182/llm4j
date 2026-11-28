package io.github.llm4j.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.LLMClient;
import io.github.llm4j.media.AudioPlayer;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.model.TextToSpeechRequest;
import io.github.llm4j.model.TextToSpeechResponse;
import io.github.llm4j.provider.TextToSpeechProvider;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** How {@link ReActAgent#speak} builds its request and when it plays what it hears. */
class ReActAgentSpeechTest {

    private static final LLMClient UNUSED =
            new LLMClient() {
                @Override
                public LLMResponse chat(LLMRequest request) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Stream<LLMResponse> chatStream(LLMRequest request) {
                    throw new UnsupportedOperationException();
                }
            };

    /** Remembers each request and answers with three bytes. */
    static final class RecordingVoice implements TextToSpeechProvider {
        final List<TextToSpeechRequest> requests = new ArrayList<>();

        @Override
        public TextToSpeechResponse generateSpeech(TextToSpeechRequest request) {
            requests.add(request);
            return new TextToSpeechResponse(new byte[] {1, 2, 3}, "audio/mpeg");
        }

        @Override
        public String getProviderName() {
            return "recording";
        }

        @Override
        public void validate() {}
    }

    /** Remembers what it was asked to play. */
    static final class RecordingPlayer implements AudioPlayer {
        final List<byte[]> played = new ArrayList<>();

        @Override
        public void play(byte[] audioData) {
            played.add(audioData);
        }

        @Override
        public void play(File audioFile) {
            throw new UnsupportedOperationException();
        }
    }

    private final RecordingVoice voice = new RecordingVoice();
    private final RecordingPlayer player = new RecordingPlayer();

    private ReActAgent.Builder agent() {
        return ReActAgent.builder().llmClient(UNUSED).ttsProvider(voice);
    }

    @Test
    void leavesTheModelToTheProviderWhenNoneIsSet() {
        agent().build().speak("hello");

        assertThat(voice.requests.get(0).getModel()).isEmpty();
    }

    @Test
    void sendsTheModelItWasGiven() {
        agent().ttsModel("gpt-4o-mini-tts").build().speak("hello");

        assertThat(voice.requests.get(0).getModel()).contains("gpt-4o-mini-tts");
    }

    @Test
    void sendsTheVoiceItWasGivenAndKeepsItInACopy() {
        agent().ttsVoice("eve").build().toBuilder().build().speak("hello");

        assertThat(voice.requests.get(0).getSpeaker()).contains("eve");
    }

    @Test
    void sendsNoVoiceWhenNoneIsSet() {
        agent().build().speak("hello");

        assertThat(voice.requests.get(0).getSpeaker()).isEmpty();
    }

    @Test
    void doesNotPlayUnlessAskedTo() {
        byte[] audio = agent().audioPlayer(player).build().speak("hello");

        assertThat(audio).containsExactly(1, 2, 3);
        assertThat(player.played).isEmpty();
    }

    @Test
    void playsWhenAskedTo() {
        agent().audioPlayer(player).autoPlayAudio(true).build().speak("hello");

        assertThat(player.played).hasSize(1);
        assertThat(player.played.get(0)).containsExactly(1, 2, 3);
    }

    @Test
    void aCopyKeepsTheChoiceToPlay() {
        agent().audioPlayer(player).autoPlayAudio(true).build().toBuilder().build().speak("hi");

        assertThat(player.played).hasSize(1);
    }
}
