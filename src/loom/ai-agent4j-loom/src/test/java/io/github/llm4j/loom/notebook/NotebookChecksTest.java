package io.github.llm4j.loom.notebook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.autonomy.AgentIdentity;
import io.github.llm4j.loom.execution.HarnessExecutor;
import io.github.llm4j.loom.execution.LoomLoader;
import io.github.llm4j.loom.execution.ToolRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * How a notebook is written in a script, what the checks refuse, and what it changes about an
 * agent.
 */
class NotebookChecksTest {

    @TempDir Path dir;

    static final String DECISION =
            """
            decision Pick {
                proposed by: A
                choices: yes, no
                remember: title, details
                ask: you
                trust { start at watch  never go above suggest  to suggest: after 3 cases over 1 days, agreeing at least 80% }
                when the agent changes: test it on past cases
            }
            workflow W(title, details) { decide Pick -> v  return { v: v } }
            """;

    private LoomScript load(String agentBody) throws Exception {
        Path f =
                Files.writeString(
                        dir.resolve("s.loom"),
                        "agent A { model: \"ollama/m\" system: \"You are A.\" output_schema: { choice: string, reasoning: string, confidence: number } "
                                + agentBody
                                + " }\n"
                                + DECISION);
        return new LoomLoader().load(f.toString());
    }

    private void ready(String agentBody) throws Exception {
        HarnessExecutor e = new HarnessExecutor(load(agentBody), new ToolRegistry(), model -> null);
        e.setBaseDir(dir);
        e.initialize();
    }

    @Test
    void aNotebookIsWrittenAsASettingsBlockOfItsAgent() throws Exception {
        LoomScript s =
                load(
                        "notebook { file: \"notes/a.md\"  max_tokens: 500  reflect_with: \"ollama/big\"  shows: \"title\" }");
        var n = s.getAgents().get(0).getNotebook();
        assertThat(n.getFile()).isEqualTo("notes/a.md");
        assertThat(n.getMaxTokens()).isEqualTo(500);
        assertThat(n.getReflectWith()).isEqualTo("ollama/big");
        assertThat(n.getShows()).containsExactly("title");
        assertThat(
                        load("notebook { file: \"a.md\" }")
                                .getAgents()
                                .get(0)
                                .getNotebook()
                                .getMaxTokens())
                .isEqualTo(3000);
        assertThat(load("notebook { file: \"a.md\" }").getAgents().get(0).getNotebook().getShows())
                .isEmpty();
    }

    @Test
    void theChecksRefuseANotebookThatCannotWork() {
        assertThatThrownBy(() -> ready("notebook { shows: \"title\" }"))
                .hasMessageContaining("notebook needs file:");
        assertThatThrownBy(() -> ready("notebook { file: \"../a.md\" }"))
                .hasMessageContaining("notebook file:");
        assertThatThrownBy(() -> ready("notebook { file: \"https://x/a.md\" }"))
                .hasMessageContaining("must be a local file");
        assertThatThrownBy(() -> ready("notebook { file: \"a.md\" colour: \"red\" }"))
                .hasMessageContaining("unknown notebook setting colour");
        assertThatThrownBy(() -> ready("notebook { file: \"a.md\" max_tokens: 0 }"))
                .hasMessageContaining("max_tokens must be a positive whole number");
        assertThatThrownBy(() -> ready("notebook { file: \"a.md\" shows: \"salary\" }"))
                .hasMessageContaining(
                        "notebook shows: salary is not remembered by any decision A proposes");
    }

    @Test
    void aNotebookNeedsADecisionToLearnFrom() throws Exception {
        Path f =
                Files.writeString(
                        dir.resolve("lone.loom"),
                        "agent A { model: \"ollama/m\" notebook { file: \"a.md\" } }\nworkflow W() { return { } }\n");
        HarnessExecutor e =
                new HarnessExecutor(
                        new LoomLoader().load(f.toString()), new ToolRegistry(), model -> null);
        e.setBaseDir(dir);
        assertThatThrownBy(e::initialize).hasMessageContaining("A proposes none");
    }

    @Test
    void notesAreReadIntoThePromptAndChangeTheAgentsIdentityOnlyWhenThereAreAny() throws Exception {
        LoomScript s = load("notebook { file: \"a.md\" }");
        var decision = s.getDecisions().get(0);
        String none = AgentIdentity.of(s, decision, dir, null);
        assertThat(AgentIdentity.of(s, decision, dir, null, "")).isEqualTo(none);
        assertThat(AgentIdentity.of(s, decision, dir, null, "  ")).isEqualTo(none);
        String noted = AgentIdentity.of(s, decision, dir, null, "- skip on-call roles\n");
        assertThat(noted).isNotEqualTo(none);
        assertThat(AgentIdentity.of(s, decision, dir, null, "- skip on-call roles"))
                .as("trailing space aside")
                .isEqualTo(noted);

        HarnessExecutor e = new HarnessExecutor(s, new ToolRegistry(), model -> null);
        e.setNotebookRoot(dir);
        assertThat(e.notebookRoot()).isEqualTo(dir.toAbsolutePath());
        assertThat(e.notebookText(s.getAgents().get(0))).isEmpty();
        Files.writeString(dir.resolve("a.md"), "- skip on-call roles\n");
        HarnessExecutor fresh = new HarnessExecutor(s, new ToolRegistry(), model -> null);
        fresh.setNotebookRoot(dir);
        assertThat(fresh.notebookText(s.getAgents().get(0))).isEqualTo("- skip on-call roles\n");
        Files.writeString(dir.resolve("a.md"), "- rewritten during the run\n");
        assertThat(fresh.notebookText(s.getAgents().get(0)))
                .as("read once per run")
                .isEqualTo("- skip on-call roles\n");
        assertThat(fresh.notebookText(null)).isEmpty();
    }
}
