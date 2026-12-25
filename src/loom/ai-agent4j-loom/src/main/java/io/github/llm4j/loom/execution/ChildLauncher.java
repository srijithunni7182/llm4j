package io.github.llm4j.loom.execution;

import io.github.llm4j.LLMClient;
import io.github.llm4j.budget.Budget;
import io.github.llm4j.loom.ast.BudgetDef;
import io.github.llm4j.loom.ast.CancelStmt;
import io.github.llm4j.loom.ast.HandleRef;
import io.github.llm4j.loom.ast.NotifyStmt;
import io.github.llm4j.loom.ast.SignalWaitStmt;
import io.github.llm4j.loom.ast.OutcomeStmt;
import io.github.llm4j.loom.ast.RunStmt;
import io.github.llm4j.loom.ast.StartStmt;
import io.github.llm4j.loom.ast.SteerStmt;
import io.github.llm4j.loom.ast.SuperviseDef;
import io.github.llm4j.loom.ast.SuperviseStmt;
import io.github.llm4j.loom.ast.WaitStmt;
import io.github.llm4j.loom.runtime.ChildHandle;
import io.github.llm4j.loom.runtime.ChildStatus;
import io.github.llm4j.loom.runtime.ConditionEvaluator;
import io.github.llm4j.loom.runtime.Generations;
import io.github.llm4j.loom.runtime.RunHalted;
import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.loom.runtime.RunStopped;
import io.github.llm4j.loom.runtime.RunSuspended;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Starts child runs and waits for them (phase 33b). One belongs to each executor.
 *
 * <p>{@code start} writes its journal entry first and then launches, and the child's id is worked
 * out from the step (see {@link ChildIds}), so a parent that is killed anywhere between the two and
 * resumed attaches to the one child. {@code wait} journals what it saw, so a replay returns the
 * same outcome without waiting again.
 */
final class ChildLauncher {

    private static final Logger log = Logger.getLogger(ChildLauncher.class.getName());

    /** Journal kind of a {@code start}: the child's run id and workflow. */
    static final String START = "child";

    /** Journal kind of a {@code wait}: the outcome of each child it waited for. */
    static final String WAIT = "child-wait";

    /**
     * What a child needs to be launched again, kept in memory with its {@link Live}: the arguments
     * the {@code start} resolved (so a re-run binds the same values, with the same provenance), the
     * budgets it was charged to, the invoker's credentials and the label a console knows it by.
     */
    private record Launch(
            String childRun,
            String workflow,
            String label,
            Map<String, Object> args,
            Provenance.Tag argsTag,
            List<Budget> enclosing,
            io.github.llm4j.secret.InvokerCredentials invoker) {}

    /** One run of a child's body: its executor, its task and whether the body has finished. */
    private static final class Attempt {
        final HarnessExecutor run;
        volatile ChildScheduler.Task task;
        volatile boolean done;

        Attempt(HarnessExecutor run) {
            this.run = run;
        }
    }

    /**
     * A child this launcher started: where it was started, its journal, its deadline (wall clock,
     * or null), the most it may still spend in each dimension, how to launch it again, and its
     * current attempt. A child is launched once by {@code start} and again whenever it is re-run
     * over its journal (a rewind; later a signal); the attempt changes and everything else stays,
     * so a watch on the child keeps seeing the live one.
     */
    private static final class Live {
        private final String stepId;
        private final RunJournal journal;
        private final Long deadlineMillis;
        private final long timeoutMillis;
        private final Long capTokens;
        private final Long capCalls;
        private final BigDecimal capCost;
        private final BudgetDef judge;
        private final Launch launch;
        private volatile Attempt attempt;

        Live(
                String stepId,
                RunJournal journal,
                Long deadlineMillis,
                long timeoutMillis,
                Long capTokens,
                Long capCalls,
                BigDecimal capCost,
                BudgetDef judge,
                Launch launch) {
            this.stepId = stepId;
            this.journal = journal;
            this.deadlineMillis = deadlineMillis;
            this.timeoutMillis = timeoutMillis;
            this.capTokens = capTokens;
            this.capCalls = capCalls;
            this.capCost = capCost;
            this.judge = judge;
            this.launch = launch;
        }

        /** The budget of the judge paired with this start, reserved with the child's, or null. */
        BudgetDef judge() {
            return judge;
        }

        String stepId() {
            return stepId;
        }

        RunJournal journal() {
            return journal;
        }

        Long deadlineMillis() {
            return deadlineMillis;
        }

        long timeoutMillis() {
            return timeoutMillis;
        }

        Long capTokens() {
            return capTokens;
        }

        Long capCalls() {
            return capCalls;
        }

        BigDecimal capCost() {
            return capCost;
        }

        Launch launch() {
            return launch;
        }

        HarnessExecutor run() {
            return attempt.run;
        }

        /** The current attempt's task, or null for the instant between creating it and queueing it. */
        ChildScheduler.Task task() {
            return attempt.task;
        }

        /** True while the current attempt's body has not finished. */
        boolean active() {
            return attempt != null && !attempt.done;
        }
    }

    /** The longest a {@code wait} sleeps before it looks at the injected clock again. */
    static final long POLL_MILLIS = 50;

    private final ChildMonitor monitor = new ChildMonitor();

    private final HarnessExecutor executor;
    private final Map<ChildHandle, Live> tasks = new IdentityHashMap<>();

    ChildLauncher(HarnessExecutor executor) {
        this.executor = executor;
    }

    // ---- start ----

    void start(StartStmt stmt) {
        // One start at a time: the limits and the reservation are read and the child registered
        // together, so two branches cannot both take the last of the parent's budget.
        synchronized (tasks) {
            startLocked(stmt);
        }
    }

    private void startLocked(StartStmt stmt) {
        ChildRuns runs = executor.childRuns();
        if (runs == null)
            throw new IllegalStateException(
                    "start needs somewhere to keep the child's run, and this executor was given only"
                            + " a journal. Run it through LoomHost with persistence, or give the executor"
                            + " ChildRuns (HarnessExecutor.setChildRuns). Use call to run a workflow to"
                            + " completion without that.");
        if (stmt.getBudget() == null)
            throw new IllegalStateException(
                    "start " + stmt.getWorkflow() + " has no budget: a child's spending must be capped. Write budget { tokens: 100000 } on the start.");
        checkLimits(stmt);
        SuperviseStmt paired = ChildPairing.superviseOf(executor.loomScript(), stmt);
        BudgetDef pairedJudge = paired != null && !paired.getJudged().isEmpty() ? paired.getBudget() : null;
        reserve(stmt, pairedJudge);
        String bound = boundName(stmt.getTarget()); // a key that is not a plain word is refused before anything starts
        String parentRun = executor.getRunId();
        if (parentRun == null)
            throw new IllegalStateException(
                    "start needs the run's id to work out the child's: call setRunId first");
        String stepId = executor.currentStepId();
        String childRun = ChildIds.derive(parentRun, stepId);

        RunJournal journal = executor.journal();
        Optional<RunJournal.Entry> recorded = journal.get(stepId);
        if (recorded.isPresent()
                && !(recorded.get().value() instanceof Map<?, ?> m && childRun.equals(m.get("run"))))
            throw new IllegalStateException(
                    "the journal entry of " + stepId + " is not a start of child " + childRun
                            + ": the script changed since the run began, or the journal is not this run's");

        HarnessExecutor.Tracked<Map<String, Object>> args =
                executor.tracked(() -> argumentValues(stmt));
        long startedAt =
                recorded.isPresent() && recorded.get().value() instanceof Map<?, ?> m && m.get("at") instanceof Number n
                        ? n.longValue()
                        : executor.nowMillis();
        if (recorded.isEmpty())
            journal.put(
                    stepId,
                    new RunJournal.Entry(
                            START, Map.of("run", childRun, "workflow", stmt.getWorkflow(), "at", startedAt)));
        long timeoutMillis = stmt.getTimeoutMillis() == null ? 0 : stmt.getTimeoutMillis();
        Long deadline = timeoutMillis > 0 ? startedAt + timeoutMillis : null; // wall clock, from the first start
        runs.record(childRun, parentRun, stmt.getWorkflow());

        RunJournal childJournal = runs.openJournal(childRun);
        BudgetDef scripted = executor.loomScript().getBudget();
        Long capTokens = smaller(stmt.getBudget().getTokens(), scripted == null ? null : scripted.getTokens());
        Long capCalls = smaller(stmt.getBudget().getCalls(), scripted == null ? null : scripted.getCalls());
        BigDecimal capCost = smaller(stmt.getBudget().getCost(), scripted == null ? null : scripted.getCost());
        String workflow = stmt.getWorkflow();
        // a console or chat reaches the child by a longer label: parent/handle/workflow
        String label = LiveRuns.shared().labelOf(executor)
                .map(parentLabel -> parentLabel + "/" + bound.replace('[', '/').replace("]", "") + "/" + workflow)
                .orElse(null);
        ChildHandle handle = new ChildHandle(childRun, workflow);
        Live live =
                new Live(
                        stepId,
                        childJournal,
                        deadline,
                        timeoutMillis,
                        capTokens,
                        capCalls,
                        capCost,
                        pairedJudge,
                        new Launch(
                                childRun,
                                workflow,
                                label,
                                args.value(),
                                args.tag(),
                                executor.enclosingBudgets(),
                                executor.currentInvoker()));
        handle.progressFrom(() -> ProgressLog.latest(childJournal));
        launch(handle, live, null);
        if (deadline != null) startTicking();
        synchronized (tasks) {
            tasks.put(handle, live);
        }
        executor.bind(bound, handle, Provenance.NOT_MODEL);
        log.info("Started child " + childRun + " (" + workflow + ")");
    }

    /**
     * The one place a child's body is launched: an executor over the child's own journal, its
     * arguments, its caps, the outer budgets it also charges and the console's view of it, queued on
     * the scheduler. {@code start} calls it once; a re-run of the child over its journal (a
     * rewind, and later a wake by a signal) calls it again with {@code earlier}, the executor of
     * the run before, whose trajectory and forbidden calls are carried over, because a replay emits
     * no events for the steps it skips (D12 rule 7). The attempt it makes replaces the live one.
     */
    private void launch(ChildHandle handle, Live live, HarnessExecutor earlier) {
        ChildRuns runs = executor.childRuns();
        Launch spec = live.launch();
        HarnessExecutor child = executor.deriveChild(spec.childRun(), live.journal());
        spec.args().forEach((name, value) -> child.bind(name, value, spec.argsTag()));
        child.setBudgetOverrides(live.capTokens(), live.capCalls(), live.capCost());
        if (earlier != null) child.carryFrom(earlier);
        runs.prepared(spec.childRun(), child);
        child.onProgress(this::tickSafely); // a counter changed: look at once, not only on the tick
        Attempt attempt = new Attempt(child);
        live.attempt = attempt;
        attempt.task =
                executor.childScheduler()
                        .submit(spec.childRun(), () -> body(child, handle, spec, attempt));
    }

