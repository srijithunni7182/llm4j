package io.github.llm4j.loom.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

/**
 * A run listener learns what a run spent each time part of it ends: the whole run so far (the
 * journaled spend of earlier parts included) and this part alone, so an application can charge a
 * run once without reading the executor or guessing which one it got.
 */
class RunSpendTest {

    @TempDir Path dir;

    private static final String SCRIPT =
            "budget { tokens: 100000 }\n"
                    + HostEnv.AGENTS
                    + """
            workflow Main() {
                delegate "draft" to Writer -> draft
                human_prompt "Publish? (yes/no)" -> ok
                delegate "review {draft}" to Reviewer -> review
            }
            """;

    private record Told(String status, long run, long part) {}

    @ParameterizedTest
    @ValueSource(strings = {"file", "jdbc"})
    void eachPartOfARunIsReportedWithTheWholeRunsSpendAndItsOwn(String kind) {
        List<Told> told = Collections.synchronizedList(new ArrayList<>());
        HostEnv env = new HostEnv(kind, dir);
        env.open(SCRIPT, b -> b.runListener(new RunListener() {
            @Override
            public void ended(RunRecord record, Map<String, Object> variables) {
                throw new AssertionError("the host should call the overload with the spend");
            }

            @Override
            public void ended(RunRecord record, Map<String, Object> variables, RunSpend spend) {
                told.add(new Told(record.status().name(), spend.run().total().tokens(), spend.thisPart().total().tokens()));
            }
        }));

        env.host.start(RunRequest.of("Main", Map.of()).withRunId("r-spend"));
        HostEnv.await(() -> told.size() == 1, "the suspended part to be reported");
        env.host.answer("r-spend", env.host.run("r-spend").orElseThrow().stepId(), "yes", "asha");
        HostEnv.await(() -> told.size() == 2, "the finished run to be reported");

        assertThat(told).containsExactly(new Told("SUSPENDED", 150, 150), new Told("COMPLETED", 300, 150));
    }

    @ParameterizedTest
    @ValueSource(strings = {"file"})
    void aListenerWrittenBeforeSpendWasReportedStillHearsEveryEnding(String kind) {
        List<String> told = Collections.synchronizedList(new ArrayList<>());
        HostEnv env = new HostEnv(kind, dir);
        env.open(SCRIPT, b -> b.runListener((record, variables) -> told.add(record.status().name())));
        env.host.start(RunRequest.of("Main", Map.of()).withRunId("r-old"));
        HostEnv.await(() -> told.size() == 1, "the suspended part to be reported");
        assertThat(told).containsExactly("SUSPENDED");
    }
}
