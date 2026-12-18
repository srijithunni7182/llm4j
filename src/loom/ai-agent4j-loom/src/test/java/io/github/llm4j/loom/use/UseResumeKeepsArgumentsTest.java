package io.github.llm4j.loom.use;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.agent.Tool;
import io.github.llm4j.loom.execution.HarnessExecutor;
import io.github.llm4j.loom.execution.ToolRegistry;
import io.github.llm4j.loom.runtime.FileRunJournal;
import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.model.ToolSchema;
import io.github.llm4j.tools.CanonicalArgs;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A {@code use} step on a tool that changes things records the arguments before the call. A
 * resumed step sends those again, so the tool's own effect journal, which keys a call by its
 * arguments, finds the same record and hands the receiver the same idempotency key.
 */
class UseResumeKeepsArgumentsTest {

    private static final String SRC =
            "workflow Main(draft) { use Notify(text = draft, channel = \"#launch\") -> r }\n";

    /** Dies (an Error nothing catches) on its first call, after the call reached the receiver. */
    static final class Notify implements Tool {
        final List<Map<String, Object>> calls = Collections.synchronizedList(new ArrayList<>());
        boolean dieOnce = true;

        @Override
        public String getName() {
            return "Notify";
        }

        @Override
        public String getDescription() {
            return "posts a note";
        }

        @Override
        public Map<String, Object> getParametersSchema() {
            return ToolSchema.object()
                    .string("text", "the note", true)
                    .string("channel", "where", false)
                    .build();
        }

        @Override
        public String execute(Map<String, Object> args) {
            calls.add(args);
            if (dieOnce) {
                dieOnce = false;
                throw new Crash();
            }
            return "sent";
        }
    }

    static final class Crash extends Error {
        Crash() {
            super("simulated crash after the call", null, false, false);
        }
    }

    private final List<String> audit = Collections.synchronizedList(new ArrayList<>());

    private HarnessExecutor run(Notify notify, RunJournal journal, String draft) {
        ToolRegistry tools = new ToolRegistry();
        tools.register("Notify", notify);
        HarnessExecutor ex =
                new HarnessExecutor(
                        UseStatementTest.parse(SRC),
                        tools,
                        m -> {
                            throw new IllegalStateException("no model");
                        });
        ex.setJournal(journal);
        ex.setAuditLogger(
                new io.github.llm4j.audit.AuditLogger() {
                    @Override
                    public void logAgentDecision(io.github.llm4j.audit.AuditEvent event) {}

                    @Override
                    public void logToolExecution(
                            String s, String t, String i, String o, java.time.Instant ts) {}

                    @Override
                    public void logPromptUsage(String s, String p, String v, java.time.Instant ts) {}

                    @Override
                    public void logConversationEvent(
                            String s, String u, String type, Map<String, Object> data) {
                        audit.add(type + " " + data);
                    }
                });
        ex.initialize();
        ex.executeWorkflow("Main", Map.of("draft", draft));
        return ex;
    }

    @Test
    void aResumedStepSendsTheRecordedArgumentsNotNewOnes() {
        Notify notify = new Notify();
        RunJournal journal = RunJournal.inMemory();
        assertThatThrownBy(() -> run(notify, journal, "Launch is Friday.")).isInstanceOf(Crash.class);

        HarnessExecutor again = run(notify, journal, "Launch is on Friday!");

        assertThat(notify.calls).hasSize(2);
        assertThat(notify.calls.get(1)).containsEntry("text", "Launch is Friday.");
        assertThat(again.getContext().getVariable("r")).isEqualTo("sent");
        assertThat(audit).anyMatch(a -> a.contains("use_args_replayed"));
    }

    @Test
    void theArgumentsReadBackFromAFileJournalHashTheSame(@TempDir Path dir) {
        Path file = dir.resolve("run.json");
        Notify notify = new Notify();
        assertThatThrownBy(() -> run(notify, new FileRunJournal(file), "v1")).isInstanceOf(Crash.class);

        run(notify, new FileRunJournal(file), "v2");

        assertThat(CanonicalArgs.hash12("Notify", notify.calls.get(1)))
                .as("the tool's effect journal keys the call by this hash")
                .isEqualTo(CanonicalArgs.hash12("Notify", notify.calls.get(0)));
    }

    @Test
    void theSameArgumentsAreNotReportedAsReplayed() {
        Notify notify = new Notify();
        RunJournal journal = RunJournal.inMemory();
        assertThatThrownBy(() -> run(notify, journal, "v1")).isInstanceOf(Crash.class);

        run(notify, journal, "v1");

        assertThat(audit).noneMatch(a -> a.contains("use_args_replayed"));
    }
}
