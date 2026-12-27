package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** An agent's notes follow its own prompt, under a heading that says whose they are. */
class AgentPromptsNotebookTest {

    @Test
    void notesFollowThePromptAndNoNotesChangeNothing() {
        assertThat(AgentPrompts.withNotebook("You are Scout.", "- skip on-call roles\n"))
                .isEqualTo(
                        "You are Scout.\n\n"
                                + AgentPrompts.NOTEBOOK_HEADING
                                + "\n- skip on-call roles");
        assertThat(AgentPrompts.withNotebook("", "- a"))
                .isEqualTo(AgentPrompts.NOTEBOOK_HEADING + "\n- a");
        assertThat(AgentPrompts.withNotebook("You are Scout.", "  ")).isEqualTo("You are Scout.");
        assertThat(AgentPrompts.withNotebook("You are Scout.", null)).isEqualTo("You are Scout.");
    }
}