    /**
     * What runs on the child's thread: its registration with the console, its run, and the record
     * of how it stopped. If the run ended by asking to be run again (a rewind), that happens last,
     * after the child has let go of the console and the host, so the new attempt starts clean.
     */
    private void body(HarnessExecutor child, ChildHandle handle, Launch spec, Attempt attempt) {
        try {
            AutoCloseable registered = null;
            Runnable next = null;
            try {
                if (spec.label() != null) registered = LiveRuns.shared().register(spec.label(), child);
                child.installOuterBudgets(spec.enclosing());
                next = runChild(child, handle, spec.workflow(), spec.invoker());
            } finally {
                try {
                    if (registered != null) registered.close();
                } catch (Exception closing) {
                    log.log(java.util.logging.Level.FINE, "could not unregister " + spec.label(), closing);
                }
                if (next == null) executor.childRuns().settled(spec.childRun(), handle.status());
            }
            if (next != null) next.run();
        } finally {
            // even when the run died with an Error: a parent asleep on the monitor must hear of it at once and
            // must not see a child that is gone as still running
            attempt.done = true;
            monitor.changed();
        }
    }

    /** Refuses a start past a limit, naming it; nothing is queued and nothing is journaled (D14). */
    private void checkLimits(StartStmt stmt) {
        ChildLimits ceiling = executor.childLimits();
        Integer scriptChildren = executor.loomScript().getMaxChildren();
        Integer scriptDepth = executor.loomScript().getMaxDepth();
        if (scriptChildren != null && scriptChildren > ceiling.ceilingChildren())
            throw new IllegalStateException(
                    "max_children: " + scriptChildren + " is above this host's ceiling of "
                            + ceiling.ceilingChildren() + ". Lower it, or ask the host to raise its ceiling.");
        if (scriptDepth != null && scriptDepth > ceiling.ceilingDepth())
            throw new IllegalStateException(
                    "max_depth: " + scriptDepth + " is above this host's ceiling of "
                            + ceiling.ceilingDepth() + ". Lower it, or ask the host to raise its ceiling.");
        int maxChildren = scriptChildren != null ? scriptChildren : Math.min(ChildLimits.DEFAULT_MAX_CHILDREN, ceiling.ceilingChildren());
        int maxDepth = scriptDepth != null ? scriptDepth : Math.min(ChildLimits.DEFAULT_MAX_DEPTH, ceiling.ceilingDepth());
        if (executor.childDepth() + 1 > maxDepth)
            throw new IllegalStateException(
                    "start " + stmt.getWorkflow() + " would nest children " + (executor.childDepth() + 1)
                            + " levels deep, past max_depth: " + maxDepth
                            + ". A started workflow that starts workflows is one level deeper; raise max_depth or start fewer levels.");
        long live;
        synchronized (tasks) {
            live = tasks.keySet().stream().filter(h -> !h.status().isSettled()).count();
        }
        if (live >= maxChildren)
            throw new IllegalStateException(
                    "start " + stmt.getWorkflow() + " would be child number " + (live + 1)
                            + ", past max_children: " + maxChildren
                            + ". A start does not queue: wait for or cancel a child first, or raise max_children.");
    }

    /**
     * Refuses a start the parent could not pay for (D11): the child's cap and, when its supervise
     * is paired with it, that judge's budget (D3, 33-D27), together with what the other live
     * children and their judges could still spend, must fit in what the parent has left. A child's
     * spending is already in the parent's budget, so a live child holds back only what it has not
     * yet spent. Nothing is journaled for a refused start.
     */
    private void reserve(StartStmt stmt, BudgetDef judge) {
        BudgetDef cap = stmt.getBudget();
        refuseIfShort("start " + stmt.getWorkflow(), cap, judge, null, "");
    }

    /**
     * The check behind a reservation: {@code cap} plus {@code judge} (either may be null) against
     * what each enclosing budget has left after the live children hold back their own. {@code
     * except} is a child already counted by the caller. {@code hint} ends the message.
     */
    private void refuseIfShort(String what, BudgetDef cap, BudgetDef judge, Live except, String hint) {
        long wantTokens = sum(cap == null ? null : cap.getTokens(), judge == null ? null : judge.getTokens());
        long wantCalls = sum(cap == null ? null : cap.getCalls(), judge == null ? null : judge.getCalls());
        BigDecimal wantCost =
                (cap == null || cap.getCost() == null ? BigDecimal.ZERO : cap.getCost())
                        .add(judge == null || judge.getCost() == null ? BigDecimal.ZERO : judge.getCost());
        boolean tokens = (cap != null && cap.getTokens() != null) || (judge != null && judge.getTokens() != null);
        boolean calls = (cap != null && cap.getCalls() != null) || (judge != null && judge.getCalls() != null);
        boolean cost = (cap != null && cap.getCost() != null) || (judge != null && judge.getCost() != null);
        long heldTokens = 0;
        long heldCalls = 0;
        BigDecimal heldCost = BigDecimal.ZERO;
        synchronized (tasks) {
            for (Map.Entry<ChildHandle, Live> e : tasks.entrySet()) {
                if (e.getKey().status().isSettled() || e.getValue() == except) continue;
                Live live = e.getValue();
                var own = live.run().getRunBudget();
                var spent = own == null ? null : own.spent();
                if (live.capTokens() != null)
                    heldTokens += Math.max(0, live.capTokens() - (spent == null ? 0 : spent.tokens()));
                if (live.capCalls() != null)
                    heldCalls += Math.max(0, live.capCalls() - (spent == null ? 0 : spent.calls()));
                if (live.capCost() != null)
                    heldCost = heldCost.add(live.capCost().subtract(spent == null ? BigDecimal.ZERO : spent.cost()).max(BigDecimal.ZERO));
                if (live.judge() != null) {
                    var judged = judgeSpent(live);
                    if (live.judge().getTokens() != null)
                        heldTokens += Math.max(0, live.judge().getTokens() - (judged == null ? 0 : judged.tokens()));
                    if (live.judge().getCalls() != null)
                        heldCalls += Math.max(0, live.judge().getCalls() - (judged == null ? 0 : judged.calls()));
                    if (live.judge().getCost() != null)
                        heldCost = heldCost.add(live.judge().getCost().subtract(judged == null ? BigDecimal.ZERO : judged.cost()).max(BigDecimal.ZERO));
                }
            }
        }
        String part = judge == null ? "" : " (the child's cap and its judge's)";
        for (var budget : executor.enclosingBudgets()) {
            var left = budget.remaining();
            String who = "the budget " + budget.name();
            if (tokens && left.tokens().isPresent() && wantTokens > left.tokens().getAsLong() - heldTokens)
                refuseReservation(what, who, wantTokens + " tokens" + part, left.tokens().getAsLong(), heldTokens, hint);
            if (calls && left.calls().isPresent() && wantCalls > left.calls().getAsLong() - heldCalls)
                refuseReservation(what, who, wantCalls + " calls" + part, left.calls().getAsLong(), heldCalls, hint);
            if (cost && left.cost().isPresent() && wantCost.compareTo(left.cost().get().subtract(heldCost)) > 0)
                refuseReservation(what, who, "$" + wantCost.toPlainString() + part, left.cost().get().longValue(), heldCost.longValue(), hint);
        }
    }

    /** What the judge of a watched child has spent so far, or null before its supervise has run. */
    private io.github.llm4j.budget.Spent judgeSpent(Live live) {
        for (Watch w : watches) if (w.live == live && w.judgeBudget != null) return w.judgeBudget.spent();
        return null;
    }

    private static long sum(Long a, Long b) {
        return (a == null ? 0 : a) + (b == null ? 0 : b);
    }

    private static void refuseReservation(String what, String who, String wanted, long left, long held, String hint) {
        throw new IllegalStateException(
                what + " cannot reserve " + wanted + ": " + who + " has " + left
                        + " left and the other live children could still spend " + held + ". "
                        + (hint.isEmpty()
                                ? "Start fewer children, give each a smaller budget, or wait for one to finish first."
                                : hint));
    }

    private static <T extends Comparable<T>> T smaller(T a, T b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.compareTo(b) <= 0 ? a : b;
    }

    /** The body of a child: its whole run, ending in a status on the handle. */
    private Runnable runChild(
            HarnessExecutor child,
            ChildHandle handle,
            String workflow,
            io.github.llm4j.secret.InvokerCredentials invoker) {
        try {
            Optional<RunJournal.Entry> marker = child.journal().get(CANCEL_MARKER);
            if (marker.isPresent()) { // cancelled before it ran, or before a crash: it stays so
                settleCancelled(child, handle, marker.get());
                return null;
            }
            Optional<ScriptedChild> scripted = executor.childScripts().forWorkflow(workflow);
            if (scripted.isPresent()) { // a test scripted this child: no workflow, no model
                runScripted(child, handle, scripted.get());
                return null;
            }
            applyPendingRewind(child.journal(), workflow); // a restart between the request and the rewind
            child.initialize();
            child.executeWorkflow(workflow, null, invoker);
            handle.complete(child.getContext().getVariable("result"));
            lapseRewind(child.journal());
        } catch (RunSuspended paused) {
            if (paused.reason() == RunSuspended.Reason.SIGNAL) return waitingForSignal(child, handle, paused);
            handle.pause(
                    paused.resumeAt() != null ? ChildStatus.SLEEPING : ChildStatus.WAITING,
                    paused.resumeAt());
            return rewindIfAsked(child, handle);
        } catch (RunStopped stopped) {
            Optional<RunJournal.Entry> marker = child.journal().get(CANCEL_MARKER);
            if (marker.isPresent()) {
                settleCancelled(child, handle, marker.get());
                return null;
            }
            Runnable again = rewindIfAsked(child, handle); // stopped by a parent that wants it sent back
            if (again != null) return again;
            handle.end(ChildStatus.STOPPED, stopped.getMessage());
        } catch (RunHalted halted) {
            handle.end(ChildStatus.FAILED, "halted: " + halted.reason());
            lapseRewind(child.journal());
        } catch (io.github.llm4j.budget.BudgetExceeded exhausted) {
            handle.end(ChildStatus.FAILED, "budget: " + exhausted.getMessage());
            lapseRewind(child.journal());
        } catch (RuntimeException failed) {
            handle.end(ChildStatus.FAILED, String.valueOf(failed.getMessage()));
            lapseRewind(child.journal());
        } catch (Error died) {
            handle.end(ChildStatus.FAILED, String.valueOf(died.getMessage()));
            throw died;
        }
        return null;
    }

    /** Journal key prefix, in a scripted child's journal, of each step it reached. */
    static final String SCRIPTED = "#scripted.";

    /**
     * Plays a scripted child (F5): each step waits its {@code after} on the injected sleeper (the
     * virtual clock in a test, so the supervisor's ticks happen as time passes), then looks for a
     * stop, as a real child does at each step, then becomes what the step says.
     */
    private void runScripted(HarnessExecutor child, ChildHandle handle, ScriptedChild script) {
        int index = 0;
        for (ScriptedChild.Step step : script.steps()) {
            if (!step.after().isZero()) {
                try {
                    child.sleeper().sleep(step.after());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RunStopped("interrupted while a scripted child was working");
                }
            }
            child.control().checkpoint("scripted child"); // a cancel reaches it here
            // reaching a step is something the child did: the supervisor's idle time and a judge's
            // skip-if-nothing-changed both read the journal's size
            child.journal().put(SCRIPTED + index, new RunJournal.Entry("scripted", step.state().name()));
            if (!step.progress().isEmpty()) child.reportScripted(SCRIPTED + index, handle.workflow(), step.progress());
            if (step.signal() != null) {
                Mailbox.send(child.journal(), Mailbox.Direction.OUT, step.signal().name(), step.signal().text(), step.signal().sticky(), SCRIPTED + index, executor.nowMillis());
                child.signalParent();
            }
            index++;
            switch (step.state()) {
                case WORKING -> {}
                case COMPLETED -> {
                    handle.complete(step.result());
                    return;
                }
                case FAILED -> {
                    handle.end(ChildStatus.FAILED, step.reason() == null ? "failed" : step.reason());
                    return;
                }
                case WAITING -> {
                    handle.pause(ChildStatus.WAITING, null);
                    return;
                }
            }
        }
    }

