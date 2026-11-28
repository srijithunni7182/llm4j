package io.github.llm4j.examples.injectionweather;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.loom.cli.WeaveCLI;
import org.junit.jupiter.api.Test;

/** The script itself, with no model and no network: what weave check, test and audit say. */
class WorkflowTest {

    private static final String SCRIPT = "weather.loom";

    @Test
    void theScriptPassesCheck() {
        assertThat(WeaveCLI.run("check", SCRIPT, "--no-env")).isZero();
    }

    @Test
    void everyCaseOfTheWorkflowPassesAndReachesEveryNode() {
        assertThat(WeaveCLI.run("test", SCRIPT, "--min-coverage", "100")).as("weave test exit code (1: a case failed, 2: a problem)").isZero();
    }

    @Test
    void theAuditHasNoHighFinding() {
        assertThat(WeaveCLI.run("audit", SCRIPT)).as("weave audit exits 1 on a high finding").isZero();
    }
}
