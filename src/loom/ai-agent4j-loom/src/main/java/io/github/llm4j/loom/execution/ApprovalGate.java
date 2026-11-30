package io.github.llm4j.loom.execution;

import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.tools.CanonicalArgs;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Asks a person before an approved-only tool call runs ({@code approve: [..]} on an agent). The
 * answer is journaled under the step, the tool and a hash of its exact arguments, so a resumed run
 * never asks twice for the same call — and never lets an answer approve a call nobody saw. When the
 * human interface pauses the run ({@link io.github.llm4j.loom.runtime.RunSuspended}), no thread
 * waits for the answer.
 */
final class ApprovalGate {

    private final HarnessExecutor executor;

    ApprovalGate(HarnessExecutor executor) {
        this.executor = executor;
    }

    boolean approve(String agent, String tool, Map<String, Object> args, String thought) {
        String key = key(executor.identityStep(), tool, args);
        RunJournal journal = executor.getJournal();
        String masked = executor.maskPii(String.valueOf(args));
        audit("approval_requested", agent, tool, masked);
        String answer = journal.get(key).map(e -> String.valueOf(e.value())).orElse(null);
        if (answer == null) {
            String question =
                    "Agent "
                            + agent
                            + " wants to call "
                            + tool
                            + " with "
                            + masked // the exact arguments travel in the hints' payload
                            + (thought == null || thought.isBlank()
                                    ? ""
                                    : ". Reason: " + thought.strip())
                            + ". Approve? yes/no";
            answer =
                    executor.humanInterface()
                            .promptHuman(
                                    key,
                                    question,
                                    approvalHints(journal, key, args)); // may pause the run
            journal.put(key, new RunJournal.Entry("human", answer));
        }
        boolean yes = yes(answer);
        audit(yes ? "approval_granted" : "approval_rejected", agent, tool, masked);
        return yes;
    }

    /**
     * Asks before a {@code run} step's task runs (a task with {@code requiresApproval}); journaled
     * like a tool call's approval.
     */
    boolean approveTask(String task, Map<String, Object> args) {
        return approveStep("Task", task, args, null);
    }

    /**
     * Asks before a step runs ({@code run T(...) approve}, {@code use Tool(...) approve}): once,
     * showing the exact arguments with personal data masked. The answer is journaled under the step
     * and a hash of the arguments, so a resumed run never asks again.
     *
     * @param kind {@code Task} or {@code Tool}, for the words of the question
     * @param heading the question's own words from {@code approve "…"}, or null
     */
    boolean approveStep(String kind, String name, Map<String, Object> args, String heading) {
        String key = key(executor.identityStep(), name, args);
        RunJournal journal = executor.getJournal();
        String masked = executor.maskPii(String.valueOf(args));
        audit("approval_requested", null, name, masked);
        String answer = journal.get(key).map(e -> String.valueOf(e.value())).orElse(null);
        if (answer == null) {
            String question =
                    (heading == null || heading.isBlank() ? "" : heading.strip() + "\n")
                            + kind
                            + " "
                            + name
                            + " is about to run with "
                            + masked
                            + ". Approve? yes/no";
            answer =
                    executor.humanInterface()
                            .promptHuman(
                                    key,
                                    question,
                                    approvalHints(journal, key, args)); // may pause the run
            journal.put(key, new RunJournal.Entry("human", answer));
        }
        boolean yes = yes(answer);
        audit(yes ? "approval_granted" : "approval_rejected", null, name, masked);
        return yes;
    }

    /**
     * The exact arguments, kept in the run's journal beside the question (where the run's own
     * values already are), so a host can show an approver what they approve, after a restart too.
     */
    private static io.github.llm4j.loom.runtime.HumanInterface.Hints approvalHints(
            RunJournal journal, String key, Map<String, Object> args) {
        Map<String, Object> exact = new LinkedHashMap<>(args);
        journal.put(
                io.github.llm4j.loom.runtime.HumanInterface.payloadKey(key),
                new RunJournal.Entry("approval_payload", exact));
        return new io.github.llm4j.loom.runtime.HumanInterface.Hints(
                io.github.llm4j.loom.runtime.HumanInterface.Hints.Kind.APPROVAL,
                java.util.List.of("yes", "no"),
                null,
                exact);
    }

    static boolean yes(String answer) {
        String a = answer == null ? "" : answer.trim().toLowerCase(Locale.ROOT);
        return a.equals("yes")
                || a.equals("y")
                || a.equals("ok")
                || a.equals("approve")
                || a.equals("true");
    }

    /** {@code <step>#approve:<tool>:<12 hex of sha-256(tool + canonical json(args))>}. */
    static String key(String step, String tool, Map<String, Object> args) {
        return step + "#approve:" + tool + ":" + CanonicalArgs.hash12(tool, args);
    }

    private void audit(String event, String agent, String tool, String maskedArgs) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("agent", agent);
        data.put("tool", tool);
        data.put("step", executor.currentStep());
        data.put("args", maskedArgs);
        executor.audit(event, data);
        executor.trace(
                TraceEvent.APPROVAL,
                agent,
                event.replace('_', ' ') + ": " + tool + " " + maskedArgs,
                data);
    }
}