    /**
     * The child's body ended because it waits for a signal (D12): it holds no thread and is recorded
     * as waiting <em>for that name</em>. Then, as rule 3 says (no lost wake-up), it looks at its mailbox
     * again: a signal written while it was on its way to suspend, or a deadline already due, wakes it at
     * once, so one side of the race always sees the other.
     */
    private Runnable waitingForSignal(HarnessExecutor child, ChildHandle handle, RunSuspended paused) {
        String name = paused.detail();
        long deadline = paused.resumeAt().toEpochMilli();
        handle.pauseOnSignal(name, deadline);
        startTicking(); // the deadline of the wait is enforced on the tick
        Runnable again = rewindIfAsked(child, handle);
        if (again != null) return again;
        boolean mail = Mailbox.next(child.journal(), Mailbox.Direction.IN, name).isPresent();
        if (!mail && executor.nowMillis() < deadline) return null;
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        return live == null ? null : () -> wake(handle, live, name);
    }

    // ---- signals (phase 34c) ----

    /**
     * {@code notify handle "name" ["text"] [sticky]}: writes the signal into the child's journal first
     * and then wakes the child if it waits for that name. A send to a settled child is a recorded
     * no-op (D13); to a child that was cancelled it is written and never read (cancel wins). A limit
     * fails the statement, naming it. Replayed, it sends nothing again.
     */
    void notifyChild(NotifyStmt stmt) {
        String stepId = executor.currentStepId();
        if (executor.journal().get(stepId).isPresent()) return; // sent before a restart: not sent again
        ChildHandle handle = singleHandle(stmt.getTarget());
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        if (live == null)
            throw new IllegalStateException(
                    stmt.getTarget().describe() + " is a handle this run did not start, so it cannot signal it");
        HarnessExecutor.Tracked<String> text = executor.tracked(() -> executor.resolve(stmt.getText()));
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("to", stmt.getTarget().describe());
        record.put("name", stmt.getName());
        if (handle.status().isSettled()) {
            record.put("delivered", false);
            record.put("reason", "the child had already " + handle.status().word() + ", so it will read nothing");
            executor.journal().put(stepId, new RunJournal.Entry(SignalRunner.NOTIFY, record));
            return;
        }
        executor.observeExit("notify", text.value(), text); // text leaving for another run is an exit
        Mailbox.Signal sent = Mailbox.send(live.journal(), Mailbox.Direction.IN, stmt.getName(), text.value(), stmt.isSticky(), stepId, executor.nowMillis());
        boolean cancelled = live.journal().get(CANCEL_MARKER).isPresent();
        record.put("delivered", !cancelled);
        record.put("seq", sent.seq());
        if (cancelled) record.put("reason", "written, but the child was cancelled, so it will not be read (cancel wins)");
        executor.journal().put(stepId, new RunJournal.Entry(SignalRunner.NOTIFY, record));
        executor.audit("signal_sent", Map.of("direction", "to child", "name", stmt.getName()));
        executor.traceSignal("sent", live.launch().childRun(), stmt.getName(), stmt.isSticky());
        if (!cancelled) wake(handle, live, stmt.getName());
    }

    /** A test's stand-in for a child sending its parent a signal: written to the child's OUT mailbox, and a parked wait looks. */
    void simulateFromChild(ChildHandle handle, String name, String text, boolean sticky, String fromStep, long atMillis) {
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        if (live == null) throw new IllegalStateException("that is a handle this run did not start");
        Mailbox.send(live.journal(), Mailbox.Direction.OUT, name, text, sticky, fromStep, atMillis);
        monitor.changed();
    }

    // ---- wait any (phase 34d, D11) ----

    /** Journal kind of a {@code wait any}: the event it returned and the messages it took. */
    static final String WAIT_ANY = "wait-any";

    /**
     * {@code wait any handles timeout T -> event}: returns the first of a <b>signal</b> from any handle,
     * a handle <b>finishing</b>, or the <b>timeout</b>. When several are ready the order is fixed:
     * signals before finished children, then the order the handles were started. A message is taken
     * (so no later wait or rule sees it) and a latch is reported once until it is set again; a
     * finished child is reported once. The first return is journaled with the messages it took, so
     * a replay returns the same event and never decides again.
     */
    private void awaitAny(WaitStmt stmt, String stepId, Map<String, ChildHandle> handles) {
        RunJournal journal = executor.journal();
        Optional<RunJournal.Entry> recorded = journal.get(stepId);
        if (recorded.isPresent() && WAIT_ANY.equals(recorded.get().kind())) {
            applyRecordedAny(stmt, recorded.get().value(), handles);
            return;
        }
        if (handles.size() > effectiveMaxChildren())
            throw new IllegalStateException(
                    "wait any " + stmt.getTarget().describe() + " names " + handles.size() + " handles, past max_children: " + effectiveMaxChildren()
                            + ". Wait for fewer at once, or raise max_children.");
        long deadline = executor.signalRunner().deadlineOf(journal, stepId, stmt.getTimeoutMillis()); // written once: a restart never lengthens it
        while (true) {
            long seen = monitor.version();
            Map<String, Object> done = decideAny(stepId, handles);
            if (done != null) {
                finishAny(stmt, stepId, done, handles);
                return;
            }
            long left = deadline - executor.nowMillis();
            Live running;
            boolean signalWaiting;
            synchronized (tasks) { // one look, as in settle: a wake must not fall between the two
                running = firstActive(handles);
                signalWaiting = anySignalWaiting(handles);
            }
            if (left <= 0 || (running == null && !signalWaiting && nothingCanRun(handles))) {
                finishAny(stmt, stepId, timeoutEvent(handles), handles);
                return;
            }
            if (running == null && !signalWaiting) suspendIfNothingCanRun(stepId, handles); // asleep, or waiting for a person
            try {
                parkOnce(running, seen, left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for children", e);
            }
        }
    }

    /** True when no handle is left that could still produce an event. */
    private boolean nothingCanRun(Map<String, ChildHandle> handles) {
        Set<String> reported = reportedFinished();
        for (ChildHandle h : handles.values()) if (!reported.contains(h.runId())) return false;
        return true;
    }

    private int effectiveMaxChildren() {
        ChildLimits ceiling = executor.childLimits();
        Integer scripted = executor.loomScript().getMaxChildren();
        return scripted != null ? scripted : Math.min(ChildLimits.DEFAULT_MAX_CHILDREN, ceiling.ceilingChildren());
    }

    /** The child runs whose finish an earlier {@code wait any} of this run already reported. */
    private Set<String> reportedFinished() {
        Set<String> out = new java.util.HashSet<>();
        for (RunJournal.Entry e : executor.journal().all().values())
            if (WAIT_ANY.equals(e.kind()) && e.value() instanceof Map<?, ?> m && m.get("event") instanceof Map<?, ?> ev && "finished".equals(ev.get("kind")))
                out.add(String.valueOf(m.get("child")));
        return out;
    }

    /** The highest sticky sequence of each (child, name) an earlier {@code wait any} reported. */
    private Map<String, Long> reportedLatches() {
        Map<String, Long> out = new java.util.HashMap<>();
        for (RunJournal.Entry e : executor.journal().all().values())
            if (WAIT_ANY.equals(e.kind()) && e.value() instanceof Map<?, ?> m && m.get("taken") instanceof List<?> taken)
                for (Object t : taken)
                    if (t instanceof Map<?, ?> tm && Boolean.TRUE.equals(tm.get("sticky")))
                        out.merge(tm.get("child") + "/" + tm.get("name"), ((Number) tm.get("seq")).longValue(), Math::max);
        return out;
    }

    /**
     * What is ready now, or null: a signal from a handle (the oldest message, or a latch not yet
     * reported) in start order, else a settled handle not yet reported in start order.
     */
    private Map<String, Object> decideAny(String stepId, Map<String, ChildHandle> handles) {
        Set<String> reported = reportedFinished();
        Map<String, Long> latches = reportedLatches();
        for (Map.Entry<String, ChildHandle> e : handles.entrySet()) {
            Live live;
            synchronized (tasks) {
                live = tasks.get(e.getValue());
            }
            if (live == null) continue;
            Mailbox.Signal oldest = null;
            for (Mailbox.Signal s : Mailbox.all(live.journal(), Mailbox.Direction.OUT)) {
                if (s.epoch() != Mailbox.epoch(live.journal())) continue;
                if (s.sticky()) {
                    boolean newest = Mailbox.next(live.journal(), Mailbox.Direction.OUT, s.name()).map(n -> n.seq() == s.seq()).orElse(false);
                    if (!newest || s.seq() <= latches.getOrDefault(live.launch().childRun() + "/" + s.name(), 0L)) continue;
                } else if (Mailbox.next(live.journal(), Mailbox.Direction.OUT, s.name()).map(n -> n.seq() != s.seq()).orElse(true)) {
                    continue; // not the oldest unread of its name
                }
                if (oldest == null || s.seq() < oldest.seq()) oldest = s;
            }
            if (oldest != null) {
                Map<String, Object> event = baseEvent("signal", e.getKey());
                event.put("signal", oldest.name());
                event.put("text", oldest.text());
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("event", event);
                done.put("child", live.launch().childRun());
                done.put("take", oldest);
                done.put("live", live);
                return done;
            }
        }
        for (Map.Entry<String, ChildHandle> e : handles.entrySet()) {
            ChildHandle h = e.getValue();
            Live live;
            synchronized (tasks) {
                live = tasks.get(h);
            }
            if (!h.status().isSettled() || reported.contains(h.runId()) || (live != null && live.active())) continue;
            Map<String, Object> event = baseEvent("finished", e.getKey());
            event.put("status", h.status().word());
            if (h.status() == ChildStatus.COMPLETED) event.put("result", h.fact("result"));
            if (h.fact("reason") != null) event.put("reason", h.fact("reason"));
            if (h.fact("failure") != null) event.put("failure", h.fact("failure"));
            Map<String, Object> done = new LinkedHashMap<>();
            done.put("event", event);
            done.put("child", h.runId());
            return done;
        }
        return null;
    }

    private Map<String, Object> baseEvent(String kind, String name) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("kind", kind);
        event.put("name", name);
        return event;
    }

    private Map<String, Object> timeoutEvent(Map<String, ChildHandle> handles) {
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("event", baseEvent("timeout", ""));
        done.put("child", "");
        return done;
    }

