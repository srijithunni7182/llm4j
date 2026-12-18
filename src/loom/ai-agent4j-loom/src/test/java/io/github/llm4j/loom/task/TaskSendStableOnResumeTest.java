package io.github.llm4j.loom.task;

import static io.github.llm4j.loom.task.TaskHarness.map;
import static org.junit.jupiter.api.Assertions.*;

import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.loom.runtime.FileRunJournal;
import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.tools.CanonicalArgs;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A task step that changes things records the arguments it is about to send, and the idempotency
 * key, before the first try. A resumed or retried step sends exactly those again, even when its
 * arguments, worked out again, come out different (a value read at run time, a text a model
 * wrote): different arguments must not look like a different call.
 */
class TaskSendStableOnResumeTest {

    private final TaskHarness h = new TaskHarness();

    private static final String SEND =
            """
            workflow Main(body) {
                run Send(to = "team@example.com", body = body, priority = 2) -> receipt
            }
            """;

    private static final String STEP = "Main/s0";

    private void first(String body) {
        h.run(SEND, "Main", Map.of("body", body));
    }

    /** A restarted process: the same journal, and arguments that now work out differently. */
    private void resumeWith(String body) {
        h.trace.clear();
        h.run(SEND, "Main", Map.of("body", body));
    }

    private CrashingJournal dieAfterTheSend() {
        return new CrashingJournal(h.journal, (key, entry) -> entry.kind().equals("effect_done"));
    }

    private void crashAfterTheSend(String body) {
        h.journal = dieAfterTheSend();
        assertThrows(CrashingJournal.Crash.class, () -> first(body));
        h.journal = ((CrashingJournal) h.journal).delegateForTest();
    }

    @Test
    void anUnknownOutcomeStillStopsTheStepWhenTheArgumentsComeOutDifferent() {
        TaskHarness.Probe send = h.changes("Send", c -> TaskResult.value("sent"));
        crashAfterTheSend("Launch is Friday.");

        RuntimeException stopped =
                assertThrows(RuntimeException.class, () -> resumeWith("Launch is on Friday!"));

        assertEquals(1, send.calls.get(), "the email went once and is not sent again");
        assertTrue(stopped.getMessage().contains("outcome is unknown"), stopped.getMessage());
        assertTrue(h.audit.stream().anyMatch(a -> a.startsWith("task_unknown")), h.audit.toString());
        assertTrue(
                h.audit.stream().anyMatch(a -> a.startsWith("task_args_replayed")),
                h.audit.toString());
    }

    @Test
    void anIdempotentStepSendsTheRecordedArgumentsUnderTheRecordedKey() {
        TaskHarness.Probe send = h.idempotent("Send", c -> TaskResult.value("sent"));
        crashAfterTheSend("Launch is Friday.");

        resumeWith("Launch is on Friday!");

        assertEquals(2, send.calls.get());
        assertEquals(
                "Launch is Friday.",
                send.contexts.get(1).args().get("body"),
                "the recorded body, byte for byte, so the receiver can match it");
        assertEquals(
                send.contexts.get(0).idempotencyKey(),
                send.contexts.get(1).idempotencyKey(),
                "the same key, so the receiver can recognise the repeat");
    }

    @Test
    void aStepThatRetriesOnAnUnknownOutcomeRepeatsTheRecordedCallNotANewOne() {
        TaskHarness.Probe send =
                h.register(
                        "Send",
                        TaskEffect.CHANGES,
                        new EffectPolicy(EffectPolicy.OnUnknown.RETRY, false, 0),
                        c -> TaskResult.value("sent"));
        crashAfterTheSend("v1");

        resumeWith("v2");

        assertEquals("v1", send.contexts.get(1).args().get("body"));
        assertEquals(
                1,
                h.journal.all().keySet().stream().filter(k -> k.contains("#effect:Send")).count(),
                "one effect record for the step, not one per version of the arguments");
    }

    @Test
    void anOperatorRetryReplaysTheRecordedArgumentsAndKey() {
        TaskHarness.Probe send = h.changes("Send", c -> TaskResult.value("sent"));
        crashAfterTheSend("v1");
        assertThrows(RuntimeException.class, () -> resumeWith("v2"));
        // an operator checked with the mail provider, found nothing, and asks for a retry
        h.journal.put(STEP, new RunJournal.Entry("retry", "checked: not sent"));

        resumeWith("v3");

        assertEquals(2, send.calls.get());
        assertEquals("v1", send.contexts.get(1).args().get("body"));
        assertEquals(
                send.contexts.get(0).idempotencyKey(), send.contexts.get(1).idempotencyKey());
        assertEquals("sent", map(h.journal.get(STEP).orElseThrow().value()).get("value"));
    }

    @Test
    void aFinishedSendIsReusedWhenTheArgumentsComeOutDifferent() {
        TaskHarness.Probe send = h.changes("Send", c -> TaskResult.value("sent"));
        h.journal = new CrashingJournal(h.journal, (key, entry) -> entry.kind().equals("task"));
        assertThrows(CrashingJournal.Crash.class, () -> first("v1"));
        h.journal = ((CrashingJournal) h.journal).delegateForTest();

        resumeWith("v2");

        assertEquals(1, send.calls.get(), "effect_done was written: the result is reused");
    }

