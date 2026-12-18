package io.github.llm4j.loom.execution;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskNotPerformed;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.loom.ast.RunStmt;
import io.github.llm4j.loom.runtime.ConditionEvaluator;
import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.tools.CanonicalArgs;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runs {@code run Task(...) -> result} steps: code, with a model only when the statement names one
 * ({@code model "…"}), which the task reaches through {@code context.llm()}. Journaled and replayed
 * like a delegate, so a resumed run never asks the model again.
 *
 * <p>A task that {@link TaskEffect#CHANGES changes things} follows the same journal protocol as an
 * effect tool: {@code effect_pending} before the call, {@code effect_done} after it, so a process
 * that dies in between is never silently allowed to repeat a payment. Before the first try it also
 * records the exact arguments and the idempotency key ({@link RecordedSend}), and every later try
 * of the step sends those, so arguments that come out different on a resume cannot turn the same
 * call into a new one.
 */
final class TaskRunner {

    static final String PENDING = "effect_pending";
    static final String DONE = "effect_done";
    static final String FAILED = "effect_failed";
    private static final String RUN_UID_KEY = "#effect-run-uid";

    private final HarnessExecutor executor;

    TaskRunner(HarnessExecutor executor) {
        this.executor = executor;
    }

    void run(RunStmt stmt) {
        String stepId = executor.currentStep();
        String name = stmt.getTaskName();
        executor.requireAllowed(name);
        Task task = executor.getTaskRegistry().get(name);
        if (task == null)
            throw new IllegalStateException("Task not found: " + name); // validated earlier
        String variable = executor.resolveVariableName(stmt.getVariableName());
        RunJournal journal = executor.journal();

        // A resumed run: this step already happened — reuse its recorded result, don't run the
        // task.
        var recorded =
                journal.get(stepId).filter(e -> !"retry".equals(e.kind())); // "retry": an operator
        // asked for the step to
        // be tried again
        boolean operatorRetry =
                journal.get(stepId).filter(e -> "retry".equals(e.kind())).isPresent();
        if (recorded.isPresent() && executor.decisions().asking()) {
            try {
                executor.decisions()
                        .ask(
                                new Ask(
                                        stepId,
                                        "task",
                                        name,
                                        String.valueOf(new java.util.TreeMap<>(arguments(stmt).value())),
                                        ""),
                                true);
            } catch (StepFailure ignored) {
                // no arguments to report for a step that recorded a failure
            }
        }
        if (recorded.isPresent()) {
            RunJournal.Entry entry = recorded.get();
            if ("failed".equals(entry.kind())) {
                fail(stmt, stepId, String.valueOf(entry.value()), null, false, 0, null);
            } else if ("declined".equals(entry.kind())) {
                executor.runFailureHandler(stmt.getOnDeclined(), "not approved");
            } else {
                executor.bind(variable, entry.value(), resultOrigin(task));
                markOk(task, variable, entry.value());
                replayed(name, entry.value());
            }
            return;
        }

        Map<String, Object> args;
        HarnessExecutor.Tracked<Map<String, Object>> argsOrigin;
        try {
            argsOrigin = arguments(stmt);
            args = argsOrigin.value();
        } catch (StepFailure bad) {
            fail(stmt, stepId, bad.getMessage(), bad, true, 0, null);
            return;
        }

        TaskEffect effect = task.effect();
        boolean changes = effect == TaskEffect.CHANGES;
        // An earlier try of this step got as far as recording what it was about to send: send
        // exactly that again, under the same key. Working the arguments out again could give
        // different ones, and different arguments must not look like a different call.
        RecordedSend sent = changes ? RecordedSend.of(journal, stepId).orElse(null) : null;
        if (sent != null) {
            if (!sent.sameArgumentsAs(args)) {
                Map<String, Object> replayedArgs = data(name, effect, null, 0);
                replayedArgs.put(
                        "detail",
                        "the arguments worked out again differ from the ones recorded before the"
                                + " earlier try; the recorded ones are used");
                executor.audit("task_args_replayed", replayedArgs);
            }
            args = sent.args();
        }

        if (executor.decisions().asking()) {
            Object known =
                    executor.decisions()
                            .ask(
                                    new Ask(
                                            stepId,
                                            "task",
                                            name,
                                            String.valueOf(new java.util.TreeMap<>(args)),
                                            ""),
                                    false);
            if (known != null) {
                journal.put(stepId, new RunJournal.Entry("task", known));
                executor.bind(variable, known, resultOrigin(task));
                markOk(task, variable, known);
                replayed(name, known);
                return;
            }
        }

        // What a task that changes things is handed leaves the workflow with it (R6.4).
        if (changes) executor.guardSink("run " + name, args, argsOrigin);
        if (executor.simulatingTasks() && changes) {
            // described, not performed: nobody is asked to approve it, and nothing is recorded as
            // done
            // nothing ran that could have failed, so a simulated step is ok: that is what lets a
            // free mock run reach the end of the workflow
            Map<String, Object> simulated = Map.of("outcome", "simulated");
            executor.bind(variable, simulated, Provenance.NOT_MODEL);
            executor.bindSystem(OK_PREFIX + variable, true);
            Map<String, Object> data = data(name, effect, "simulated", 0);
            data.put("simulated", true);
            executor.trace(TraceEvent.TASK_END, null, name + " → simulated (not run)", data);
            return;
        }

        if ((stmt.isApprove() || task.requiresApproval(args))
                && !executor.approvals()
                        .approveStep("Task", name, args, stmt.getApproveHeading())) {
            if (!stmt.getOnDeclined().isEmpty()) {
                // A no is a person's decision, not a failure: the step binds nothing and the
                // script handles it. Recorded, so a resumed run takes the same road.
                executor.journal().put(stepId, new RunJournal.Entry("declined", name));
                executor.runFailureHandler(stmt.getOnDeclined(), "not approved");
                return;
            }
            fail(
                    stmt,
                    stepId,
                    "a person did not approve running " + name,
                    null,
                    true,
                    0,
                    io.github.llm4j.telemetry.ErrorCategory.REJECTED_BY_HUMAN);
            return;
        }

        EffectPolicy policy = task.policy();
        boolean mayRepeat =
                !changes
                        || policy.idempotent()
                        || policy.onUnknown() == EffectPolicy.OnUnknown.RETRY;
        String effectKey = sent != null ? sent.effectKey() : effectKey(journal, name, args);
        String idempotencyKey = "";

        if (changes) {
            // Decide and claim under the journal's lock (so parallel branches can't all slip under
            // a cap), but act on the decision
            // outside it: an on_failure block can take as long as it likes and must not hold other
            // branches up.
            Object reused = null;
            boolean reuse = false;
            String refusal = null;
            boolean unknownOutcome = false;
            synchronized (journal) {
                RunJournal.Entry earlier = journal.get(effectKey).orElse(null);
                if (earlier != null && DONE.equals(earlier.kind()) && !operatorRetry) {
                    // The same effect was done before the run went back or was resumed: not
                    // repeated, its result is reused.
                    reuse = true;
                    reused = earlier.value();
                } else if (earlier != null
                        && PENDING.equals(earlier.kind())
                        && !mayRepeat
                        && !operatorRetry) {
                    unknownOutcome = true;
                    refusal =
                            name
                                    + " may already have run: an earlier attempt's outcome is unknown, and it changes things and "
                                    + "is not idempotent, so it was not run again. Check whether it happened, then resume the step with a retry.";
                } else if (earlier == null
                        && policy.maxPerRun() > 0
                        && callsSoFar(journal, name) >= policy.maxPerRun()) {
                    refusal =
                            name
                                    + " is limited to "
                                    + policy.maxPerRun()
                                    + " runs per run, and has used them.";
                } else {
                    idempotencyKey =
                            sent != null
                                    ? sent.idempotencyKey()
                                    : idempotencyKey(journal, effectKey);
                    // the arguments and the key first, so a pending record always has them
                    new RecordedSend(args, effectKey, idempotencyKey).writeFor(journal, stepId);
                    journal.put(effectKey, new RunJournal.Entry(PENDING, ""));
                }
            }
            if (reuse) {
                journal.put(stepId, new RunJournal.Entry("task", reused));
                executor.bind(variable, reused, resultOrigin(task));
                markOk(task, variable, reused);
                replayed(name, reused);
                return;
            }
            if (refusal != null) {
                if (unknownOutcome)
                    executor.audit("task_unknown", data(name, effect, "unknown", 0));
                fail(stmt, stepId, refusal, null, true, 0, null);
                return;
            }
        }

        io.github.llm4j.LLMClient model =
                stmt.getModel() == null ? null : executor.clientForTask(name, stmt.getModel());
        TaskContext context =
                TaskContext.of(args, executor.view().getAll(), stepId, idempotencyKey, model, executor.baseDir());
        Map<String, Object> startData = data(name, effect, null, 0);
        String shownArgs =
                executor.maskPii(
                        CanonicalArgs.json(
                                args)); // sorted-key JSON: the same text in every runtime
        startData.put("args", shownArgs);
        startData.put("variable", variable);
        if (stmt.getModel() != null) startData.put("model", stmt.getModel());
        executor.trace(TraceEvent.TASK_START, null, "run " + name, startData);

        int maxAttempts = stmt.getRetryCount() + 1;
        Throwable last = null;
        boolean unknown = false;
        int tried = 0;
        long firstStarted = executor.clock().millis();
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            tried++;
            long started = executor.clock().millis();
            try {
                if (attempt > 0 && stmt.getBackoffMillis() > 0) {
                    executor.sleeper()
                            .sleep(
                                    Duration.ofMillis(
                                            stmt.getBackoffMillis() << Math.min(attempt - 1, 10)));
                }
                TaskResult result =
                        stmt.getTimeoutMillis() > 0
                                ? executor.callWithTimeout(
                                        () -> task.run(context),
                                        stmt.getTimeoutMillis(),
                                        "Task " + name)
                                : task.run(context);
                if (result == null)
                    throw new IllegalStateException(
                            name + " returned no result; a task must return a TaskResult");
                Map<String, Object> value = result.toMap();
                if (changes) journal.put(effectKey, new RunJournal.Entry(DONE, value));
                journal.put(stepId, new RunJournal.Entry("task", value));
                executor.bind(variable, value, resultOrigin(task));
                markOk(task, variable, value);
                Map<String, Object> end =
                        data(name, effect, result.outcome(), executor.clock().millis() - started);
                executor.trace(TraceEvent.TASK_END, null, name + " → " + result.outcome(), end);
                Map<String, Object> audit = new LinkedHashMap<>(end);
                audit.put("args", shownArgs);
                executor.audit("task_run", audit);
                return;
            } catch (TaskNotPerformed notDone) {
                last = notDone; // provably did nothing: the step can be tried again
                if (changes)
                    journal.put(
                            effectKey,
                            new RunJournal.Entry(FAILED, String.valueOf(notDone.getMessage())));
                unknown = false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while running task " + name, e);
            } catch (
                    io.github.llm4j.agent.AgentInterrupt
                            pause) { // includes RunSuspended: waiting for a person is not a failure
                throw pause;
            } catch (Exception e) {
                last = e;
                unknown = changes; // it may have reached the other side
                if (!mayRepeat) break; // and running it again could do it twice
            }
        }
        String message =
                last == null || last.getMessage() == null ? "unknown error" : last.getMessage();
        if (unknown) {
            message =
                    name
                            + " failed and its outcome is unknown"
                            + (mayRepeat
                                    ? ""
                                    : " (it changes things and is not idempotent, so it was not run again)")
                            + ": "
                            + message;
        }
        Map<String, Object> failed = data(name, effect, unknown ? "unknown" : "failed", 0);
        failed.put("error", message);
        failed.put("attempts", tried);
        failed.put("category", executor.failureCategory(last, null).name());
        if (last != null) failed.put("error_type", last.getClass().getSimpleName());
        long spent = executor.clock().millis() - firstStarted;
        if (spent > 0) failed.put("millis", spent);
        executor.trace(TraceEvent.TASK_END, null, name + " failed: " + message, failed);
        fail(stmt, stepId, message, last, true, tried, null);
    }

    /**
     * The step failed: run {@code on_failure} (recording the failure so a resume goes straight
     * there), or fail the run.
     */
    private void fail(
            RunStmt stmt,
            String stepId,
            String message,
            Throwable cause,
            boolean record,
            int attempts,
            io.github.llm4j.telemetry.ErrorCategory category) {
        executor.traceFailure(
                "task",
                stmt.getTaskName(),
                message,
                cause,
                category,
                attempts,
                !stmt.getOnFailure().isEmpty());
        if (stmt.getOnFailure().isEmpty()) {
            throw new RuntimeException("Task " + stmt.getTaskName() + " failed: " + message, cause);
        }
        if (record) executor.journal().put(stepId, new RunJournal.Entry("failed", message));
        executor.runFailureHandler(stmt.getOnFailure(), message);
    }

    /**
     * The hidden variable beside a run result that says whether the task called its outcome ok:
     * what {@code x is ok} reads.
     */
    static final String OK_PREFIX = "_ok:";

    /**
     * Decided here, by the task's own word for success, and kept beside the result so the result
     * keeps exactly the shape it is documented to have.
     */
    private void markOk(Task task, String variable, Object value) {
        String outcome = value instanceof Map<?, ?> map ? String.valueOf(map.get("outcome")) : "";
        executor.bindSystem(OK_PREFIX + variable, task.okOutcomes().contains(outcome));
    }

    private void replayed(String name, Object value) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("task", name);
        if (value instanceof Map<?, ?> m && m.get("outcome") != null)
            d.put("outcome", String.valueOf(m.get("outcome")));
        executor.trace(TraceEvent.TASK_REPLAYED, null, name + ": reused the recorded result", d);
    }

    private Map<String, Object> data(String name, TaskEffect effect, String outcome, long millis) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("task", name);
        d.put("effect", effect.name().toLowerCase(java.util.Locale.ROOT));
        d.put("step", executor.currentStep());
        if (outcome != null) d.put("outcome", outcome);
        if (millis > 0) d.put("millis", millis);
        return d;
    }

    /**
     * The arguments, resolved: a variable keeps its type; an argument that names a variable with no
     * value fails the step (closed, not empty).
     */
    /**
     * A task that uses no model is trusted code: its result is not model-written. One that does is
     * a model's answer like any other (docs/specs/26, R7).
     */
    private static Provenance.Tag resultOrigin(Task task) {
        return task.usesModel() ? Provenance.UNCHECKED : Provenance.NOT_MODEL;
    }

    private HarnessExecutor.Tracked<Map<String, Object>> arguments(RunStmt stmt) {
        return executor.tracked(() -> argumentValues(stmt));
    }

    private Map<String, Object> argumentValues(RunStmt stmt) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (RunStmt.Arg a : stmt.getArgs()) {
            switch (a.kind()) {
                case STRING -> out.put(a.name(), executor.resolve(a.text()));
                case BOOLEAN -> out.put(a.name(), Boolean.valueOf(a.text()));
                case NUMBER -> out.put(a.name(), number(a.text()));
                case REFERENCE -> {
                    // A variable that was never set reads as "" everywhere else in Loom; for a
                    // deterministic step that would fail open.
                    String head =
                            a.text().contains(".")
                                    ? a.text().substring(0, a.text().indexOf('.'))
                                    : a.text();
                    Object value =
                            executor.view().getAll().containsKey(head)
                                    ? ConditionEvaluator.resolvePath(a.text(), executor.view())
                                    : null;
                    if (value == null) {
                        throw new StepFailure(
                                "argument "
                                        + a.name()
                                        + " refers to "
                                        + a.text()
                                        + ", which has no value, so "
                                        + stmt.getTaskName()
                                        + " was not run",
                                null);
                    }
                    executor.touch(a.text());
                    out.put(a.name(), value);
                }
            }
        }
        return out;
    }

    private static Number number(String text) {
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException notInteger) {
            return Double.valueOf(text);
        }
    }

    /**
     * The key of this step's effect record when no try of it recorded its arguments yet: the step,
     * the task and a hash of the arguments.
     *
     * <p>A journal written before the arguments were recorded may hold a record for this step under
     * a hash of other arguments (worked out differently by the try that wrote it). In the same
     * attempt of the step, that record is this call's: it is used, so an unknown outcome still
     * stops the step and a finished call is not made again. In a later attempt after a rewind,
     * different arguments are a call of their own, as before.
     */
    private String effectKey(RunJournal journal, String name, Map<String, Object> args) {
        String identity = executor.identityStep();
        String prefix = identity + "#effect:" + name + ":";
        String fresh = prefix + CanonicalArgs.hash12(name, args) + FIRST_CALL;
        if (!identity.equals(executor.currentStep())) return fresh;
        String pending = null;
        for (Map.Entry<String, RunJournal.Entry> e : journal.all().entrySet()) {
            String key = e.getKey();
            if (!key.startsWith(prefix) || !key.endsWith(FIRST_CALL)) continue;
            if (DONE.equals(e.getValue().kind())) return key;
            if (PENDING.equals(e.getValue().kind())) pending = key;
        }
        return pending != null ? pending : fresh;
    }

    /** A task step makes one call, so its effect key always ends with the first ordinal. */
    private static final String FIRST_CALL = "#0";

    private static long callsSoFar(RunJournal journal, String task) {
        String marker = "#effect:" + task + ":";
        return journal.all().entrySet().stream()
                .filter(e -> e.getKey().contains(marker))
                .filter(
                        e ->
                                PENDING.equals(e.getValue().kind())
                                        || DONE.equals(e.getValue().kind()))
                .count();
    }

    /**
     * Stable across a retry and a resume of this step, and unique to this run, so a payments API
     * can deduplicate.
     */
    private static String idempotencyKey(RunJournal journal, String effectKey) {
        String uid =
                journal.get(RUN_UID_KEY)
                        .map(e -> String.valueOf(e.value()))
                        .orElseGet(
                                () -> {
                                    String fresh = java.util.UUID.randomUUID().toString();
                                    journal.put(
                                            RUN_UID_KEY, new RunJournal.Entry("effect_run", fresh));
                                    return fresh;
                                });
        return CanonicalArgs.sha256Hex(uid + effectKey).substring(0, 32);
    }
}
