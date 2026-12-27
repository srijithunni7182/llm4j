package io.github.llm4j.loom.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.loom.autonomy.CaseSource;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A replay finds each recorded case's run in the folder its ledger record names. */
class HostReplayCaseSourceTest {

    @TempDir Path dir;

    private CaseSource source() {
        return new HostReplay(null, dir, dir.resolve("s.loom"), s -> null, Clock.systemUTC())
                .source();
    }

    @Test
    void aRunWhoseJournalOrRecordIsGoneIsSkipped() throws Exception {
        Path run = Files.createDirectories(dir.resolve("run-1"));
        assertThat(source().open(run.toString())).isEmpty();
        Files.writeString(run.resolve("journal.json"), "{}");
        assertThat(source().open(run.toString())).isEmpty();
    }

    @Test
    void aRunIsOpenedWithItsWorkflowAndInputsAndANullInputStaysNull() throws Exception {
        Path run = Files.createDirectories(dir.resolve("run-2"));
        Files.writeString(run.resolve("journal.json"), "{}");
        Files.writeString(
                run.resolve("run.json"),
                "{\"workflow\": \"Triage\", \"inputs\": {\"amount\": 150, \"note\": null}}");
        Optional<CaseSource.OpenedRun> opened = source().open(run.toString());
        assertThat(opened).isPresent();
        assertThat(opened.get().workflow()).isEqualTo("Triage");
        assertThat(opened.get().inputs()).containsEntry("amount", "150").containsEntry("note", null);
        assertThat(opened.get().script()).isEqualTo(dir.resolve("s.loom").toAbsolutePath());
    }

    @Test
    void aRunWithoutInputsOpensWithNoneAndAnUnreadableRecordSaysWhich() throws Exception {
        Path run = Files.createDirectories(dir.resolve("run-3"));
        Files.writeString(run.resolve("journal.json"), "{}");
        Files.writeString(run.resolve("run.json"), "{\"workflow\": \"Triage\"}");
        assertThat(source().open(run.toString()).orElseThrow().inputs()).isEmpty();

        Files.writeString(run.resolve("run.json"), "not json");
        assertThatThrownBy(() -> source().open(run.toString()))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("run.json");
    }
}