    /** Journals the event with what it took, takes the message, binds the event and counts what remains. */
    @SuppressWarnings("unchecked")
    private void finishAny(WaitStmt stmt, String stepId, Map<String, Object> done, Map<String, ChildHandle> handles) {
        Map<String, Object> event = (Map<String, Object>) done.get("event");
        Set<String> reported = reportedFinished();
        if ("finished".equals(event.get("kind"))) reported.add(String.valueOf(done.get("child")));
        long remaining = handles.values().stream().filter(h -> !reported.contains(h.runId())).count();
        event.put("remaining", remaining);
        List<Map<String, Object>> taken = new ArrayList<>();
        Mailbox.Signal signal = (Mailbox.Signal) done.get("take");
        if (signal != null) {
            Live live = (Live) done.get("live");
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("child", live.launch().childRun());
            t.put("name", signal.name());
            t.put("seq", signal.seq());
            t.put("sticky", signal.sticky());
            taken.add(t);
        }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("event", event);
        value.put("child", done.get("child"));
        value.put("taken", taken);
        value.put("n", executor.journal().all().values().stream().filter(e -> WAIT_ANY.equals(e.kind())).count() + 1); // the order they came in
        executor.journal().put(stepId, new RunJournal.Entry(WAIT_ANY, value));
        if (signal != null) {
            Mailbox.take(((Live) done.get("live")).journal(), Mailbox.Direction.OUT, signal);
            executor.traceSignal("read", ((Live) done.get("live")).launch().childRun(), signal.name(), signal.sticky());
        }
        bindEvent(stmt, event, handles);
        executor.audit("wait_any", Map.of("kind", String.valueOf(event.get("kind"))));
    }

    /** A replayed {@code wait any}: the recorded event, and the taken marker put back if a crash lost it. */
    @SuppressWarnings("unchecked")
    private void applyRecordedAny(WaitStmt stmt, Object recorded, Map<String, ChildHandle> handles) {
        if (!(recorded instanceof Map<?, ?> m) || !(m.get("event") instanceof Map<?, ?> ev)) return;
        if (m.get("taken") instanceof List<?> taken)
            for (Object t : taken)
                if (t instanceof Map<?, ?> tm)
                    for (ChildHandle h : handles.values()) {
                        Live live;
                        synchronized (tasks) {
                            live = tasks.get(h);
                        }
                        if (live != null && live.launch().childRun().equals(String.valueOf(tm.get("child"))))
                            Mailbox.take(live.journal(), Mailbox.Direction.OUT,
                                    new Mailbox.Signal(String.valueOf(tm.get("name")), "", ((Number) tm.get("seq")).longValue(), Boolean.TRUE.equals(tm.get("sticky")), 0, ""));
                    }
        bindEvent(stmt, new LinkedHashMap<>((Map<String, Object>) ev), handles);
    }

    /** Binds the event: unchecked, because it carries a child's result or a signal's text; a result exists only for a completed child. */
    private void bindEvent(WaitStmt stmt, Map<String, Object> event, Map<String, ChildHandle> handles) {
        if (stmt.getResultVariable() == null) return;
        Map<String, Object> bound = new LinkedHashMap<>(event);
        if ("finished".equals(event.get("kind")) && !"completed".equals(event.get("status"))) {
            ChildHandle h = handles.get(String.valueOf(event.get("name")));
            bound.put("result", io.github.llm4j.loom.runtime.Unavailable.of(h == null ? "the child" : h.workflow(), String.valueOf(event.get("status"))));
        }
        executor.bind(stmt.getResultVariable(), bound, Provenance.UNCHECKED);
    }

    /** The send and the wake of a {@code notify}, for a caller that is not a statement. */
    void signalChild(ChildHandle handle, String name, String text, boolean sticky, String fromStep) {
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        if (live == null) throw new IllegalStateException("that is a handle this run did not start, so it cannot signal it");
        if (handle.status().isSettled()) return;
        Mailbox.send(live.journal(), Mailbox.Direction.IN, name, text, sticky, fromStep, executor.nowMillis());
        if (live.journal().get(CANCEL_MARKER).isEmpty()) wake(handle, live, name);
    }

    /**
     * Runs a child again over its journal because it waits for {@code name} and a signal or its
     * deadline has come (D12). <b>Idempotent and single flight</b>: under one lock, and only for a
     * child that is waiting for exactly that name, so a repeated or stale wake finds the child running
     * or settled and does nothing, and two {@code notify}s start one run. Cancel wins: a cancelled
     * child is never woken.
     */
    private void wake(ChildHandle handle, Live live, String name) {
        synchronized (tasks) {
            if (handle.status() != ChildStatus.WAITING || !name.equals(handle.waitsFor())) return;
            if (live.journal().get(CANCEL_MARKER).isPresent()) return;
            handle.resume();
            try {
                launch(handle, live, live.run());
            } catch (RuntimeException notLaunched) {
                // the claim is already made (the handle says RUNNING), so a launch that fails must end the child here:
                // left as it is, nothing would ever run it and the parent would wait out its whole timeout
                log.log(java.util.logging.Level.WARNING, "could not run " + live.launch().childRun() + " again", notLaunched);
                handle.end(ChildStatus.FAILED, "could not be run again after its signal: " + notLaunched.getMessage());
                executor.childRuns().settled(live.launch().childRun(), handle.status());
            }
        }
        monitor.changed();
    }

    /** A child wrote a signal for its parent: a parked {@code wait} looks now. */
    void signalArrived() {
        monitor.changed();
    }

    /**
     * {@code wait handle signal "name" timeout T -> text} in a parent: reads the child's OUT mailbox,
     * driving or parking until a signal comes, the child can send no more (it settled), or the
     * timeout passes on the injected clock. What it read is journaled, so a replay reads the same.
     */
    void awaitSignal(SignalWaitStmt stmt, SignalRunner runner) {
        if (stmt.getTimeoutMillis() == null)
            throw new IllegalStateException(
                    "wait " + stmt.getTarget().describe() + " signal \"" + stmt.getName() + "\" needs a timeout, so nothing waits for ever");
        String stepId = executor.currentStepId();
        ChildHandle handle = singleHandle(stmt.getTarget());
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        if (live == null)
            throw new IllegalStateException(
                    stmt.getTarget().describe() + " is a handle this run did not start, so it cannot wait for its signal");
        Optional<RunJournal.Entry> recorded = executor.journal().get(stepId);
        if (recorded.isPresent() && SignalRunner.WAIT.equals(recorded.get().kind())) {
            runner.apply(stmt, recorded.get().value(), live.journal(), Mailbox.Direction.OUT);
            return;
        }
        long deadline = runner.deadlineOf(executor.journal(), stepId, stmt.getTimeoutMillis());
        while (true) {
            long seen = monitor.version();
            Optional<Mailbox.Signal> next = Mailbox.next(live.journal(), Mailbox.Direction.OUT, stmt.getName());
            // a signal that came after the wait's deadline is not an answer to it (the clock may have run on while a child was driven)
            if (next.isPresent() && next.get().atMillis() > deadline) next = Optional.empty();
            if (next.isPresent()) {
                runner.receive(stmt, stepId, live.journal(), Mailbox.Direction.OUT, next.get(), handle.runId());
                return;
            }
            long left = deadline - executor.nowMillis();
            if (left <= 0 || (handle.status().isSettled() && !live.active())) { // time is up, or nothing more can arrive
                runner.timeOut(stmt, stepId);
                return;
            }
            try {
                parkOnce(live.active() ? live : null, seen, left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for a signal", e);
            }
        }
    }

    /**
     * One step of waiting. With a child running, drive it (a queued one on a controlled scheduler) or
     * sleep on the monitor. With nothing running, time has to pass: the scheduler that owns the clock
     * moves it to the next thing that can happen, else the monitor sleeps a slice and the tick thread
     * wakes any wait that is due.
     */
    private void parkOnce(Live running, long seen, long leftMillis) throws InterruptedException {
        if (running != null) {
            ChildScheduler.Task task = running.task();
            if (task != null) task.await(0);
            if (running.active()) monitor.awaitChange(seen, Math.min(leftMillis, POLL_MILLIS));
            return;
        }
        if (wakeDueSignalWaiters(executor.nowMillis())) return; // something became runnable
        long step = Math.min(leftMillis, untilNextSignalDeadline());
        if (!executor.childScheduler().idle(step)) monitor.awaitChange(seen, Math.min(leftMillis, POLL_MILLIS));
    }

    /** Milliseconds until the earliest deadline of a child waiting for a signal, or a very large number. */
    private long untilNextSignalDeadline() {
        long now = executor.nowMillis();
        long best = Long.MAX_VALUE;
        synchronized (tasks) {
            for (ChildHandle h : tasks.keySet())
                if (h.status() == ChildStatus.WAITING && h.waitsFor() != null) best = Math.min(best, Math.max(1, h.waitsDeadlineMillis() - now));
        }
        return best;
    }

    /** Wakes every child whose signal wait has reached its deadline; true when any was woken. */
    private boolean wakeDueSignalWaiters(long now) {
        List<Map.Entry<ChildHandle, Live>> due = new ArrayList<>();
        synchronized (tasks) {
            for (Map.Entry<ChildHandle, Live> e : tasks.entrySet())
                if (e.getKey().status() == ChildStatus.WAITING && e.getKey().waitsFor() != null && now >= e.getKey().waitsDeadlineMillis()) due.add(e);
        }
        boolean woke = false;
        for (Map.Entry<ChildHandle, Live> e : due) {
            String name = e.getKey().waitsFor();
            if (name == null) continue;
            wake(e.getKey(), e.getValue(), name);
            woke = true;
        }
        return woke;
    }

    /** True when any of these children waits for a signal, so the parent parks until its own timeout (rule 6). */
    private boolean anySignalWaiting(Map<String, ChildHandle> handles) {
        for (ChildHandle h : handles.values()) if (h.status() == ChildStatus.WAITING && h.waitsFor() != null) return true;
        return false;
    }

    /** What to do after the body when a parent asked for the child to be sent back, or null. */
    private Runnable rewindIfAsked(HarnessExecutor child, ChildHandle handle) {
        if (pendingRewind(child.journal()) == null) return null;
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        return live == null ? null : () -> completeRewind(handle, live);
    }

    private Map<String, Object> argumentValues(StartStmt stmt) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (RunStmt.Arg a : stmt.getArgs()) {
            switch (a.kind()) {
                case STRING -> out.put(a.name(), executor.resolve(a.text()));
                case BOOLEAN -> out.put(a.name(), String.valueOf(Boolean.valueOf(a.text())));
                case NUMBER -> out.put(a.name(), a.text());
                case REFERENCE -> {
                    String head = a.text().contains(".") ? a.text().substring(0, a.text().indexOf('.')) : a.text();
                    Object value =
                            executor.view().getAll().containsKey(head)
                                    ? ConditionEvaluator.resolvePath(a.text(), executor.view())
                                    : null;
                    if (value == null)
                        throw new IllegalStateException(
                                "argument " + a.name() + " of start " + stmt.getWorkflow()
                                        + " refers to " + a.text() + ", which has no value, so no child was started");
                    executor.touch(a.text());
                    out.put(a.name(), value instanceof String ? value : String.valueOf(value));
                }
            }
        }
        return out;
    }

    // ---- wait ----

    void await(WaitStmt stmt) {
        if (stmt.getTimeoutMillis() == null)
            throw new IllegalStateException("wait needs a timeout: " + stmt.getTarget().describe());
        String stepId = executor.currentStepId();
        Map<String, ChildHandle> handles = handlesOf(stmt);
        if (stmt.isAny()) {
            awaitAny(stmt, stepId, handles);
            return;
        }

        Optional<RunJournal.Entry> recorded = executor.journal().get(stepId);
        if (recorded.isPresent() && WAIT.equals(recorded.get().kind())) {
            applyRecorded(handles, recorded.get().value());
        } else {
            settle(stepId, handles, stmt.getTimeoutMillis());
            suspendIfNothingCanRun(stepId, handles);
            executor.journal().put(stepId, new RunJournal.Entry(WAIT, outcomesOf(handles)));
        }
        bindOutcome(stmt, handles);
        runHandlers(stmt, handles);
    }

