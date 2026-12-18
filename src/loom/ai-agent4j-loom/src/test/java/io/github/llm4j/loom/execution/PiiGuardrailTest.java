package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.parser.LoomParser;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** guardrail (PII) looks at the workflow's own values, not at the runtime's (such as {@code _runId}). */
class PiiGuardrailTest {

    private static final String SCRIPT =
            """
            workflow Main(brief) {
                guardrail (PII) {
                    return "ran"
                } on_violation {
                    return "blocked"
                }
            }
            """;

    private static Object run(String brief) {
        HarnessExecutor e =
                new HarnessExecutor(
                        new LoomParser(new Lexer(SCRIPT).tokenize()).parseScript(),
                        new ToolRegistry(),
                        new io.github.llm4j.loom.eval.MockModels());
        e.executeWorkflow("Main", Map.of("brief", brief));
        return e.getContext().getVariable("result");
    }

    @Test
    void aCleanBriefRunsTheBodyThoughTheRunIdHasDigits() {
        assertThat(run("A reel about morning coffee")).isEqualTo("ran");
    }

    @Test
    void aBriefWithAnEmailAddressTakesTheViolationBranch() {
        assertThat(run("Write to jane.doe@example.com about it")).isEqualTo("blocked");
    }
}
