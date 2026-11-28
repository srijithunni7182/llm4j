package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.parser.LoomParser;
import io.github.llm4j.loom.runtime.RunJournal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@code set x = random(n)} and {@code _runId}: a nonce, a correlation id or a canary word without a
 * Java task, the same on a resume as the first time (FRAMEWORK_GAPS G12).
 */
class RandomAndRunIdTest {

    private static final String SCRIPT =
            "workflow Main() {\n    set token = random(16)\n    set pair = { a: random(8), b: random(8) }\n    return { token: token, pair: pair, run: _runId }\n}\n";

    private static HarnessExecutor executor(io.github.llm4j.loom.runtime.RunJournal journal) {
        HarnessExecutor e = new HarnessExecutor(new LoomParser(new Lexer(SCRIPT).tokenize()).parseScript(), new ToolRegistry(), new io.github.llm4j.loom.eval.MockModels());
        if (journal != null) e.setJournal(journal);
        return e;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> run(HarnessExecutor e) {
        e.executeWorkflow("Main", Map.of());
        return (Map<String, Object>) e.getContext().getVariable("result");
    }

    @Test
    void randomMakesATextOfThatLengthFreshEachRun() {
        Map<String, Object> one = run(executor(null));
        Map<String, Object> two = run(executor(null));

        assertThat((String) one.get("token")).hasSize(16).matches("[A-Za-z0-9]+");
        assertThat(one.get("token")).isNotEqualTo(two.get("token"));
        Map<?, ?> pair = (Map<?, ?>) one.get("pair");
        assertThat(pair.get("a")).isNotEqualTo(pair.get("b"));
    }

    @Test
    void aRunOnTheSameJournalGetsTheSameTextBack() {
        RunJournal journal = RunJournal.inMemory();
        Map<String, Object> first = run(executor(journal));
        Map<String, Object> again = run(executor(journal));

        assertThat(again.get("token")).isEqualTo(first.get("token"));
        assertThat(again.get("pair")).isEqualTo(first.get("pair"));
    }

    @Test
    void theRunIdIsTheHostsWhenItGaveOne() {
        HarnessExecutor e = executor(null);
        e.setRunId("run-42");

        assertThat(run(e)).containsEntry("run", "run-42");
        assertThat((String) run(executor(null)).get("run")).isNotBlank();
    }

    @Test
    void randomTakesALengthWithinItsBounds() {
        assertThatThrownBy(() -> new LoomParser(new Lexer("workflow Main() { set t = random(2) }").tokenize()).parseScript())
                .hasMessageContaining("random(n) takes 4 to 64");
        assertThatThrownBy(() -> new LoomParser(new Lexer("workflow Main() { set t = random(x) }").tokenize()).parseScript())
                .hasMessageContaining("Write random(12)");
    }

    // ---- {name}_model (FRAMEWORK_GAPS G13)

    @Test
    void aDelegatesModelIsKeptBesideItsAnswerAndOnAReplayToo() {
        String script =
                "agent Fast { model: \"xai/grok-4.20-0309-non-reasoning\" system: \"s\" }\n"
                        + "routing Cheap { strategy: fallback  primary: \"gpt-4o\"  fallback: [\"gemini-2.5-flash\"] }\n"
                        + "agent Routed { routing: Cheap system: \"s\" }\n"
                        + "workflow Main() {\n    delegate \"hi\" to Fast -> a\n    delegate \"hi\" to Routed -> b\n    return { a: a_model, b: b_model }\n}\n";
        RunJournal journal = RunJournal.inMemory();
        for (int pass = 0; pass < 2; pass++) {
            HarnessExecutor e = new HarnessExecutor(new LoomParser(new Lexer(script).tokenize()).parseScript(), new ToolRegistry(), new io.github.llm4j.loom.eval.MockModels());
            e.setJournal(journal);
            e.initialize();
            e.executeWorkflow("Main", Map.of());
            assertThat(e.getContext().getVariable("result"))
                    .isEqualTo(Map.of("a", "xai/grok-4.20-0309-non-reasoning", "b", "routing:Cheap"));
        }
    }
}
