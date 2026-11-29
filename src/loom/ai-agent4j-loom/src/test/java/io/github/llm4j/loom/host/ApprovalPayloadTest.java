package io.github.llm4j.loom.host;

import static io.github.llm4j.loom.host.HostEnv.suspended;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An approver must see exactly what they approve. The question's text masks personal data, as do
 * the audit log and the trace; the exact arguments of the step go to the host instead, through the
 * question listener and {@link LoomHost#payload}, and survive a restart with the run's journal.
 */
class ApprovalPayloadTest {

    @TempDir Path dir;

    private static final String MESSAGE = "Mail ana@example.com about https://shop.example.com/go/abc";
    private static final String SCRIPT =
            HostEnv.AGENTS
                    + "workflow Main() {\n"
                    + "    run Notify(msg = \"" + MESSAGE + "\") approve \"Send it?\" -> sent\n"
                    + "}\n";

    private record Asked(String runId, String stepId, String prompt, Map<String, Object> payload) {}

    @ParameterizedTest
    @ValueSource(strings = {"file", "jdbc"})
    void theListenerGetsTheExactArgumentsWhileTheQuestionStaysMasked(String kind) {
        List<Asked> asked = Collections.synchronizedList(new ArrayList<>());
        HostEnv env = new HostEnv(kind, dir);
        env.open(SCRIPT, b -> b.questionListener(new QuestionListener() {
            @Override
            public void asked(String runId, String stepId, String prompt, List<String> choices) {
                throw new AssertionError("the host should call the overload with the payload");
            }

            @Override
            public void asked(String runId, String stepId, String prompt, List<String> choices, Map<String, Object> payload) {
                asked.add(new Asked(runId, stepId, prompt, payload));
            }
        }));

        RunOutcome.Suspended s = suspended(env.host.run(RunRequest.of("Main", Map.of()).withRunId("r-pay")));

        assertThat(asked).singleElement().satisfies(a -> {
            assertThat(a.payload()).containsEntry("msg", MESSAGE);
            assertThat(a.prompt()).startsWith("Send it?").doesNotContain("ana@example.com");
        });
        assertThat(env.host.payload("r-pay", s.stepId())).contains(Map.of("msg", MESSAGE));
        assertThat(env.host.run("r-pay").orElseThrow().prompt()).doesNotContain("ana@example.com");
    }

    @ParameterizedTest
    @ValueSource(strings = {"file", "jdbc"})
    void thePayloadIsStillThereAfterARestart(String kind) {
        HostEnv env = new HostEnv(kind, dir).open(SCRIPT);
        RunOutcome.Suspended s = suspended(env.host.run(RunRequest.of("Main", Map.of()).withRunId("r-again")));
        env.reopen(SCRIPT);
        assertThat(env.host.payload("r-again", s.stepId())).contains(Map.of("msg", MESSAGE));
        assertThat(env.host.payload("r-again", "no-such-step")).isEmpty();
        assertThat(env.host.payload("no-such-run", s.stepId())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"file"})
    void aListenerWrittenBeforePayloadsStillHearsTheQuestion(String kind) {
        List<String> asked = Collections.synchronizedList(new ArrayList<>());
        HostEnv env = new HostEnv(kind, dir);
        env.open(SCRIPT, b -> b.questionListener((runId, stepId, prompt, choices) -> asked.add(prompt)));
        env.host.run(RunRequest.of("Main", Map.of()).withRunId("r-old"));
        assertThat(asked).singleElement().satisfies(p -> assertThat(p).startsWith("Send it?"));
    }
}
