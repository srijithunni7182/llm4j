package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskRegistry;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.parser.LoomParser;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A task finds files beside its script, not beside wherever the program started (FRAMEWORK_GAPS G10). */
class TaskScriptDirectoryTest {

    @Test
    void aTaskIsToldTheFolderOfItsScript(@TempDir Path dir) {
        HarnessExecutor e = new HarnessExecutor(
                new LoomParser(new Lexer("workflow Main() {\n    run Where() -> where\n    return where.value\n}\n").tokenize()).parseScript(),
                new ToolRegistry(),
                new io.github.llm4j.loom.eval.MockModels());
        e.setTaskRegistry(new TaskRegistry().register(Task.reads("Where", c -> TaskResult.value(c.scriptDirectory().map(Path::toString).orElse("none")))));
        e.setBaseDir(dir);

        e.executeWorkflow("Main", Map.of());

        assertThat(e.getContext().getVariable("result")).isEqualTo(dir.toAbsolutePath().normalize().toString());
    }
}
