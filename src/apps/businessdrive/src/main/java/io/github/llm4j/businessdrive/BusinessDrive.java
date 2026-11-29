package io.github.llm4j.businessdrive;

import io.github.llm4j.agent.task.TaskRegistry;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.tasks.Tasks;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.loom.execution.HarnessExecutor;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.loom.execution.LoomLoader;
import io.github.llm4j.loom.execution.SpendReport;
import io.github.llm4j.loom.execution.ToolRegistry;
import io.github.llm4j.loom.host.AnswerResult;
import io.github.llm4j.loom.host.LoomHost;
import io.github.llm4j.loom.host.Persistence;
import io.github.llm4j.loom.host.RunRecord;
import io.github.llm4j.loom.host.RunRequest;
import io.github.llm4j.loom.ast.LoomScript;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * The BusinessDrive application: runs the workflows on a durable Loom host, records what each run
 * spent against its workspace's monthly allowance, lets the right people answer what runs wait on,
 * and holds the freeze switch. It owns no marketing rule: the script orders the steps and the tasks
 * decide.
 */
public final class BusinessDrive implements AutoCloseable {

    /** The workflows a person may start. */
    public static final Set<String> WORKFLOWS = Set.of("Campaign", "Prospects", "WeeklyReport");

    private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(10);
    // Short, because an answered approval waits for the next look at the store (FRAMEWORK_GAPS.md, A6).
    private static final Duration TRIGGER_POLL = Duration.ofSeconds(2);

    private final Drive drive;
    private final LoomHost host;
    private final Map<String, Crew> working = new ConcurrentHashMap<>();

    /**
     * Opens BusinessDrive.
     *
     * @param script the BusinessDrive Loom script
     * @param runsDir where run journals and triggers are kept
     * @param prices the price table, or null when models are free (offline): spend is then counted in tokens only
     * @param hostSetup applied to the host's builder last, for what only a deployment knows
     */
    public BusinessDrive(Path script, Path runsDir, Drive drive, LLMClientFactory models, PriceTable prices, UnaryOperator<LoomHost.Builder> hostSetup) {
        this.drive = Objects.requireNonNull(drive, "drive");
        Objects.requireNonNull(script, "script");
        Objects.requireNonNull(runsDir, "runsDir");
        LoomScript loaded;
        try {
            loaded = new LoomLoader().load(script.toString());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("the script " + script + " could not be read", e);
        }
        LoomHost.Builder builder = LoomHost.builder(loaded, new ToolRegistry(), Objects.requireNonNull(models, "models"))
                .persistence(Persistence.file(runsDir))
                .scriptFile(script)
                .clock(drive.clock())
                .taskRegistry(Tasks.registry(drive, new TaskRegistry()))
                .runListener(new io.github.llm4j.loom.host.RunListener() {
                    @Override
                    public void ended(RunRecord record, Map<String, Object> variables) {
                        // the host calls the overload with the spend
                    }

                    @Override
                    public void ended(RunRecord record, Map<String, Object> variables, io.github.llm4j.loom.host.RunSpend spend) {
                        charge(record, spend);
                    }
                })
                .customizer(executor -> executor.addTraceListener(event -> traced(executor, event)));
        if (prices != null) builder.priceTable(prices);
        drive.priced(prices != null);
        this.host = Objects.requireNonNull(hostSetup, "hostSetup").apply(builder).build();
        host.validate();
    }

    /** The drive the tasks work on. */
    public Drive drive() {
        return drive;
    }

    /**
     * Starts {@code workflow} for {@code workspace} now, on behalf of {@code person}, who must be
     * a marketer or an admin of it.
     *
     * @return the run's id
     */
    public String start(String workspace, String workflow, String person) {
        Workspace w = drive.workspace(workspace);
        if (!WORKFLOWS.contains(workflow)) throw new IllegalArgumentException("there is no workflow " + workflow + "; there are " + WORKFLOWS);
        requireRole(w, person, Workspace.Role.MARKETER, Workspace.Role.ADMIN);
        String id = workflow.toLowerCase(java.util.Locale.ROOT) + "-" + w.id() + "-" + UUID.randomUUID().toString().substring(0, 8);
        host.start(RunRequest.of(workflow, Map.of("workspace", w.id())).withRunId(id).from(person));
        return id;
    }

    /** What runs of {@code workspace} are waiting on, oldest first. */
    public List<Approval> pending(String workspace) {
        drive.workspace(workspace);
        return host.runs().stream()
                .filter(r -> r.status() == RunRecord.Status.SUSPENDED && r.stepId() != null && r.prompt() != null)
                .filter(r -> workspace.equals(r.inputs().get("workspace")))
                .sorted(Comparator.comparing(RunRecord::updated))
                .map(r -> new Approval(r.runId(), r.stepId(), workspace, r.workflow(), Approval.Kind.of(r.prompt()), r.prompt(), r.updated().toString()))
                .toList();
    }