    /**
     * Parks until none of the handles has a body still running, or the timeout has passed on the
     * injected clock (F3). It sleeps on the monitor, so a child's change of state wakes it at once,
     * and for at most {@link #POLL_MILLIS} at a time, so the clock is looked at again. A queued
     * child on a controlled scheduler is driven from here, as before.
     */
    private void settle(String stepId, Map<String, ChildHandle> handles, long timeoutMillis) {
        long deadline = executor.signalRunner().deadlineOf(executor.journal(), stepId, timeoutMillis); // written once: a restart never lengthens it
        while (true) {
            long seen = monitor.version();
            Live running;
            boolean signalWaiting;
            // one look under the lock a wake holds: a wake between two looks would show a child that is no longer
            // waiting for its signal but whose new run has not been seen yet, and the wait would end while it runs
            synchronized (tasks) {
                running = firstActive(handles);
                signalWaiting = anySignalWaiting(handles);
            }
            if (running == null && !signalWaiting) return;
            long left = deadline - executor.nowMillis();
            if (left <= 0) return;
            try {
                parkOnce(running, seen, left); // a child waiting for a signal is parked on, not suspended for (rule 6)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for children", e);
            }
        }
    }

    /** The first of these children whose body is still running, or null. */
    private Live firstActive(Map<String, ChildHandle> handles) {
        synchronized (tasks) {
            for (ChildHandle h : handles.values()) {
                Live live = tasks.get(h);
                if (live != null && live.active()) return live;
            }
        }
        return null;
    }

    /** The suspension this launcher's own {@code wait} threw, so the executor can tell it from any other. */
    private volatile RunSuspended suspendedByWait;

    /**
     * The tree suspends, and the process may go, only when nothing can run (D8): every child that is
     * not settled is asleep or waiting for a person. The parent then holds no thread; a resume
     * replays the start, which re-attaches to each child by its id, and waits again. Nothing is
     * journaled for the wait, so the replay waits afresh.
     */
    private void suspendIfNothingCanRun(String stepId, Map<String, ChildHandle> handles) {
        Instant earliest = null;
        boolean person = false;
        boolean paused = false;
        for (ChildHandle h : handles.values()) {
            if (h.status().isSettled()) continue;
            if (h.status() == ChildStatus.RUNNING) return; // it may still finish: the wait timed out
            if (h.waitsFor() != null) continue; // a signal wait is not a pause for a person: only the parent's own timeout ends it
            paused = true;
            if (h.wakes() == null) person = true;
            else if (earliest == null || h.wakes().isBefore(earliest)) earliest = h.wakes();
        }
        if (!paused) return;
        RunSuspended suspension =
                person
                        ? new RunSuspended(stepId, "waiting for a child that is waiting for a person")
                        : new RunSuspended(stepId, earliest, "waiting for a child that sleeps");
        suspendedByWait = suspension;
        throw suspension;
    }

    private Map<String, Object> outcomesOf(Map<String, ChildHandle> handles) {
        Map<String, Object> out = new LinkedHashMap<>();
        handles.forEach((key, h) -> out.put(key, outcome(h)));
        return out;
    }

    private static Map<String, Object> outcome(ChildHandle h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", h.status().word());
        if (h.status() == ChildStatus.COMPLETED) m.put("result", h.fact("result"));
        if (h.fact("reason") != null) m.put("reason", h.fact("reason"));
        if (h.fact("failure") != null) m.put("failure", h.fact("failure"));
        return m;
    }

    /** A replayed wait: the handles take what the first run saw, and no one is waited for again. */
    private void applyRecorded(Map<String, ChildHandle> handles, Object value) {
        if (!(value instanceof Map<?, ?> all)) return;
        handles.forEach(
                (key, h) -> {
                    if (!(all.get(key) instanceof Map<?, ?> m)) return;
                    ChildStatus status = statusOf(String.valueOf(m.get("status")));
                    if (status == ChildStatus.COMPLETED) h.complete(m.get("result"));
                    else if (status.isSettled())
                        h.end(
                                status,
                                String.valueOf(m.get(status == ChildStatus.FAILED ? "failure" : "reason")));
                });
    }

    private static ChildStatus statusOf(String word) {
        for (ChildStatus s : ChildStatus.values()) if (s.word().equals(word)) return s;
        throw new IllegalStateException("the journal records an unknown child status: " + word);
    }

    private void bindOutcome(WaitStmt stmt, Map<String, ChildHandle> handles) {
        if (stmt.getResultVariable() == null) return;
        var unchecked = Provenance.UNCHECKED; // a child's answer is model text
        if (stmt.isAll()) {
            executor.bind(stmt.getResultVariable(), outcomesOf(handles), unchecked);
        } else {
            ChildHandle only = handles.values().iterator().next();
            if (only.status() == ChildStatus.COMPLETED)
                executor.bind(stmt.getResultVariable(), only.fact("result"), unchecked);
            else // not nothing: a value that raises the status error when it is read (33-D9, F2)
                executor.bind(
                        stmt.getResultVariable(),
                        io.github.llm4j.loom.runtime.Unavailable.of(only.workflow(), only.status().word()),
                        Provenance.NOT_MODEL);
        }
    }

    private void runHandlers(WaitStmt stmt, Map<String, ChildHandle> handles) {
        boolean failed = handles.values().stream().anyMatch(h -> h.status() == ChildStatus.FAILED);
        boolean pending = handles.values().stream().anyMatch(h -> !h.status().isSettled());
        if (pending && !stmt.getOnTimeout().isEmpty()) executor.runBlockAt(stmt.getOnTimeout(), "wt");
        if (failed && !stmt.getOnFailure().isEmpty()) executor.runBlockAt(stmt.getOnFailure(), "wf");
    }

    // ---- supervise ----

    /** The children that have not settled, as views for a host (decision D18). */
    List<HarnessExecutor.ChildView> going() {
        List<HarnessExecutor.ChildView> out = new ArrayList<>();
        synchronized (tasks) {
            for (Map.Entry<ChildHandle, Live> e : tasks.entrySet())
                if (!e.getKey().status().isSettled()) out.add(new HarnessExecutor.ChildView(e.getKey(), e.getValue().run()));
        }
        return out;
    }

    /** One {@code supervise} block watching one child. */
    private static final class Watch {
        final ChildHandle handle;
        final Live live;
        final SuperviseEvaluator evaluator;
        final String stepId;
        final int firstSequence;
        int sequence;
        long lastTick = -1;
        long runningMillis;
        long lastProgress = -1;
        long signature = -1;
        /** The progress fields a {@code changes within} assertion watches, the last value seen and the running time it changed at. */
        java.util.Set<String> progressFields = java.util.Set.of();
        /** {@code when signal} rules (phase 34c): their index base, whether each is spent, the last arrival each saw. */
        List<SuperviseStmt.SignalRule> signalRules = List.of();
        int signalBase;
        boolean[] signalSpent = new boolean[0];
        long[] signalSeen = new long[0];
        Map<String, Object> currentSignal;
        final Map<String, Object> progressSeen = new java.util.HashMap<>();
        final Map<String, Long> progressChangedAt = new java.util.HashMap<>();
        List<JudgeSchedule> schedules = List.of();
        boolean[] judgedFiredOnce = new boolean[0];
        Budget judgeBudget;
        SuperviseStmt stmt;
        List<Budget> enclosing = List.of();

        Watch(ChildHandle handle, Live live, SuperviseEvaluator evaluator, String stepId, int sequence) {
            this.handle = handle;
            this.live = live;
            this.evaluator = evaluator;
            this.stepId = stepId;
            this.firstSequence = sequence;
            this.sequence = sequence;
        }
    }

    private final List<Watch> watches = new java.util.concurrent.CopyOnWriteArrayList<>();
    private ScheduledExecutorService ticker;

    /**
     * Attaches the rules of a {@code supervise} block to a child for as long as it runs (D21). The
     * rules that fired before a restart are read back from the journal, so a resume does not steer
     * or cancel twice. A steer, wrap-up or cancel is journaled as an intent before it is delivered, so
     * delivery is at most once: a run that dies in between leaves it unsent. Counted rules, assertions in code ({@code never calls} is preventive) and judged
     * assertions are all taken; a judged one needs the block's own budget.
     */
    void supervise(SuperviseStmt stmt) {
        ChildHandle handle = singleHandle(stmt.getTarget());
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        if (live == null)
            throw new IllegalStateException(
                    stmt.getTarget().describe() + " is a handle this run did not start, so it cannot supervise it");
        String stepId = executor.currentStepId();
        String prefix = stepId + FIRE;
        java.util.Set<Integer> before = new java.util.HashSet<>();
        int count = 0;
        for (Map.Entry<String, RunJournal.Entry> e : executor.journal().all().entrySet()) {
            if (!e.getKey().startsWith(prefix)) continue;
            count++;
            if (e.getValue().value() instanceof Map<?, ?> m && m.get("rule") instanceof Number n && ("fired".equals(m.get("outcome")) || INTENT.equals(m.get("outcome"))))
                before.add(n.intValue());
        }
        for (SuperviseStmt.CodeAssertion a : stmt.getCode())
            if (a.kind() == SuperviseStmt.AssertionKind.NEVER_CALLS)
                live.run().forbid(a.name()); // preventive: refused before it runs, narrowing the child
        Watch watch = new Watch(handle, live, new SuperviseEvaluator(stmt, before), stepId, count);
        java.util.Set<String> watched = new java.util.LinkedHashSet<>();
        for (SuperviseStmt.CodeAssertion a : stmt.getCode())
            if (a.kind() == SuperviseStmt.AssertionKind.CHANGES_WITHIN) watched.add(a.name());
        watch.progressFields = watched;
        watch.signalRules = stmt.getSignals();
        watch.signalBase = stmt.getCounted().size() + stmt.getCode().size() + stmt.getJudged().size();
        watch.signalSpent = new boolean[watch.signalRules.size()];
        watch.signalSeen = new long[watch.signalRules.size()];
        reconcileSignalRules(watch, prefix);
        watch.lastTick = executor.nowMillis(); // the child's time with this block begins now
        watch.lastProgress = watch.lastTick;
        watch.signature = signatureOf(live);
        if (!stmt.getJudged().isEmpty()) {
            if (stmt.getBudget() == null)
                throw new IllegalStateException(
                        "supervise " + stmt.getTarget().describe() + " has a judged assertion and no budget to pay for the judge: write supervise "
                                + stmt.getTarget().describe() + " budget { tokens: 20000 } { ... }");
            if (live.judge() == null) // not reserved by its start: it is paid for now, if there is room
                refuseIfShort(
                        "supervise " + stmt.getTarget().describe(),
                        null,
                        stmt.getBudget(),
                        null,
                        "The child is already running and is now unsupervised. Start and supervise it in the same block, so the start"
                                + " reserves the judge's budget, or give the parent budget enough for both.");
            watch.judgeBudget = executor.newJudgeBudget("judge of " + stmt.getTarget().describe(), stmt.getBudget());
            watch.enclosing = executor.enclosingBudgets();
            List<JudgeSchedule> schedules = new ArrayList<>();
            for (int j = 0; j < stmt.getJudged().size(); j++) {
                String judgePrefix = stepId + JUDGE + j + ".";
                int asked = (int) executor.journal().all().keySet().stream().filter(k -> k.startsWith(judgePrefix)).count();
                schedules.add(new JudgeSchedule(stmt.getJudged().get(j), watch.signature, asked));
            }
            watch.schedules = schedules;
            watch.judgedFiredOnce = new boolean[stmt.getJudged().size()];
            watch.stmt = stmt;
        }
        watches.add(watch);
        startTicking();
    }

