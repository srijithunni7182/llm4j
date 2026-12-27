package io.github.llm4j.loom.host;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.loom.ast.DecisionDef;
import io.github.llm4j.loom.autonomy.Candidates;
import io.github.llm4j.loom.autonomy.CaseSource;
import io.github.llm4j.loom.autonomy.EpochReplay;
import io.github.llm4j.loom.autonomy.LevelState;
import io.github.llm4j.loom.autonomy.Names;
import io.github.llm4j.loom.autonomy.ReplayEngine;
import io.github.llm4j.loom.execution.HarnessExecutor;
import io.github.llm4j.loom.runtime.FileRunJournal;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * {@code when the agent changes: test it on past cases} on a host: before the first case under a
 * changed agent (a new prompt, a rewritten notebook), the old agent's recorded cases are replayed
 * under the new one, and the new agent keeps only the rung that replay earns. A replay reads each
 * case's run from its journal, stops as soon as the agent has proposed, and never runs a task after
 * the decision, so nothing is sent or written again.
 *
 * <p>For a host with file persistence, whose runs live in {@code runs/<id>} under its folder.
 */
final class HostReplay implements HarnessExecutor.Inheritance {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final io.github.llm4j.loom.autonomy.Ledger ledger;
    private final Path autonomyDir;
    private final Path scriptFile;
    private final Function<io.github.llm4j.loom.ast.LoomScript, HarnessExecutor> blank;
    private final Clock clock;

    /**
     * @param ledger the ledger the cases are in
     * @param store the host's persistence folder
     * @param scriptFile the script the host runs, which the replay loads as the new agent
     * @param blank an executor for the loaded script, configured as the host configures one
     *     (models, tools, tasks, prompts, notebooks), with no journal of its own
     */
    HostReplay(
            io.github.llm4j.loom.autonomy.Ledger ledger,
            Path store,
            Path scriptFile,
            Function<io.github.llm4j.loom.ast.LoomScript, HarnessExecutor> blank,
            Clock clock) {
        this.ledger = ledger;
        this.autonomyDir = store.resolve("autonomy");
        this.scriptFile = scriptFile.toAbsolutePath();
        this.blank = blank;
        this.clock = clock;
    }

    @Override
    public HarnessExecutor.Inherited inherited(
            DecisionDef def, String scope, LevelState old, String identity) {
        return replay(def).inherited(def, scope, old, identity);
    }

    @Override
    public HarnessExecutor.Inherited inheritedRung(
            DecisionDef def, String scope, String oldRung, int oldEpoch, String identity) {
        return replay(def).inheritedRung(def, scope, oldRung, oldEpoch, identity);
    }

    private EpochReplay replay(DecisionDef def) {
        ReplayEngine engine =
                new ReplayEngine(
                        ledger,
                        autonomyDir.resolve(Names.check(def.getName())).resolve("replays"),
                        source(),
                        candidates(),
                        clock);
        return new EpochReplay(engine, scriptFile);
    }

    /** A case's run, from the folder its ledger record names. */
    CaseSource source() {
        return locator -> {
            Path dir = Path.of(locator);
            Path journal = dir.resolve("journal.json");
            Path record = dir.resolve("run.json");
            if (!Files.exists(journal) || !Files.exists(record)) return Optional.empty();
            try {
                Map<?, ?> run = JSON.readValue(record.toFile(), Map.class);
                Map<String, String> inputs = new LinkedHashMap<>();
                if (run.get("inputs") instanceof Map<?, ?> m)
                    m.forEach(
                            (k, v) ->
                                    inputs.put(
                                            String.valueOf(k),
                                            v == null ? null : String.valueOf(v)));
                return Optional.of(
                        new CaseSource.OpenedRun(
                                new FileRunJournal(journal),
                                String.valueOf(run.get("workflow")),
                                inputs,
                                scriptFile));
            } catch (IOException e) {
                throw new UncheckedIOException(
                        "the run record " + record + " could not be read", e);
            }
        };
    }

    private Candidates candidates() {
        return (loaded, script, baseDir, run, journal) -> {
            HarnessExecutor ex = blank.apply(loaded);
            ex.setJournal(journal);
            return ex;
        };
    }
}