    /**
     * Answers what a run waits on, as {@code person}, who must hold the role its kind needs.
     *
     * @throws IllegalArgumentException when there is no such question
     * @throws SecurityException when the person may not answer it
     * @throws IllegalStateException when the host did not take the answer (it was already answered)
     */
    public void answer(String workspace, String runId, String stepId, boolean approve, String person) {
        Workspace w = drive.workspace(workspace);
        if (approve && drive.data(w.id()).frozen())
            throw new IllegalStateException("sends are stopped: this stays waiting, and can be approved once an admin resumes sends");
        Approval approval = pending(workspace).stream()
                .filter(a -> a.runId().equals(runId) && a.stepId().equals(stepId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("run " + runId + " of " + workspace + " is not waiting on step " + stepId));
        requireRole(w, person, approval.kind().role());
        AnswerResult result = host.answer(runId, stepId, approve ? "yes" : "no", person);
        if (!result.recorded()) throw new IllegalStateException(result.message());
    }

    /**
     * Stops every send of {@code workspace} at once, as {@code person}, who must be an admin. Runs keep
     * reading, writing and checking; whatever waits for approval keeps waiting.
     */
    public void freeze(String workspace, String person) {
        Workspace w = drive.workspace(workspace);
        requireRole(w, person, Workspace.Role.ADMIN);
        drive.data(w.id()).freeze(true);
        drive.data(w.id()).audit().append(new AuditLog.Entry(drive.now().toString(), "", AuditLog.Kind.FROZEN,
                "all", person, "", "", "", drive.policies(), "every send is stopped"));
    }

    /**
     * Allows sends again, as {@code person}, who must be an admin and must say why. Nothing that waited
     * is sent by this: each still needs its approval.
     */
    public void resume(String workspace, String person, String reason) {
        Workspace w = drive.workspace(workspace);
        requireRole(w, person, Workspace.Role.ADMIN);
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("say why sends may resume");
        drive.data(w.id()).freeze(false);
        drive.data(w.id()).audit().append(new AuditLog.Entry(drive.now().toString(), "", AuditLog.Kind.UNFROZEN,
                "all", person, "", reason.strip(), "", drive.policies(), "sends are allowed again; whatever waited still needs its approval"));
    }

    /** What each crew member of {@code workspace} is doing now: {@code running}, {@code waiting} or {@code idle}. */
    public Map<Crew, String> crewStates(String workspace) {
        Map<Crew, String> states = new java.util.EnumMap<>(Crew.class);
        for (Crew c : Crew.values()) states.put(c, "idle");
        for (RunRecord r : runs(workspace)) {
            if (r.status() == RunRecord.Status.SUSPENDED && r.prompt() != null) {
                states.put(Crew.PUBLISHER, "waiting");
            } else if (r.status() == RunRecord.Status.RUNNING || r.status() == RunRecord.Status.RESUMING) {
                Crew c = working.get(r.runId());
                if (c != null) states.put(c, "running");
            }
        }
        return states;
    }

    /**
     * The exact arguments of the step run {@code runId} of {@code workspace} waits to have approved,
     * unmasked, as Loom keeps them in the run's journal: what will really be sent.
     */
    public Optional<Map<String, Object>> arguments(String workspace, String runId, String stepId) {
        return run(workspace, runId).flatMap(r -> host.payload(r.runId(), stepId));
    }

    /** The runs of {@code workspace}, newest first. */
    public List<RunRecord> runs(String workspace) {
        return host.runs().stream().filter(r -> workspace.equals(r.inputs().get("workspace")))
                .sorted(Comparator.comparing(RunRecord::created).reversed()).toList();
    }

    /** One run, if it is one of {@code workspace}'s. */
    public Optional<RunRecord> run(String workspace, String runId) {
        return host.run(runId).filter(r -> workspace.equals(r.inputs().get("workspace")));
    }

    /** Starts the script's schedules: runs fire on time from now on, once each even with several processes. */
    public void startSchedules() {
        host.startTriggers(TRIGGER_POLL, null, null, null);
    }

    @Override
    public void close() {
        host.stopTriggers();
        host.shutdown(SHUTDOWN_GRACE);
        host.close();
    }

    private void requireRole(Workspace w, String person, Workspace.Role... roles) {
        Workspace.Person p = w.person(person).orElseThrow(() -> new SecurityException(person + " does not work on workspace " + w.id()));
        for (Workspace.Role role : roles) if (p.roles().contains(role)) return;
        throw new SecurityException(person + " needs the role " + List.of(roles) + " for this in workspace " + w.id());
    }

    /**
     * Reports what the run has spent so far to its workspace's ledger. Loom reports the whole run's
     * spend each time part of it ends (earlier parts included), and the ledger charges only the
     * increase, so each model call is counted once.
     */
    private void charge(RunRecord record, io.github.llm4j.loom.host.RunSpend runSpend) {
        String workspace = record.inputs().get("workspace");
        if (workspace == null || drive.workspaces().find(workspace).isEmpty()) return;
        SpendReport spend = runSpend.run();
        SpendReport.Totals total = spend.total();
        BigDecimal cost = total.cost() == null ? BigDecimal.ZERO : total.cost();
        Map<String, BigDecimal> byCrew = new java.util.HashMap<>();
        spend.byAgent().forEach((agent, t) -> Crew.of(agent).ifPresent(c ->
                byCrew.merge(c.label(), t.cost() == null ? BigDecimal.ZERO : t.cost(), BigDecimal::add)));
        drive.data(workspace).credits().charge(YearMonth.from(drive.now().atZone(ZoneOffset.UTC)), record.runId(), cost, total.tokens(), byCrew);
        if (record.status() != RunRecord.Status.RUNNING) working.remove(record.runId());
    }

    /** Keeps track of which crew member each run is busy with, for the console. */
    private void traced(HarnessExecutor executor, io.github.llm4j.loom.execution.TraceEvent event) {
        String runId = executor.getRunId();
        if (runId == null) return;
        String name = switch (event.type()) {
            case io.github.llm4j.loom.execution.TraceEvent.DELEGATE_START -> event.agent();
            case io.github.llm4j.loom.execution.TraceEvent.TASK_START, io.github.llm4j.loom.execution.TraceEvent.EXTRACT_START -> event.text();
            case io.github.llm4j.loom.execution.TraceEvent.POLICY_CHECK -> "Compliance";
            default -> null;
        };
        if (name != null) Crew.of(name).ifPresent(c -> working.put(runId, c));
    }
}