    /**
     * A resume: what the signal rules did before is read back from the parent's journal, so a {@code
     * once} rule stays spent, a latch that already fired does not fire again, and a message a rule had
     * recorded but a crash left unmarked is marked taken (the record is the authority, the marker follows).
     */
    private void reconcileSignalRules(Watch w, String prefix) {
        for (Map.Entry<String, RunJournal.Entry> e : executor.journal().all().entrySet()) {
            if (!e.getKey().startsWith(prefix) || !(e.getValue().value() instanceof Map<?, ?> m) || !(m.get("rule") instanceof Number r)) continue;
            int j = r.intValue() - w.signalBase;
            if (j < 0 || j >= w.signalRules.size() || !("fired".equals(m.get("outcome")) || INTENT.equals(m.get("outcome")))) continue;
            if (w.signalRules.get(j).once()) w.signalSpent[j] = true;
            if (m.get("signal") instanceof Map<?, ?> sig && sig.get("seq") instanceof Number seq) {
                w.signalSeen[j] = Math.max(w.signalSeen[j], seq.longValue());
                Mailbox.take(w.live.journal(), Mailbox.Direction.OUT,
                        new Mailbox.Signal(String.valueOf(sig.get("name")), "", seq.longValue(), Boolean.TRUE.equals(sig.get("sticky")), 0, ""));
            }
        }
    }

    /**
     * The {@code when signal} rules of one look (D10). A rule fires <b>once for each arrival</b> of a
     * signal of its name, never on what it says: it takes a message (so a wait and a rule never take
     * the same one twice) or sees a latch once (setting it is an arrival, replacing it another). The
     * actions' text is fixed in the script and the payload is not available to them. A {@code once}
     * rule that has fired takes no more. Returns true when an action ended the evaluation.
     */
    private boolean runSignalRules(Watch w, SuperviseEvaluator.Facts facts) {
        boolean ended = false;
        for (int j = 0; j < w.signalRules.size() && !ended; j++) {
            SuperviseStmt.SignalRule rule = w.signalRules.get(j);
            for (int n = 0; n < Mailbox.MAX_PER_NAME && !ended; n++) {
                if (rule.once() && w.signalSpent[j]) break;
                Optional<Mailbox.Signal> next = Mailbox.next(w.live.journal(), Mailbox.Direction.OUT, rule.name());
                if (next.isEmpty()) break;
                Mailbox.Signal sig = next.get();
                if (sig.sticky() && sig.seq() <= w.signalSeen[j]) break; // a latch is one arrival until it is set again
                w.signalSeen[j] = sig.seq();
                Map<String, Object> arrival = new LinkedHashMap<>();
                arrival.put("name", sig.name());
                arrival.put("seq", sig.seq());
                arrival.put("sticky", sig.sticky());
                w.currentSignal = arrival;
                boolean steered = false;
                for (SuperviseDef.Action action : rule.actions()) {
                    if (action.kind() == SuperviseDef.Do.STEER) {
                        if (steered) continue; // one steer a tick
                        steered = true;
                    }
                    apply(w, new SuperviseEvaluator.Firing(w.signalBase + j, action, "fired", action.kind() != SuperviseDef.Do.STEER), facts);
                    if (action.kind() != SuperviseDef.Do.STEER) {
                        ended = true;
                        break;
                    }
                }
                w.currentSignal = null;
                Mailbox.take(w.live.journal(), Mailbox.Direction.OUT, sig);
                executor.traceSignal("read", w.live.launch().childRun(), sig.name(), sig.sticky());
                if (rule.once()) w.signalSpent[j] = true;
            }
        }
        return ended;
    }

    /** Journal key infix of a judgement, in the parent's journal: {@code <step>#judge.<rule>.<n>}. */
    static final String JUDGE = "#judge.";

    /**
     * The judged assertions, last in the order (D30) and skipped when a rule already ended the
     * tick. A judgement is journaled with the child's position when it is made, so a resume counts
     * it and never asks again (D25); a judge that cannot answer still counts, so a failing judge is
     * bounded too.
     */
    private void runJudges(Watch w, SuperviseEvaluator.Facts facts) {
        if (w.stmt == null) return;
        int steps = w.live.journal().all().size();
        long signature = signatureOf(w.live);
        for (int j = 0; j < w.stmt.getJudged().size(); j++) {
            var rule = w.stmt.getJudged().get(j);
            JudgeSchedule schedule = w.schedules.get(j);
            JudgeSchedule.Decision decision = schedule.decide(facts.elapsedMillis(), steps, signature);
            int ruleIndex = w.stmt.getCounted().size() + w.stmt.getCode().size() + j;
            switch (decision) {
                case NOT_YET, SKIP_NO_PROGRESS, STOPPED -> {
                    continue;
                }
                case LIMIT_REACHED -> {
                    note(w, ruleIndex, "judge limit reached");
                    continue;
                }
                case BUDGET_USED_UP -> {
                    note(w, ruleIndex, "judge budget used up");
                    continue;
                }
                case ASK -> {}
            }
            Judge.Verdict verdict;
            String detail = "";
            try {
                var def = executor.loomScript().findEvaluator(rule.evaluator());
                LLMClient client = executor.judgeClient(def, w.judgeBudget, w.enclosing);
                String shown =
                        Judge.facts(facts, steps, facts.trajectory(), rule.seeingContent() ? partialOf(w.live.run()) : null);
                verdict = Judge.ask(client, rule.text(), shown);
            } catch (io.github.llm4j.budget.BudgetExceeded exhausted) {
                schedule.budgetUsedUp();
                note(w, ruleIndex, "judge budget used up");
                continue;
            } catch (RuntimeException failed) {
                verdict = Judge.Verdict.UNREADABLE;
                detail = "the judge could not answer: " + failed.getMessage();
            }
            schedule.asked(facts.elapsedMillis(), steps, signature);
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("rule", ruleIndex);
            record.put("verdict", verdict.name().toLowerCase());
            record.put("detail", detail);
            record.put("steps", steps);
            record.put("elapsedMillis", facts.elapsedMillis());
            record.put("content", rule.seeingContent());
            executor.journal().put(w.stepId + JUDGE + j + "." + (schedule.askedCount() - 1), new RunJournal.Entry("judge", record));
            executor.audit("child_judge", record);
            if (verdict != Judge.Verdict.FAIL || (rule.once() && w.judgedFiredOnce[j])) continue;
            w.judgedFiredOnce[j] = true;
            boolean ended = false;
            boolean steered = false;
            for (var action : rule.actions()) {
                if (action.kind() == SuperviseDef.Do.STEER) {
                    if (steered) continue; // one steer a tick
                    steered = true;
                }
                apply(w, new SuperviseEvaluator.Firing(ruleIndex, action, "fired", action.kind() != SuperviseDef.Do.STEER), facts);
                if (action.kind() != SuperviseDef.Do.STEER) {
                    ended = true;
                    break;
                }
            }
            if (ended) return;
        }
    }

