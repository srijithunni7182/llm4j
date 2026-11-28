package io.github.llm4j.examples.tinker;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoodTest {

    @ParameterizedTest
    @CsvSource({
        "'[excited] Izzy is overhead!', EXCITED, Izzy is overhead!",
        "'  [Sad]   The vane is broken.', SAD, The vane is broken.",
        "'[proud]Done.', PROUD, Done.",
    })
    void readsTheLeadingTagAndKeepsOnlyTheWords(String reply, Mood mood, String words) {
        Mood.Spoken spoken = Mood.Spoken.parse(reply);

        assertThat(spoken.mood()).isEqualTo(mood);
        assertThat(spoken.words()).isEqualTo(words);
    }

    @Test
    void aMissingTagIsHappyAndKeepsEveryWord() {
        assertThat(Mood.Spoken.parse("Hello there."))
                .isEqualTo(new Mood.Spoken(Mood.HAPPY, "Hello there."));
    }

    @Test
    void anUnknownTagIsHappyAndIsNeverSpoken() {
        assertThat(Mood.Spoken.parse("[furious] Grr."))
                .isEqualTo(new Mood.Spoken(Mood.HAPPY, "Grr."));
    }

    @Test
    void onlyATagAtTheStartCounts() {
        assertThat(Mood.Spoken.parse("I am [sad] today").words()).isEqualTo("I am [sad] today");
    }

    @Test
    void aNullReplyIsAnEmptyHappyOne() {
        assertThat(Mood.Spoken.parse(null)).isEqualTo(new Mood.Spoken(Mood.HAPPY, ""));
    }

    @Test
    void theVocabularyListsEveryMoodForThePrompt() {
        assertThat(Mood.vocabulary())
                .isEqualTo("[happy] [curious] [excited] [thinking] [surprised] [sad] [sleepy] [proud]");
        assertThat(Tinker.PERSONA).contains(Mood.vocabulary());
    }
}
