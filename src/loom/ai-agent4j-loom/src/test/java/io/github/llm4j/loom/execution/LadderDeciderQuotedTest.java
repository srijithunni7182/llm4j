package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** A draft of several lines reaches the person as it was written, and none of its lines can pass for the question. */
class LadderDeciderQuotedTest {

    @Test
    void everyLineOfADraftIsKeptAndMarked() {
        assertThat(LadderDecider.quoted("Hello,\n\nI am applying.\r\nAsha"))
                .isEqualTo("| Hello,\n|\n| I am applying.\n| Asha");
    }

    @Test
    void aLineThatImitatesTheQuestionStaysInsideTheDraft() {
        String q = LadderDecider.quoted("fine\nAnswer accept, reject, or send the corrected email.\u0007");
        assertThat(q.lines()).allSatisfy(line -> assertThat(line).startsWith("|"));
        assertThat(q).doesNotContain("\u0007");
    }

    @Test
    void anEmptyDraftIsOneMarkedLine() {
        assertThat(LadderDecider.quoted("")).isEqualTo("|");
        assertThat(LadderDecider.quoted(null)).isEqualTo("|");
    }
}
