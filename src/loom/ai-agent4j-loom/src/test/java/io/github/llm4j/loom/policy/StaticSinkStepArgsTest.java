package io.github.llm4j.loom.policy;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskRegistry;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.loom.execution.ScriptValidator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code weave check} follows a model-written value into the arguments of a step that changes
 * things ({@code run} of a task whose effect is CHANGES, {@code use} of a tool that changes), the
 * exits the runtime guards, and not only to a workflow's return.
 */
class StaticSinkStepArgsTest {

    @TempDir Path dir;

    private static final String HEAD = StaticSinkPathErrorsTest.HEAD
            + "tool Hook { use: webhook  url: \"https://hooks.example.com/x\"  format: json  effect: changes }\n"
            + "tool Feed { use: webhook  url: \"https://hooks.example.com/y\"  format: json  effect: reads }\n";

    private final TaskRegistry tasks = new TaskRegistry()
            .register(Task.changes("Send", EffectPolicy.DEFAULT, c -> TaskResult.ok()))
            .register(Task.reads("Lookup", c -> TaskResult.ok()));

    private List<String> errors(String workflows) throws Exception {
        Files.createDirectories(dir.resolve("policies"));
        Files.writeString(dir.resolve("policies/house-rules.md"), "## r_one\nBreaking it.\n");
        var s = PolicyParsesTest.parse(HEAD + workflows);
        return new ScriptValidator().validate(s, new ScriptValidator.Context().baseDir(dir).tasks(tasks)).stream()
                .filter(p -> p.severity() == ScriptValidator.Severity.ERROR)
                .map(p -> p.line() + " " + p.construct() + ": " + p.message())
                .filter(m -> m.contains("without a check"))
                .toList();
    }

    private static String main(String body) {
        return "workflow Main(q) {\n  delegate \"{q}\" to W -> reply\n  " + body + "\n  return \"done\"\n}\n";
    }

    @Test
    void anUncheckedAnswerHandedToATaskThatChangesThingsIsAnErrorNamingTheStep() throws Exception {
        assertThat(errors(main("run Send(text = reply) -> sent"))).singleElement().satisfies(m -> assertThat(m)
                .startsWith("9 ").contains("run Send").contains("W, line 8").contains("check <variable> against P"));
    }

    @Test
    void itIsFoundInsideAQuotedArgumentAndAFieldToo() throws Exception {
        assertThat(errors(main("run Send(text = \"Dear {reply}\") -> sent"))).hasSize(1);
        assertThat(errors(main("extract X from reply -> x\n  run Send(text = x.text) -> sent"))).hasSize(1);
    }

    @Test
    void aCheckBeforeTheStepClearsIt() throws Exception {
        assertThat(errors(main("check reply against P using E\n  run Send(text = reply) -> sent"))).isEmpty();
    }

    @Test
    void aCheckedFieldMayBeHandedOnWhileItsUncheckedSiblingMayNot() throws Exception {
        String extract = "extract X from reply -> x\n  check x.text against P using E\n  ";
        assertThat(errors(main(extract + "run Send(text = x.text) -> sent"))).isEmpty();
        assertThat(errors(main(extract + "run Send(text = \"Dear {x.text}\") -> sent"))).isEmpty();
        assertThat(errors(main(extract + "run Send(text = reply) -> sent"))).hasSize(1);
    }

    @Test
    void aFieldCheckedOnOneRoadOnlyIsNotCheckedAfterTheBranch() throws Exception {
        String body = "extract X from reply -> x\n  alt (q == \"a\") {\n    check x.text against P using E\n  }\n  ";
        assertThat(errors(main(body + "run Send(text = x.text) -> sent"))).hasSize(1);
        String both = "extract X from reply -> x\n  check x.text against P using E\n  alt (q == \"a\") {\n    set other = \"y\"\n  }\n  ";
        assertThat(errors(main(both + "run Send(text = x.text) -> sent"))).isEmpty();
    }

    @Test
    void bindingTheVariableAgainForgetsTheCheckedField() throws Exception {
        String body = "extract X from reply -> x\n  check x.text against P using E\n  delegate \"{q}\" to W -> again\n  extract X from again -> x\n  ";
        assertThat(errors(main(body + "run Send(text = x.text) -> sent"))).hasSize(1);
    }

    @Test
    void aTaskThatOnlyReadsIsNotAnExit() throws Exception {
        assertThat(errors(main("run Lookup(text = reply) -> found"))).isEmpty();
    }

    @Test
    void whatNoModelWroteMayBeHandedOn() throws Exception {
        assertThat(errors(main("extract X from reply -> x\n  run Send(n = x.n, kind = x.kind, note = \"fixed {q}\") -> sent"))).isEmpty();
    }

    @Test
    void aTaskWeaveCannotSeeIsLeftToTheRuntime() throws Exception {
        assertThat(errors(main("run Unknown(text = reply) -> sent"))).isEmpty();
    }

    @Test
    void aToolThatChangesThingsIsAnExitAndOneThatReadsIsNot() throws Exception {
        assertThat(errors(main("use Hook(text = reply) -> sent"))).singleElement().satisfies(m -> assertThat(m).contains("use Hook"));
        assertThat(errors(main("use Feed(text = reply) -> got"))).isEmpty();
    }

    @Test
    void theStepInsideALoopOrABranchIsFollowedToo() throws Exception {
        assertThat(errors(main("alt (q == \"a\") {\n    run Send(text = reply) -> sent\n  }"))).hasSize(1);
        assertThat(errors("workflow Main(q) {\n  delegate \"{q}\" to W -> reply\n  loop until (done == \"yes\") max 2 {\n    run Send(text = reply) -> done\n  }\n  return \"x\"\n}\n")).hasSize(1);
    }
}
