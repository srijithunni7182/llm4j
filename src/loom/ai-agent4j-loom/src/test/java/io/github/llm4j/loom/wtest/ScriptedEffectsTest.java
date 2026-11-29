package io.github.llm4j.loom.wtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code weave test} meets the exit guard the way a real run does: model-written text handed
 * unchecked to a task that changes things is refused when the script loads (the static check
 * knows the task's effect from its class), where before the scripted stand-in let it through and
 * only a real run failed.
 */
class ScriptedEffectsTest {

    @TempDir Path dir;

    private static final String SCRIPT =
            """
            evaluator E { model: "judge" }
            policy P: "house-rules" checked by E
            agent W { model: "writer"  system: "Write an order number." }
            workflow Main(who) {
                delegate "{who}" to W -> reply
                CHECK
                run IssueRefund(order = reply, amount = 5.0) -> refund
                run ServiceTask(who = reply) -> greeting
                return "ok"
            }
            """;

    @BeforeEach
    void policies() throws Exception {
        Files.createDirectories(dir.resolve("policies"));
        Files.writeString(dir.resolve("policies/house-rules.md"), "## r_one\nBreaking it.\n");
    }

    private List<TestRunner.CaseResult> run(String check, String expect) throws Exception {
        String yaml = Wtest.triageCases(
                "  - name: refund\n    input: { who: Ada }\n    models: { W: \"o-1\" }\n"
                        + "    evaluators: { E: { r_one: clean } }\n"
                        + "    tasks: { IssueRefund: \"R-1\", ServiceTask: \"hi\" }\n"
                        + "    expect:\n" + expect);
        return Wtest.run(dir, SCRIPT.replace("CHECK", check), yaml);
    }

    @Test
    void uncheckedTextHandedToATaskThatChangesThingsIsRefusedBeforeAnyCaseRuns() {
        assertThatThrownBy(() -> run("note \"no check\"", "      result: { contains: ok }\n"))
                .hasMessageContaining("does not pass weave check")
                .hasMessageContaining("run IssueRefund")
                .hasMessageContaining("W, line 5")
                .hasMessageNotContaining("ServiceTask");
    }

    @Test
    void afterACheckTheSameStepRuns() throws Exception {
        assertThat(run("check reply against P using E", "      result: { contains: ok }\n      calls: { IssueRefund: 1, ServiceTask: 1 }\n"))
                .allSatisfy(r -> assertThat(r.failures()).as(r.name()).isEmpty());
    }
}
