package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.loom.ast.LoomScript;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CTK scenario {@code condition_expressions}: a condition compares two variables with {@code
 * {name}} on the right, joins tests with {@code and}, {@code or}, {@code not} and brackets, and uses
 * {@code contains}, {@code in [...]} and {@code size(...)}; a bare word on the right stays a word.
 */
class ConditionExpressionsCtkTest {

    private static Object run(String limit) throws Exception {
        LoomScript script = new LoomLoader().load(Path.of("../ctk/scripts/condition_expressions.loom").toString());
        HarnessExecutor executor = new HarnessExecutor(script, new ToolRegistry(), new io.github.llm4j.loom.eval.MockModels());
        executor.executeWorkflow("main", Map.of("limit", limit));
        return executor.getContext().getVariable("result");
    }

    @Test
    void everyKindOfConditionDecidesItsBranch() throws Exception {
        assertThat(run("12"))
                .isEqualTo(Map.of("below", "yes", "combined", "yes", "either", "yes", "chosen", "yes", "sized", "yes", "word", "yes"));
    }

    @Test
    void theVariableOnTheRightIsReadAtTheTimeOfTheTest() throws Exception {
        assertThat(run("3")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).containsEntry("below", "no");
    }
}
