package io.github.llm4j.loom.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code weave run} runs Main, else the script's only workflow; a missing name or a choice among
 * several is one line that lists the workflows, not a stack trace (FRAMEWORK_GAPS G17).
 */
class WorkflowChoiceTest {

    @TempDir Path dir;

    private final PrintStream realErr = System.err;
    private final PrintStream realOut = System.out;
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private int run(String... args) {
        System.setErr(new PrintStream(err, true));
        System.setOut(new PrintStream(out, true));
        return WeaveCLI.commandLine().execute(args);
    }

    @AfterEach
    void restore() {
        System.setErr(realErr);
        System.setOut(realOut);
    }

    private Path script(String body) throws Exception {
        return Files.writeString(dir.resolve("flow.loom"), body);
    }

    @Test
    void theOnlyWorkflowRunsWhateverItIsCalled() throws Exception {
        assertThat(run("run", script("workflow Weather() { return \"sunny\" }\n").toString(), "--quiet")).isZero();
        assertThat(out.toString()).contains("Executing workflow: Weather");
    }

    @Test
    void mainIsChosenAmongSeveral() throws Exception {
        assertThat(run("run", script("workflow Other() { return \"no\" }\nworkflow Main() { return \"yes\" }\n").toString(), "--quiet")).isZero();
        assertThat(out.toString()).contains("Executing workflow: Main");
    }

    @Test
    void severalWithoutMainAskForOneByName() throws Exception {
        assertThat(run("run", script("workflow A() { return \"a\" }\nworkflow B() { return \"b\" }\n").toString())).isEqualTo(2);
        assertThat(err.toString()).contains("has no workflow named Main").contains("Its workflows: A, B.").contains("-w NAME").doesNotContain("Exception");
    }

    @Test
    void aNameTheScriptDoesNotHaveListsTheOnesItHas() throws Exception {
        assertThat(run("run", script("workflow Weather() { return \"x\" }\n").toString(), "-w", "Wether")).isEqualTo(2);
        assertThat(err.toString()).contains("has no workflow named Wether").contains("Its workflows: Weather.").doesNotContain("Exception");
    }
}
