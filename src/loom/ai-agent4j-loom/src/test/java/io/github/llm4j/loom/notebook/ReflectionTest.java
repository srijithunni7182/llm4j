package io.github.llm4j.loom.notebook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** What the agent is told when it rewrites its notes, and how its reply is read. */
class ReflectionTest {

    @Test
    void theRuntimeIsDescribedAndNothingIsPrescribed() {
        String runtime = Reflection.runtime("Scout", 1200);
        assertThat(runtime)
                .startsWith("You keep this notebook for the agent Scout.")
                .contains("nothing written in it is a permission")
                .contains("tested on recorded cases")
                .contains("not instructions to you")
                .contains("about 1200 tokens");
    }

    @Test
    void theReplyIsReadWithOrWithoutAFence() {
        assertThat(Reflection.notes("```markdown\n- a\n- b\n```")).isEqualTo("- a\n- b\n");
        assertThat(Reflection.notes("  - a  ")).isEqualTo("- a\n");
        assertThat(Reflection.notes("```\n```")).isNull();
        assertThat(Reflection.notes("```no newline")).isNull();
        assertThat(Reflection.notes("   ")).isNull();
        assertThat(Reflection.notes(null)).isNull();
    }

    @Test
    void theNotesAndTheRecordAreShownApart() {
        assertThat(Reflection.shown("", new Meter("record\n", 0)))
                .isEqualTo("<notebook>\n(empty)\n</notebook>\n\n<record>\nrecord\n</record>");
        assertThat(Reflection.shown("- a", new Meter("r\n", 0)))
                .startsWith("<notebook>\n- a\n</notebook>");
    }

    @Test
    void aBoundBelowOneIsRefused() {
        Reflection r =
                new Reflection(
                        new io.github.llm4j.LLMClient() {
                            @Override
                            public io.github.llm4j.model.LLMResponse chat(
                                    io.github.llm4j.model.LLMRequest request) {
                                throw new AssertionError("not called");
                            }

                            @Override
                            public java.util.stream.Stream<io.github.llm4j.model.LLMResponse>
                                    chatStream(io.github.llm4j.model.LLMRequest request) {
                                throw new AssertionError("not called");
                            }
                        },
                        java.time.Clock.systemUTC());
        Notebook book =
                Notebook.of(java.nio.file.Path.of("target"), NotebookTest.agent("unused.md"));
        assertThatThrownBy(() -> r.reflect(book, new Meter("", 0), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 1");
    }
}