    private void note(Watch w, int ruleIndex, String text) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("rule", ruleIndex);
        record.put("outcome", "note");
        record.put("detail", text);
        executor.journal().put(w.stepId + FIRE + w.sequence++, new RunJournal.Entry("supervise", record));
        executor.audit("child_supervise", record);
    }

    /** Journal key infix of what a supervise rule did, in the parent's journal. */
    static final String FIRE = "#fire.";

    private synchronized void startTicking() {
        long every = executor.superviseTick().toMillis();
        if (every <= 0 || ticker != null) return;
        ticker =
                Executors.newSingleThreadScheduledExecutor(
                        r -> {
                            Thread t = new Thread(r, "loom-supervise");
                            t.setDaemon(true);
                            return t;
                        });
        ticker.scheduleWithFixedDelay(this::tickSafely, every, every, TimeUnit.MILLISECONDS);
    }

    private void tickSafely() {
        try {
            tick();
        } catch (RuntimeException e) {
            log.log(java.util.logging.Level.WARNING, "a supervise tick failed: " + e.getMessage(), e);
        }
    }

    private synchronized void stopTicking() {
        if (ticker != null) ticker.shutdownNow();
        ticker = null;
    }

    /**
     * One look at every watched child: reads its counters, lets each block decide, carries out what
     * it decided and journals every firing and every skip with the child's position (D30). Called
     * every tick by the supervisor's own thread, and by a test when it moves its clock.
     */
    void tick() {
        long now = executor.nowMillis();
        checkDeadlines(now);
        wakeDueSignalWaiters(now); // the deadline of a signal wait is enforced here, as a start's is
        for (Watch w : watches) {
            boolean settled = w.handle.status().isSettled();
            synchronized (w) {
                // a last look when the child has just settled, so a violation that ended it is recorded
                SuperviseEvaluator.Facts facts = factsOf(w, now);
                boolean ended = false;
                for (SuperviseEvaluator.Firing firing : w.evaluator.evaluate(facts)) {
                    apply(w, firing, facts);
                    ended |= firing.endsEvaluation() && firing.delivered();
                }
                if (!ended) ended = runSignalRules(w, facts);
                if (!ended && !settled) runJudges(w, facts);
            }
            if (settled) watches.remove(w);
        }
        boolean deadlines;
        synchronized (tasks) {
            deadlines = tasks.entrySet().stream().anyMatch(e -> e.getValue().deadlineMillis() != null && !e.getKey().status().isSettled());
        }
        boolean signalWaiters;
        synchronized (tasks) {
            signalWaiters = tasks.keySet().stream().anyMatch(h -> h.status() == ChildStatus.WAITING && h.waitsFor() != null);
        }
        if (watches.isEmpty() && !deadlines && !signalWaiters) stopTicking();
    }

    /**
     * A child still going after the deadline of its {@code start} is timed out (D26): the same
     * stop as a cancel, so an effect under way finishes first, and a sleeping or waiting child
     * settles at once. The deadline is wall clock and counts sleep.
     */
    private void checkDeadlines(long now) {
        List<Map.Entry<ChildHandle, Live>> late = new ArrayList<>();
        synchronized (tasks) {
            for (Map.Entry<ChildHandle, Live> e : tasks.entrySet())
                if (e.getValue().deadlineMillis() != null && !e.getKey().status().isSettled() && now >= e.getValue().deadlineMillis())
                    late.add(e);
        }
        for (Map.Entry<ChildHandle, Live> e : late)
            cancelChild(e.getKey(), e.getValue(), null, "timed out: it had " + describe(e.getValue().timeoutMillis()) + " from its start", true);
    }

    private static String describe(long millis) {
        if (millis % 3_600_000 == 0) return millis / 3_600_000 + " hours";
        if (millis % 60_000 == 0) return millis / 60_000 + " minutes";
        return millis / 1000 + " seconds";
    }

    /**
     * Weights that keep a token, a call and a step from cancelling each other out in {@link
     * #signatureOf}: any change in any of them changes the number.
     */
    private static final long TOKEN_WEIGHT = 31;

    private static final long CALL_WEIGHT = 17;

    /** A number that changes whenever the child does something: spends, calls or records a step. */
    private static long signatureOf(Live live) {
        var budget = live.run().getRunBudget();
        var spent = budget == null ? null : budget.spent();
        return (spent == null ? 0 : spent.tokens() * TOKEN_WEIGHT + spent.calls() * CALL_WEIGHT) + live.journal().all().size();
    }

    private SuperviseEvaluator.Facts factsOf(Watch w, long now) {
        var budget = w.live.run().getRunBudget();
        var spent = budget == null ? null : budget.spent();
        long tokens = spent == null ? 0 : spent.tokens();
        long calls = spent == null ? 0 : spent.calls();
        BigDecimal cost = spent == null ? BigDecimal.ZERO : spent.cost();
        boolean running = w.handle.status() == ChildStatus.RUNNING;
        long signature = signatureOf(w.live);
        if (running) w.runningMillis += now - w.lastTick;
        if (signature != w.signature || !running) w.lastProgress = now; // work done, or nothing to do
        w.signature = signature;
        w.lastTick = now;
        return new SuperviseEvaluator.Facts(
                tokens, calls, cost, w.runningMillis, running ? now - w.lastProgress : 0,
                w.live.run().trajectory(), standingStill(w));
    }

    /**
     * How long, in the child's running time, each watched progress field has stood still (D7). The
     * clock starts when the block begins and starts again whenever the field's value is not what
     * it was at the last look; only <em>whether</em> it moved is used, never what it says. Sleep
     * does not count, because running time does not.
     */
    private Map<String, Long> standingStill(Watch w) {
        if (w.progressFields.isEmpty()) return Map.of();
        Map<String, Object> latest = ProgressLog.latest(w.live.journal());
        Map<String, Long> out = new LinkedHashMap<>();
        for (String field : w.progressFields) {
            Object now = latest.get(field);
            if (!java.util.Objects.equals(now, w.progressSeen.get(field))) {
                w.progressSeen.put(field, now);
                w.progressChangedAt.put(field, w.runningMillis);
            }
            out.put(field, w.runningMillis - w.progressChangedAt.getOrDefault(field, 0L));
        }
        return out;
    }

    /**
     * Carries out one firing. A steer or a wrap-up cannot be taken back, so the firing is written
     * down as an intent <em>before</em> it is delivered and rewritten with its outcome after: a run
     * that dies between the two finds the intent on resume and does not act again (a cancel is also
     * protected by the child's own marker).
     */
    private void apply(Watch w, SuperviseEvaluator.Firing firing, SuperviseEvaluator.Facts facts) {
        String origin = "supervise of " + executor.getRunId() + ", rule " + firing.rule();
        String key = w.stepId + FIRE + w.sequence++;
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("rule", firing.rule());
        record.put("action", firing.action().kind().name());
        record.put("tokens", facts.tokens());
        record.put("calls", facts.calls());
        record.put("elapsedMillis", facts.elapsedMillis());
        record.put("idleMillis", facts.idleMillis());
        record.put("at", w.live.journal().all().size()); // the child's position: how many steps it had recorded
        if (w.currentSignal != null) record.put("signal", new LinkedHashMap<>(w.currentSignal)); // which arrival, never its text
        if (firing.delivered()) {
            record.put("outcome", INTENT);
            record.put("detail", "delivery unknown: the run stopped before it was recorded");
            record.put("delivered", 0);
            executor.journal().put(key, new RunJournal.Entry("supervise", new LinkedHashMap<>(record)));
        }
        String outcome = firing.outcome();
        int delivered = 0;
        if (firing.delivered()) {
            var action = firing.action();
            switch (action.kind()) {
                case STEER -> {
                    delivered = w.live.run().steer("*", action.text(), origin);
                    outcome = delivered > 0 ? "fired" : "fired: not delivered, no steerable agent was running";
                }
                case WRAP_UP -> delivered = w.live.run().wrapUp("*", "supervise rule " + firing.rule(), origin);
                case CANCEL -> cancelChild(w.handle, w.live, action.outcome(), "supervise rule " + firing.rule() + " cancelled it");
            }
        }
        record.put("outcome", outcome.startsWith("fired") ? "fired" : outcome);
        record.put("detail", outcome);
        record.put("delivered", delivered);
        executor.journal().put(key, new RunJournal.Entry("supervise", record));
        executor.audit("child_supervise", record);
    }

    /** The outcome written before a firing is delivered; on resume it counts as fired, never as not yet. */
    private static final String INTENT = "intent";

    // ---- steer ----

    /** What a steer's {@code delivered} says until the delivery has been counted. */
    private static final int PENDING = -1;

    /** Journal kind of a {@code steer} statement: who was told, and how many agents took it. */
    static final String STEER = "child-steer";

    /**
     * Tells one {@code steerable} agent of a child what to do next (D12). The text is literal, from
     * the script. If no such agent is running nothing is delivered, which is recorded and is not an
     * error. Recorded in the parent's journal, so a replay never sends it again. The record is made
     * <em>before</em> delivery, so delivery is at most once: a run that dies between the two leaves the
     * steer unsent, and the entry then reads as delivery unknown ({@code weave why} says so).
     */
    void steer(SteerStmt stmt) {
        String stepId = executor.currentStepId();
        if (executor.journal().get(stepId).isPresent()) return; // sent before a restart: not sent again
        boolean steerable =
                executor.loomScript().getAgents().stream()
                        .anyMatch(a -> a.getName().equals(stmt.getAgent()) && a.isSteerable());
        if (!steerable)
            throw new IllegalStateException(
                    "steer " + stmt.getTarget().describe() + " " + stmt.getAgent() + ": the agent "
                            + stmt.getAgent() + " is not steerable, so a parent may not steer it. Mark it steerable: true in the child's script.");
        ChildHandle handle = singleHandle(stmt.getTarget());
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        if (live == null)
            throw new IllegalStateException(
                    stmt.getTarget().describe() + " is a handle this run did not start, so it cannot steer it");
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("agent", stmt.getAgent());
        record.put("delivered", PENDING);
        record.put("text", stmt.getText());
        // the intent first: a run that dies after delivering finds it and does not steer again
        executor.journal().put(stepId, new RunJournal.Entry(STEER, new LinkedHashMap<>(record)));
        int delivered =
                handle.status().isSettled()
                        ? 0
                        : live.run().steer(stmt.getAgent(), stmt.getText(), "parent " + executor.getRunId() + ", line " + stmt.getLine());
        record.put("delivered", delivered);
        executor.journal().put(stepId, new RunJournal.Entry(STEER, record));
        Map<String, Object> audit = new LinkedHashMap<>(record);
        audit.put("child", live.run().getRunId());
        audit.put("outcome", delivered > 0 ? "delivered" : "not delivered");
        executor.audit("child_steer", audit);
    }

    /**
     * The parent suspended. When that is not its {@code wait} finding nothing can run, nothing is
     * awake to supervise the children, so they are paused too (D29): each is asked to suspend at its
     * next step, which lets an effect under way finish first. A resume replays the start and the
     * child goes on from its journal.
     */
    void onParentSuspended(RunSuspended paused) {
        if (paused == suspendedByWait) return;
        List<Live> going = new ArrayList<>();
        synchronized (tasks) {
            for (Map.Entry<ChildHandle, Live> e : tasks.entrySet())
                if (!e.getKey().status().isSettled()) going.add(e.getValue());
        }
        for (Live live : going)
            live.run().control().request(RunControl.Action.SUSPEND, "parent suspended");
    }

    // ---- cancel ----

    /** Journal key, in the child's own journal, of a cancel: it survives a restart (D13). */
    static final String CANCEL_MARKER = "#cancel";

    /** Journal kind of a {@code cancel} statement, in the parent's journal. */
    static final String CANCEL = "child-cancel";

    void cancel(CancelStmt stmt) {
        String stepId = executor.currentStepId();
        ChildHandle handle = singleHandle(stmt.getTarget());
        Live live;
        synchronized (tasks) {
            live = tasks.get(handle);
        }
        if (live == null)
            throw new IllegalStateException(
                    stmt.getTarget().describe() + " is a handle this run did not start, so it cannot cancel it");
        String reason =
                stmt.getReason() != null
                        ? stmt.getReason()
                        : "cancelled by the parent script, line " + stmt.getLine();
        if (stmt.getRewindCheckpoint() != null) {
            rewindChild(stmt, stepId, handle, live, reason);
            return;
        }
        cancelChild(handle, live, stmt.getOutcome(), reason);
        if (executor.journal().get(stepId).isEmpty())
            executor.journal()
                    .put(
                            stepId,
                            new RunJournal.Entry(
                                    CANCEL, Map.of("status", handle.status().word(), "reason", reason)));
    }

    // ---- cancel ... rewind to (F1) ----

    /** Journal key, in the child's own journal, of a parent's request to send it back to a checkpoint. */
    static final String REWIND_REQUEST = "#rewind-request";

    /** Who a boundary written for a parent's cancel names as its author. */
    private static final String REWOUND_BY = "parent";

    /**
     * Sends a child back to a checkpoint it declared and lets it go on (33-D13, F1). The child goes
     * into a new generation of its steps, so what it did stays as history and nothing is deleted;
     * a step identical to one that already ran is not repeated ({@code effects: keep}); and it is
     * sent back to one checkpoint at most as many times as the statement says, counted in the
     * child's own journal so a loop cannot get round it.
     *
     * <p>A child that is asleep or waiting has no thread, so it is re-run at once on the launch
     * method. A running child is asked to stop, which it does at its next step (an effect under way
     * finishes and is journaled first) and is re-run from there. The request is written to the
     * child's journal first, so a restart between the two finishes the job and never repeats it.
     */
    private void rewindChild(CancelStmt stmt, String stepId, ChildHandle handle, Live live, String reason) {
        if (executor.journal().get(stepId).isPresent()) return; // sent back before a restart: not again
        String checkpoint = stmt.getRewindCheckpoint();
        String outcome;
        if (handle.status().isSettled()) {
            outcome = "not sent back: the child had already " + handle.status().word();
        } else if (!reached(live, checkpoint)) {
            outcome = "not sent back: the child has not reached " + checkpoint + " yet";
        } else {
            int used = rewindsTo(live.journal(), checkpoint);
            if (used >= stmt.getRewindAtMost())
                throw new IllegalStateException(
                        "cancel " + stmt.getTarget().describe() + " rewind to " + checkpoint + " at most "
                                + stmt.getRewindAtMost() + " times: the child has already been sent back to " + checkpoint
                                + " " + used + " times. Raise the limit, or cancel it with an outcome instead.");
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("checkpoint", checkpoint);
            request.put("reason", reason);
            request.put("sequence", used + 1);
            live.journal().put(REWIND_REQUEST, new RunJournal.Entry("rewind-request", request));
            outcome = "sent back to " + checkpoint;
            executor.journal()
                    .put(
                            stepId,
                            new RunJournal.Entry(
                                    CANCEL, Map.of("status", handle.status().word(), "reason", reason, "rewind", checkpoint)));
            executor.audit("child_rewind", Map.of("child", live.launch().childRun(), "checkpoint", checkpoint, "reason", reason));
            deliverRewind(handle, live);
            return;
        }
        executor.journal()
                .put(stepId, new RunJournal.Entry(CANCEL, Map.of("status", handle.status().word(), "reason", outcome)));
        executor.audit("child_rewind", Map.of("child", live.launch().childRun(), "checkpoint", checkpoint, "outcome", outcome));
    }

    /** Whether the child's journal says it has passed {@code checkpoint}. */
    private static boolean reached(Live live, String checkpoint) {
        for (Map.Entry<String, RunJournal.Entry> e : live.journal().all().entrySet())
            if (e.getKey().endsWith("#checkpoint")
                    && e.getValue().value() instanceof Map<?, ?> m
                    && checkpoint.equals(m.get("name"))) return true;
        return false;
    }

    /** How many times the journal's boundaries record a parent sending the child back to {@code checkpoint}. */
    private static int rewindsTo(RunJournal journal, String checkpoint) {
        int n = 0;
        for (Generations.Boundary b : new Generations(journal).all())
            if (REWOUND_BY.equals(b.by()) && checkpoint.equals(b.name())) n++;
        return n;
    }

    /**
     * Acts on a request just written: a child with no thread is rewound and re-run now, one that is
     * running is asked to stop and picks the request up when its body ends.
     */
    private void deliverRewind(ChildHandle handle, Live live) {
        synchronized (tasks) {
            if (handle.status() == ChildStatus.RUNNING) {
                live.run().control().request(RunControl.Action.STOP, "parent: sent back to a checkpoint");
                return;
            }
        }
        completeRewind(handle, live);
    }

    /**
     * The parent's request as it still stands, or null: absent, already carried out (the journal's
     * boundaries have caught up with its sequence) or given up on because the child ended first.
     */
    private static Map<?, ?> pendingRewind(RunJournal journal) {
        Optional<RunJournal.Entry> entry = journal.get(REWIND_REQUEST);
        if (entry.isEmpty() || !(entry.get().value() instanceof Map<?, ?> m) || m.get("state") != null) return null;
        int sequence = ((Number) m.get("sequence")).intValue();
        return rewindsTo(journal, String.valueOf(m.get("checkpoint"))) >= sequence ? null : m;
    }

    /**
     * Writes the boundary a pending request asks for, if it has not been written, and runs the
     * child again over its journal. Idempotent and single flight: under one lock, and only for a
     * child that is not settled and has not been cancelled (cancel wins).
     */
    private void completeRewind(ChildHandle handle, Live live) {
        synchronized (tasks) {
            if (handle.status().isSettled() || live.journal().get(CANCEL_MARKER).isPresent()) return;
            if (!applyPendingRewind(live.journal(), live.launch().workflow())) return;
            handle.resume();
            launch(handle, live, live.run());
        }
        monitor.changed();
    }

    /** True when a request was pending and its boundary is now written. */
    private static boolean applyPendingRewind(RunJournal journal, String workflow) {
        Map<?, ?> request = pendingRewind(journal);
        if (request == null) return false;
        String checkpoint = String.valueOf(request.get("checkpoint"));
        io.github.llm4j.loom.travel.RunTravel.Target target =
                io.github.llm4j.loom.travel.RunTravel.resolve(journal, workflow, checkpoint);
        new Generations(journal)
                .start(
                        target.block(),
                        target.from(),
                        checkpoint,
                        REWOUND_BY,
                        null,
                        String.valueOf(request.get("reason")),
                        Map.of(),
                        io.github.llm4j.loom.ast.RewindStmt.Effects.KEEP.phrase(),
                        false);
        return true;
    }

    /** The child ended with a request still pending: it finished first, so the request lapses and is recorded so. */
    private static void lapseRewind(RunJournal journal) {
        Map<?, ?> request = pendingRewind(journal);
        if (request == null) return;
        Map<String, Object> done = new LinkedHashMap<>();
        request.forEach((k, v) -> done.put(String.valueOf(k), v));
        done.put("state", "lapsed: the child ended before it could be stopped");
        journal.put(REWIND_REQUEST, new RunJournal.Entry("rewind-request", done));
    }

    /**
     * Asks a child to stop. Idempotent, and a settled child is left alone (a recorded no-op). The
     * cancel is written to the child's journal first, so a restart cannot run it again. A sleeping
     * or waiting child settles at once; a running one stops at its next step, because an effect
     * under way always finishes and is journaled first (there is no forced kill).
     */
    private void cancelChild(
            ChildHandle handle, Live live, OutcomeStmt.Kind outcome, String reason) {
        cancelChild(handle, live, outcome, reason, false);
    }

    private void cancelChild(
            ChildHandle handle, Live live, OutcomeStmt.Kind outcome, String reason, boolean timeout) {
        if (handle.status().isSettled()) return;
        live.journal()
                .put(
                        CANCEL_MARKER,
                        new RunJournal.Entry(
                                "cancel",
                                Map.of("reason", reason, "outcome", outcome == null ? "" : outcome.phrase(), "timeout", timeout)));
        if (handle.status() == ChildStatus.SLEEPING || handle.status() == ChildStatus.WAITING) {
            if (timeout) handle.timedOut(reason);
            else handle.cancelled(reason, outcome == OutcomeStmt.Kind.USE_PARTIAL ? partialOf(live.run()) : null);
            executor.childRuns().settled(live.run().getRunId(), timeout ? ChildStatus.TIMED_OUT : ChildStatus.CANCELLED);
            return;
        }
        live.run().control().request(RunControl.Action.STOP, "parent: " + reason);
    }

    /** What a child had produced: its variables, the runtime's own left out. */
    private static Map<String, Object> partialOf(HarnessExecutor child) {
        Map<String, Object> out = new LinkedHashMap<>();
        child.getContext().getAll().forEach((k, v) -> {
            if (!k.startsWith("_") && !k.startsWith("#")) out.put(k, v);
        });
        return out;
    }

    private void settleCancelled(HarnessExecutor child, ChildHandle handle, RunJournal.Entry marker) {
        String reason = "cancelled";
        boolean keep = false;
        boolean timeout = false;
        if (marker.value() instanceof Map<?, ?> m) {
            reason = String.valueOf(m.get("reason"));
            timeout = Boolean.TRUE.equals(m.get("timeout"));
            keep = OutcomeStmt.Kind.USE_PARTIAL.phrase().equals(m.get("outcome"));
        }
        if (timeout) handle.timedOut(reason);
        else handle.cancelled(reason, keep ? partialOf(child) : null);
    }

    /**
     * The parent has ended (it finished, halted, failed or was stopped): every child still going
     * is cancelled with {@code reason}, and the end waits for them to settle for at most the grace
     * period. One still unsettled after it is recorded as cancelled with a note that it did not
     * settle; its journal shows where it stopped (decision D10).
     */
    void cancelAll(String reason) {
        stopTicking();
        watches.clear();
        List<Map.Entry<ChildHandle, Live>> going = new ArrayList<>();
        synchronized (tasks) {
            for (Map.Entry<ChildHandle, Live> e : tasks.entrySet())
                if (!e.getKey().status().isSettled()) going.add(e);
        }
        if (going.isEmpty()) return;
        for (Map.Entry<ChildHandle, Live> e : going) cancelChild(e.getKey(), e.getValue(), null, reason);
        long deadline = executor.nowMillis() + executor.childLimits().settleGrace().toMillis();
        for (Map.Entry<ChildHandle, Live> e : going) {
            ChildHandle handle = e.getKey();
            if (handle.status().isSettled()) continue;
            try {
                awaitBody(e.getValue(), Math.max(0, deadline - executor.nowMillis()));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            if (!handle.status().isSettled()) {
                handle.cancelled(
                        reason + "; it did not settle within the grace period of "
                                + executor.childLimits().settleGrace().toSeconds() + " s",
                        null);
                executor.childRuns().settled(e.getValue().run().getRunId(), ChildStatus.CANCELLED);
            }
        }
    }

    /**
     * The parent went back to a checkpoint: the children it started at or after that point in
     * {@code block} belong to a generation that is over, so they are cancelled before the new
     * generation starts its own (D10, D4).
     */
    void cancelSince(String block, int fromIndex, String reason) {
        List<Map.Entry<ChildHandle, Live>> old = new ArrayList<>();
        synchronized (tasks) {
            for (Map.Entry<ChildHandle, Live> e : tasks.entrySet()) {
                String id = e.getValue().stepId();
                if (e.getKey().status().isSettled() || !id.startsWith(block)) continue;
                int end = block.length();
                while (end < id.length() && Character.isDigit(id.charAt(end))) end++;
                if (end > block.length() && Integer.parseInt(id.substring(block.length(), end)) >= fromIndex) old.add(e);
            }
        }
        for (Map.Entry<ChildHandle, Live> e : old) cancelChild(e.getKey(), e.getValue(), null, reason);
        for (Map.Entry<ChildHandle, Live> e : old) {
            try {
                awaitBody(e.getValue(), executor.childLimits().settleGrace().toMillis());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Blocks until the child's current body has finished or {@code millis} have passed. */
    private static void awaitBody(Live live, long millis) throws InterruptedException {
        ChildScheduler.Task task = live.task();
        if (task != null) task.await(millis);
    }

    /** The one handle {@code ref} names, for a statement that acts on a single child. */
    private ChildHandle singleHandle(HandleRef ref) {
        Object base = executor.view().getVariable(ref.name());
        Object found = base;
        if (ref.isKeyed()) {
            String key = ref.keyIsLiteral() ? ref.key() : String.valueOf(ConditionEvaluator.resolvePath(ref.key(), executor.view()));
            found = base instanceof Map<?, ?> map ? map.get(key) : null;
        }
        if (found instanceof ChildHandle h) return h;
        throw new IllegalStateException(
                ref.describe() + " holds no handle at this point: start the child before using it");
    }

    // ---- handles in variables ----

    /**
     * The name a handle is bound under: a plain variable, or one key of a keyed variable. A key
     * written as a path ({@code work[t.name]}) is read from the variable now, as it is for {@code
     * -> results[task.name]}, and must be a plain word.
     */
    private String boundName(HandleRef ref) {
        if (!ref.isKeyed()) return ref.name();
        String key =
                ref.keyIsLiteral()
                        ? ref.key()
                        : String.valueOf(ConditionEvaluator.resolvePath(ref.key(), executor.view()));
        if (!key.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}"))
            throw new IllegalStateException(
                    "the key " + ref.key() + " of " + ref.name() + " is \"" + key
                            + "\", which is not a plain word (letters, digits, - and _), so no child was started under it");
        return ref.name() + "[" + key + "]";
    }

    /** The handles a wait is about: the one it names, or every one in a keyed variable for {@code all}. */
    private Map<String, ChildHandle> handlesOf(WaitStmt stmt) {
        HandleRef ref = stmt.getTarget();
        Object base = executor.view().getVariable(ref.name());
        Map<String, ChildHandle> out = new LinkedHashMap<>();
        // nothing was started under this name (a loop over an empty list): waiting for all of none is waiting for nothing
        if ((stmt.isAll() || stmt.isAny()) && !ref.isKeyed() && (base == null || "".equals(base) || (base instanceof Map<?, ?> none && none.isEmpty())))
            return out;
        if (ref.isKeyed()) {
            String key = ref.keyIsLiteral() ? ref.key() : String.valueOf(ConditionEvaluator.resolvePath(ref.key(), executor.view()));
            if (base instanceof Map<?, ?> map && map.get(key) instanceof ChildHandle h) out.put(key, h);
        } else if (base instanceof ChildHandle h) {
            out.put(ref.name(), h);
        } else if ((stmt.isAll() || stmt.isAny()) && base instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (v instanceof ChildHandle h) out.put(String.valueOf(k), h);
            });
        }
        if (out.isEmpty() && !((stmt.isAll() || stmt.isAny()) && !ref.isKeyed() && base instanceof Map<?, ?>))
            throw new IllegalStateException(
                    ref.describe() + " holds no handle at this point: start the child before waiting for it");
        return out;
    }
}
