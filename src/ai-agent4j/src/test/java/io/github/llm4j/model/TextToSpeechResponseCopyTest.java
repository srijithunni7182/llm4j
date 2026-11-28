package io.github.llm4j.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TextToSpeechResponseCopyTest {

    @Test
    void changingTheBytesGivenOrReadDoesNotChangeTheResponse() {
        byte[] given = {1, 2, 3};
        TextToSpeechResponse response = new TextToSpeechResponse(given, "audio/wav");

        given[0] = 9;
        response.getAudioData()[1] = 9;

        assertThat(response.getAudioData()).containsExactly(1, 2, 3);
    }
}
