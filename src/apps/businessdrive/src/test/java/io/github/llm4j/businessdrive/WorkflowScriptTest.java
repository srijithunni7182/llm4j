package io.github.llm4j.businessdrive;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.loom.cli.WeaveCLI;
import org.junit.jupiter.api.Test;

/**
 * The script's own checks in the build: weave check (load-time rules, the golden-case gate, the
 * policy exits) and the trajectory tests in tests/, all on scripted models with no key.
 */
class WorkflowScriptTest {

    @Test
    void theScriptPassesWeaveCheck() {
        assertThat(WeaveCLI.run("check", "businessdrive.loom", "--no-env", "--classes", "target/classes")).isZero();
    }

    @Test
    void everyTrajectoryCasePasses() {
        assertThat(WeaveCLI.run("test", "businessdrive.loom", "--tests", "tests", "--classes", "target/classes")).isZero();
    }

    @Test
    void theWiringRunsOnAMockModelAtNoCost() {
        assertThat(WeaveCLI.run("eval", "businessdrive.loom", "--mock", "--classes", "target/classes")).isZero();
    }
}