    @Test
    void aCrashBeforeThePendingRecordSendsTheRecordedArgumentsOnce() {
        TaskHarness.Probe send = h.changes("Send", c -> TaskResult.value("sent"));
        h.journal =
                new CrashingJournal(h.journal, (key, entry) -> entry.kind().equals("effect_pending"));
        assertThrows(CrashingJournal.Crash.class, () -> first("v1"));
        h.journal = ((CrashingJournal) h.journal).delegateForTest();
        assertEquals(0, send.calls.get(), "nothing was sent before the pending record");

        resumeWith("v2");

        assertEquals(1, send.calls.get());
        assertEquals("v1", send.contexts.get(0).args().get("body"));
    }

    @Test
    void theRecordHoldsTheArgumentsTheEffectKeyAndTheIdempotencyKey() {
        TaskHarness.Probe send = h.idempotent("Send", c -> TaskResult.value("sent"));
        first("v1");

        Map<String, Object> record = map(h.journal.get(STEP + "#effect-args").orElseThrow().value());
        assertEquals("effect_args", h.journal.get(STEP + "#effect-args").orElseThrow().kind());
        assertEquals(
                Map.of("to", "team@example.com", "body", "v1", "priority", 2L), record.get("args"));
        assertTrue(String.valueOf(record.get("effect")).startsWith(STEP + "#effect:Send:"));
        assertEquals(send.contexts.get(0).idempotencyKey(), record.get("idempotency_key"));
    }

    @Test
    void sameArgumentsOnResumeAreNotReportedAsReplayed() {
        h.idempotent("Send", c -> TaskResult.value("sent"));
        crashAfterTheSend("v1");

        resumeWith("v1");

        assertFalse(
                h.audit.stream().anyMatch(a -> a.startsWith("task_args_replayed")),
                h.audit.toString());
    }

    @Test
    void theRecordSurvivesAFileJournalAndKeepsTheSameArguments(@TempDir Path dir) {
        Path file = dir.resolve("run.json");
        TaskHarness.Probe send = h.idempotent("Send", c -> TaskResult.value("sent"));
        h.journal = new FileRunJournal(file);
        crashAfterTheSend("v1");

        h.journal = new FileRunJournal(file); // read back from disk, as a restarted process would
        resumeWith("v2");

        assertEquals(2, send.calls.get());
        Map<String, Object> before = send.contexts.get(0).args();
        Map<String, Object> after = send.contexts.get(1).args();
        assertEquals(CanonicalArgs.json(before), CanonicalArgs.json(after));
        assertEquals(
                send.contexts.get(0).idempotencyKey(), send.contexts.get(1).idempotencyKey());
    }

    @Test
    void aJournalWithoutTheRecordStillFindsThePendingSendOfTheStep() {
        // written before the arguments were recorded: a pending record under a hash of other
        // arguments, and nothing else
        TaskHarness.Probe send = h.changes("Send", c -> TaskResult.value("sent"));
        h.journal.put(STEP + "#effect:Send:0123456789ab#0", new RunJournal.Entry("effect_pending", ""));

        RuntimeException stopped = assertThrows(RuntimeException.class, () -> first("v2"));

        assertEquals(0, send.calls.get());
        assertTrue(stopped.getMessage().contains("outcome is unknown"), stopped.getMessage());
    }

    @Test
    void aJournalWithoutTheRecordStillReusesAFinishedSendOfTheStep() {
        TaskHarness.Probe send = h.changes("Send", c -> TaskResult.value("sent"));
        h.journal.put(STEP + "#effect:Send:0123456789ab#0", new RunJournal.Entry("effect_failed", "x"));
        h.journal.put(
                STEP + "#effect:Send:ba9876543210#0",
                new RunJournal.Entry("effect_done", Map.of("outcome", "ok", "value", "sent")));

        first("v2");

        assertEquals(0, send.calls.get(), "the finished send is not made again");
        assertEquals("sent", map(h.journal.get(STEP).orElseThrow().value()).get("value"));
    }

    @Test
    void aFailedSendInAnOldJournalIsNotMistakenForThisStepsCall() {
        TaskHarness.Probe send = h.changes("Send", c -> TaskResult.value("sent"));
        h.journal.put(STEP + "#effect:Send:0123456789ab#0", new RunJournal.Entry("effect_failed", "x"));
        h.journal.put("Main/s1#effect:Send:0123456789ab#0", new RunJournal.Entry("effect_pending", ""));

        first("v2");

        assertEquals(1, send.calls.get(), "provably did nothing, and another step's record is its own");
    }

    @Test
    void aTaskThatChangesNothingRecordsNoArguments() {
        h.pure("Send", c -> TaskResult.value("sent"));
        first("v1");
        assertTrue(h.journal.get(STEP + "#effect-args").isEmpty());
    }
}
