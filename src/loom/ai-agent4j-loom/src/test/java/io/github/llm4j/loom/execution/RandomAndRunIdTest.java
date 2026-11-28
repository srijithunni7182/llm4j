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

    @Test
    void randomValuesInSiblingNestedObjectsAreDifferent() {
        String script = "workflow Main() {\n    set ids = { a: { id: random(12) }, b: { id: random(12) } }\n    return ids\n}\n";
        RunJournal journal = RunJournal.inMemory();
        HarnessExecutor e = new HarnessExecutor(new LoomParser(new Lexer(script).tokenize()).parseScript(), new ToolRegistry(), new io.github.llm4j.loom.eval.MockModels());
        e.setJournal(journal);
        e.executeWorkflow("Main", Map.of());
        Map<?, ?> ids = (Map<?, ?>) e.getContext().getVariable("result");

        assertThat(((Map<?, ?>) ids.get("a")).get("id")).isNotEqualTo(((Map<?, ?>) ids.get("b")).get("id"));
    }

    private static java.util.List<ScriptValidator.Problem> errors(String source) {
        var script = new LoomParser(new Lexer(source).tokenize()).parseScript();
        var executor = new HarnessExecutor(script, new ToolRegistry(), new io.github.llm4j.loom.eval.MockModels());
        return new ScriptValidator().validate(script, executor.validationContext()).stream()
                .filter(p -> p.severity() == ScriptValidator.Severity.ERROR)
                .toList();
    }

    @Test
    void aVariableThatWouldBeOverwrittenByAModelNameIsRefused() {
        String agent = "agent A { model: \"ollama/llama3\" system: \"s\" }\n";

        assertThat(errors(agent + "workflow Main(answer_model) {\n    delegate \"x\" to A -> answer\n    return answer\n}\n"))
                .anySatisfy(p -> assertThat(p.message()).contains("answer_model").contains("model of the agent"));
        assertThat(errors(agent + "workflow Main() {\n    set answer_model = \"mine\"\n    delegate \"x\" to A -> answer\n    return answer\n}\n"))
                .anySatisfy(p -> assertThat(p.message()).contains("answer_model"));
        assertThat(errors(agent + "workflow Main() {\n    delegate \"x\" to A -> answer\n    return answer_model\n}\n")).isEmpty();
    }

    @Test
    void aKeyedResultGetsNoModelVariable() {
        String script = "agent A { model: \"m1\" system: \"s\" }\nworkflow Main() {\n    set k = \"x\"\n    delegate \"hi\" to A -> out[k]\n    return out\n}\n";
        HarnessExecutor e = new HarnessExecutor(new LoomParser(new Lexer(script).tokenize()).parseScript(), new ToolRegistry(), new io.github.llm4j.loom.eval.MockModels());
        e.initialize();
        e.executeWorkflow("Main", Map.of());

        assertThat(e.getContext().getAll().keySet()).noneMatch(k -> k.endsWith("_model") && k.contains("["));
    }
}
