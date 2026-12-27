package io.github.llm4j.loom.notebook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.loom.ast.AgentDef;
import io.github.llm4j.loom.ast.ToolDef;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The notes and every version of them, kept beside the file; a rollback is a new version. */
class NotebookTest {

    @TempDir Path dir;

    static final Instant T = Instant.parse("2026-12-01T09:00:00Z");

    static AgentDef agent(String file) {
        AgentDef a = new AgentDef("Scout");
        AgentDef.NotebookConfig n = new AgentDef.NotebookConfig();
        if (file != null) n.put("file", ToolDef.OptionValue.literal(file), 1);
        a.setNotebook(n);
        return a;
    }

    @Test
    void everyChangeIsANewVersionAndTheSameTextWritesNothing() throws Exception {
        Notebook book = Notebook.of(dir, agent("notes/scout.md"));
        assertThat(book.text()).isEmpty();
        assertThat(book.latest()).isEmpty();
        assertThat(book.lastReflection()).isEmpty();

        assertThat(book.write("- one\n", Notebook.Kind.REFLECTION, "from 3 cases", T)).isPresent();
        assertThat(book.write("- one\n", Notebook.Kind.REFLECTION, "again", T.plusSeconds(60)))
                .isEmpty();
        assertThat(book.write("- one\n- two\n", Notebook.Kind.EDIT, "by you", T.plusSeconds(120)))
                .isPresent();

        assertThat(Files.readString(dir.resolve("notes/scout.md"))).isEqualTo("- one\n- two\n");
        assertThat(book.history())
                .extracting(
                        Notebook.Version::number, Notebook.Version::kind, Notebook.Version::note)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                1, Notebook.Kind.REFLECTION, "from 3 cases"),
                        org.assertj.core.groups.Tuple.tuple(2, Notebook.Kind.EDIT, "by you"));
        assertThat(book.lastReflection()).contains(T);
        assertThat(book.textOf(1)).contains("- one\n");
        assertThat(book.textOf(9)).isEmpty();
        assertThat(book.agent()).isEqualTo("Scout");
        assertThat(book.file())
                .isEqualTo(dir.resolve("notes/scout.md").toAbsolutePath().normalize());
    }

    @Test
    void aRollbackBringsAVersionBackAsANewOne() {
        Notebook book = Notebook.of(dir, agent("scout.md"));
        book.write("- careful\n", Notebook.Kind.REFLECTION, "", T);
        book.write("- careless\n", Notebook.Kind.REFLECTION, "", T.plusSeconds(1));
        assertThat(book.rollback(1, "you", T.plusSeconds(2)))
                .hasValueSatisfying(
                        v -> {
                            assertThat(v.number()).isEqualTo(3);
                            assertThat(v.kind()).isEqualTo(Notebook.Kind.ROLLBACK);
                            assertThat(v.note()).isEqualTo("back to version 1 by you");
                        });
        assertThat(book.text()).isEqualTo("- careful\n");
        assertThat(book.rollback(3, "you", T.plusSeconds(3))).as("already reads so").isEmpty();
        assertThatThrownBy(() -> book.rollback(7, "you", T))
                .hasMessageContaining("has no version 7 (it has 3)");
    }

    @Test
    void theFileMustStayInsideTheFolderAndTheAgentMustKeepANotebook() {
        assertThatThrownBy(() -> Notebook.of(dir, agent("../elsewhere.md")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("outside");
        assertThatThrownBy(() -> Notebook.of(dir, new AgentDef("Plain")))
                .hasMessageContaining("keeps no notebook");
        assertThatThrownBy(() -> Notebook.of(dir, agent(null)))
                .hasMessageContaining("keeps no notebook");
    }

    @Test
    void aDiffMarksWhatWentAndWhatCameInReadingOrder() {
        assertThat(Notebook.diff("a\nb\nc", "a\nc\nd")).containsExactly("- b", "+ d");
        assertThat(Notebook.diff("", "x")).containsExactly("+ x");
        assertThat(Notebook.diff("x", null)).containsExactly("- x");
        assertThat(Notebook.diff("same", "same")).isEmpty();
    }
}
