package io.github.llm4j.loom.inspect.state;

import io.github.llm4j.loom.inspect.otel.LogRec;
import io.github.llm4j.loom.inspect.otel.OtlpJson;
import io.github.llm4j.loom.inspect.otel.Semconv;
import io.github.llm4j.loom.inspect.otel.SpanRec;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the console knows about one run, built only from OpenTelemetry-shaped records: log records
 * say a step started or the run's state changed, finished spans carry what a step used. The same
 * code serves the embedded page and the inspect server, so the two cannot drift apart.
 *
 * <p>It is safe to feed from one thread while others read: every method is synchronized, and {@link
 * #view()} returns a copy. Feeding is idempotent where it can be: a span is counted once however
 * often it arrives, and a log record that repeats or goes backwards in {@code loom.seq} (per
 * process instance) is ignored; a jump forward is counted as a gap.
 */
public final class RunState {

    public enum Status {
        RUNNING,
        SLEEPING,
        PAUSED,
        WAITING,
        FINISHED,
        FAILED,
        STOPPED
    }

    private static final int RECENT = 200;
    private static final int SERIES = 60;

    /** A step that has started and not yet ended. */
    private record Open(
            String spanId,
            String name,
            String kind,
            String agent,
            String tool,
            String step,
            long startNanos) {}

    private static final class Agent {
        long tokens;
        long calls;
        BigDecimal cost = BigDecimal.ZERO;
        long steps;
    }

    private static final class Tool {
        long calls;
        long errors;
        long totalNanos;
        long successes;
        long softFailures;
        final Map<String, Long> failures = new java.util.TreeMap<>();
        final Percentiles latency = new Percentiles();
        ToolTally tally;
    }

    /** One model's calls, as the chat spans report them. */
    private static final class ModelStat {
        long calls;
        long prompt;
        long completion;
        long retries;
        long failovers;
        long truncated;
        long waited;
        long searches;
        long citations;
        final Map<String, Long> failures = new java.util.TreeMap<>();
        final Percentiles latency = new Percentiles();

        /** How this row's calls were batched ({@code native} or {@code concurrent}), or null. */
        String batch;

        /** True when a native batched call was priced at the standard rate (no batch line). */
        boolean standardRate;
    }

    /** What an agent's context looks like now, and how it got there. */
    private static final class ContextStat {
        long used;
        Long window;
        Long usable;
        Double fraction;
        String source;
        long compactions;
        long compactionAttempts;
        Map<String, Object> last;
        final ArrayDeque<Double> series = new ArrayDeque<>();
        long calls;
        long lastNanos;

        /**
         * The last {@link #POINTS} model calls: call number, tokens used, and the fraction the
         * process reported (null when it did not know the window).
         */
        final ArrayDeque<Object[]> points = new ArrayDeque<>();

        /** The last {@link #EVENTS} compactions, each with the call number it followed. */
        final ArrayDeque<Map<String, Object>> events = new ArrayDeque<>();
    }

    private static final int POINTS = 120;
    private static final int EVENTS = 60;

    /** What an agent's window is, from the process or, failing that, from the server's catalog. */
    private record Window(Long window, Long usable, Double fraction, String source) {}

    private Window windowOf(String agent, ContextStat c) {
        if (c.window != null || c.usable != null || c.fraction != null)
            return new Window(c.window, c.usable, c.fraction, "process");
        Long fromCatalog = windows.usable(models.get(agent));
        if (fromCatalog == null) return new Window(null, null, null, null);
        return new Window(null, fromCatalog, c.used / (double) fromCatalog, "catalog");
    }

    private final String client;
    private final String traceId;
    private String runId;
    private String parentRunId;
    private String workflow;
    private Status status = Status.RUNNING;
    private long startedNanos;
    private long endedNanos;
    private long lastEventNanos;
    private long tokens;
    private long calls;
    private BigDecimal cost = BigDecimal.ZERO;

    /** The most points the spend series keeps before it is thinned to every other one. */
    static final int SPEND_POINTS = 600;

    /**
     * Cumulative spend after each finished agent step and each extract call: [millis since start,
     * tokens, cost]. Thinned past {@value #SPEND_POINTS} points.
     */
    private final List<Object[]> spend = new ArrayList<>();

    private final Incidents incidents = new Incidents();
    private final Detectors detectors = new Detectors(incidents, Thresholds.defaults());
    private final SecurityState security = new SecurityState(incidents, detectors::thresholdsFor);
    private java.util.function.Supplier<List<Map<String, Object>>> securityProfile;
    private String controlPending;
    private String controlBy;
    private boolean heldByOperator;
    private Map<String, InspectRules> processRules = Map.of();
    private Map<String, InspectRules> centralRules = Map.of();
    private Map<String, String> models = Map.of();
    private PriceBook prices = PriceBook.EMPTY;

    /** The suffix of a model's row for its batched calls, kept apart from its ordinary ones. */
    static final String BATCH_ROW = " (batch)";
    private WindowBook windows = WindowBook.EMPTY;
    private Map<String, Object> graph;
    private java.util.function.Supplier<List<Map<String, Object>>> ladders;
    private String suspendReason;
    private boolean evaluated = true;
    private String resumeAt;
    private String sleepWakeAt;
    private long gaps;
    private long duplicates;
    private final Map<String, Open> open = new LinkedHashMap<>();
    private final Map<String, Agent> agents = new LinkedHashMap<>();
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final Map<String, Tool> tasks = new LinkedHashMap<>();
    private final Map<String, ModelStat> modelStats = new LinkedHashMap<>();
    private final Map<String, ContextStat> contexts = new LinkedHashMap<>();

    /**
     * Where each statement of the script stands, by {@link StepPaths#normalize normalized} step id:
     * state and how often it ran.
     */
    private final Map<String, Object[]> steps = new LinkedHashMap<>();

    private final Set<String> finished = new HashSet<>();
    private final Map<String, Long> lastSeq = new HashMap<>();
    private final ArrayDeque<Map<String, Object>> recent = new ArrayDeque<>();

    /**
     * The most records a run keeps of what it was built from: enough to show how the run looked at
     * any point of it.
     */
    public static final int HISTORY_MAX = 50_000;

    /** One record as it arrived, kept so the run can be shown as it was. */
    private record Fed(long nanos, String instance, LogRec log, SpanRec span) {}

    private final int historyMax;
    private final ArrayDeque<Fed> fed = new ArrayDeque<>();
    private long fedTotal;
    private Thresholds baseThresholds;

    public RunState(String client, String traceId) {
        this(client, traceId, HISTORY_MAX);
    }

    /**
     * A run that keeps at most {@code historyMax} records of its history (0: none, as a scratch run
     * for a past view does).
     */
    public RunState(String client, String traceId, int historyMax) {
        this.client = client;
        this.traceId = traceId;
        this.historyMax = historyMax;
    }

    public String client() {
        return client;
    }

    public String traceId() {
        return traceId;
    }

    /**
     * The script's workflows as a graph, each node carrying the step path it runs under; null until
     * a producer sets it.
     */
    public synchronized Map<String, Object> graph() {
        return graph;
    }

    /**
     * What each agent can reach, from the static audit (one map per agent: {@code agent} and the
     * tools of each leg, {@code untrusted}, {@code private}, {@code outward}); asked for whenever
     * the view is built, so the page can show what an agent could do next to what it did. Without
     * it nothing is guessed.
     */
    public synchronized void setSecurityProfile(
            java.util.function.Supplier<List<Map<String, Object>>> profile) {
        this.securityProfile = profile;
    }

    /**
     * Where the run's decisions stand on their autonomy ladders; asked for whenever the view is
     * built. Embedded mode only.
     */
    public synchronized void setLadders(
            java.util.function.Supplier<List<Map<String, Object>>> ladders) {
        this.ladders = ladders;
    }

    /**
     * The thresholds the incident rules use (the defaults until a script's {@code inspect} blocks
     * say otherwise).
     */
    public synchronized void setThresholds(Thresholds thresholds) {
        baseThresholds = thresholds;
        detectors.thresholds(thresholds);
    }

    /** The per-agent rules a script's {@code inspect} blocks give, by agent name. */
    public synchronized void setRules(Map<String, InspectRules> rules) {
        processRules = rules == null ? Map.of() : Map.copyOf(rules);
        detectors.rules(merged());
    }

    /** Rules kept at a server, laid over the process's own rule by rule. */
    public synchronized void setCentralRules(Map<String, InspectRules> rules) {
        centralRules = rules == null ? Map.of() : Map.copyOf(rules);
        detectors.rules(merged());
    }

    private Map<String, InspectRules> merged() {
        if (centralRules.isEmpty()) return processRules;
        Map<String, InspectRules> out = new java.util.LinkedHashMap<>(processRules);
        centralRules.forEach((agent, c) -> out.merge(agent, c, RunState::over));
        return out;
    }

    /** {@code top}'s rules where it sets one, else {@code base}'s. */
    private static InspectRules over(InspectRules base, InspectRules top) {
        return new InspectRules(
                top.sameAction() != null ? top.sameAction() : base.sameAction(),
                top.sameOutput() != null ? top.sameOutput() : base.sameOutput(),
                top.toolFailures() != null ? top.toolFailures() : base.toolFailures(),
                top.ungroundedWarn() != null ? top.ungroundedWarn() : base.ungroundedWarn(),
                top.ungroundedHigh() != null ? top.ungroundedHigh() : base.ungroundedHigh(),
                top.pausedLongerThanSeconds() != null
                        ? top.pausedLongerThanSeconds()
                        : base.pausedLongerThanSeconds(),
                top.noProgressRounds() != null ? top.noProgressRounds() : base.noProgressRounds(),
                top.noProgressVariable() != null
                        ? top.noProgressVariable()
                        : base.noProgressVariable(),
                top.telemetry() == null ? base.telemetry() : top.telemetry().over(base.telemetry()),
                top.security() == null ? base.security() : top.security().over(base.security()));
    }

    /** The agents this run has shown or declared, and the model each declared agent uses. */
    public synchronized java.util.Set<String> agentNames() {
        java.util.Set<String> out = new java.util.TreeSet<>(agents.keySet());
        out.addAll(models.keySet());
        return out;
    }

    public synchronized Map<String, String> models() {
        return models;
    }

    public synchronized void setModels(Map<String, String> models) {
        this.models = models == null ? Map.of() : Map.copyOf(models);
    }

    /**
     * Context windows kept at the server: an agent whose process did not report a window gets one
     * from here, by its model, from now on and in what it already showed. What a process reports
     * wins.
     */
    public synchronized void setWindows(WindowBook windows) {
        this.windows = windows == null ? WindowBook.EMPTY : windows;
        for (Map.Entry<String, ContextStat> e : contexts.entrySet()) {
            ContextStat c = e.getValue();
            if (c.calls == 0) continue;
            Window w = windowOf(e.getKey(), c);
            detectors.onContext(
                    e.getKey(), w.fraction(), c.used, w.usable(), c.compactions, c.lastNanos);
        }
    }

    public synchronized WindowBook windows() {
        return windows;
    }

    public synchronized void setPrices(PriceBook prices) {
        this.prices = prices == null ? PriceBook.EMPTY : prices;
    }

    public synchronized void setGraph(Map<String, Object> graph) {
        this.graph = graph;
    }

    /** The run that started this one, or null for a run nobody started. */
    public synchronized String parentRunId() {
        return parentRunId;
    }

    public synchronized String runId() {
        return runId;
    }

    public synchronized long lastEventNanos() {
        return lastEventNanos;
    }

    public synchronized Status status() {
        return status;
    }

    // ------------------------------------------------------------------------------ feeding

    /** Applies a log record from the process instance {@code instance}. */
    public synchronized void apply(String instance, LogRec r) {
        keep(new Fed(r.timeNanos(), instance, r, null));
        long seq = r.seq();
        if (seq >= 0 && instance != null) {
            Long last = lastSeq.get(instance);
            if (last != null) {
                if (seq <= last) {
                    duplicates++;
                    return;
                }
                if (seq > last + 1) gaps += seq - last - 1;
            }
            lastSeq.put(instance, seq);
        }
        touch(r.timeNanos());
        switch (r.eventName()) {
            case Semconv.EV_SIGNAL -> signalSeen(r);
            case Semconv.EV_PROGRESS -> progressSeen(r);
            case Semconv.EV_RUN_START -> runStart(r);
            case Semconv.EV_RUN_END -> runEnd(r);
            case Semconv.EV_RUN_SUSPENDED -> runSuspended(r);
            case Semconv.EV_SPAN_START -> spanStart(r);
            case Semconv.EV_INSPECT_SAMPLE -> detectors.onSample(
                    r.text(Semconv.LOOM_INSPECT_AGENT),
                    r.text(Semconv.LOOM_INSPECT_VAR),
                    r.text(Semconv.LOOM_INSPECT_LOOP),
                    r.text(Semconv.LOOM_INSPECT_HASH),
                    r.timeNanos());
            case Semconv.EV_CONTROL -> control(r);
            case Semconv.EV_CONTEXT -> contextSample(r);
            case Semconv.EV_COMPACTION -> compactionSeen(r);
            case Semconv.EV_FAILURE -> failureSeen(r);
            case Semconv.EV_GUARD -> security.onGuard(r.text("loom.data.event"));
            case Semconv.EV_FANOUT_EXCEEDED -> detectors.onFanoutExceeded(
                    r.text(Semconv.LOOM_STEP),
                    r.text("loom.data.list"),
                    r.text("loom.data.producer"),
                    r.text("loom.data.count"),
                    r.text("loom.data.max"),
                    r.timeNanos());
            case Semconv.EV_BUDGET -> detectors.onBudget(
                    String.valueOf(r.text("loom.data.budget")),
                    r.text("loom.data.kind"),
                    r.body(),
                    r.timeNanos());
            default -> {}
        }
        if (!Semconv.EV_CONTEXT.equals(r.eventName()))
            remember(r); // one per model call: the feed would be all context lines
    }

    /** Applies a finished span. */
    public synchronized void apply(SpanRec s) {
        keep(new Fed(s.endNanos(), null, null, s));
        if (!finished.add(s.spanId())) return; // already counted
        touch(s.endNanos());
        Open was = open.remove(s.spanId());
        String kind = s.text(Semconv.LOOM_SPAN_KIND);
        if (kind == null) return;
        if (Semconv.KIND_MODEL.equals(
                kind)) { // a model call belongs to its agent's step: it adds to the statistics, not
            // to the steps or the feed
            modelEnded(s);
            return;
        }
        rememberEnd(s, kind);
        stepState(
                s.text(Semconv.LOOM_STEP),
                kind,
                s.statusCode() == SpanRec.STATUS_ERROR ? "failed" : "done");
        switch (kind) {
            case Semconv.KIND_AGENT -> {
                agentEnded(s);
                detectors.onAgentEnd(
                        s.text(Semconv.GEN_AI_AGENT_NAME),
                        s.text(Semconv.LOOM_STEP),
                        s.text(Semconv.LOOM_OUTPUT_HASH),
                        number(s.attr(Semconv.LOOM_GROUNDING_FIGURES)),
                        number(s.attr(Semconv.LOOM_GROUNDING_UNGROUNDED)),
                        s.text(Semconv.LOOM_GROUNDING_EXAMPLES),
                        s.endNanos());
            }
            case Semconv.KIND_TOOL -> {
                toolEnded(s, was);
                // a call the runtime blocked as a repeat says nothing about whether the tool works:
                // neither a failure nor a success
                if (!Boolean.TRUE.equals(s.attr(Semconv.LOOM_TOOL_NO_RESULT)))
                    detectors.onToolEnd(
                            s.text(Semconv.GEN_AI_AGENT_NAME),
                            s.text(Semconv.GEN_AI_TOOL_NAME),
                            s.statusCode() == SpanRec.STATUS_ERROR,
                            s.text(Semconv.LOOM_STEP),
                            s.endNanos());
            }
            case Semconv.KIND_TASK -> taskEnded(s);
            case Semconv.KIND_SLEEP -> {
                sleepWakeAt = null;
                if (status == Status.SLEEPING) status = Status.RUNNING;
            }
            default -> {}
        }
    }

    /** Signals this run sent, by the run they went to, and signals it read, by the run they came from (messages only: a latch is not consumed). */
    private final Map<String, Integer> signalsSent = new java.util.HashMap<>();

    private final Map<String, Integer> signalsRead = new java.util.HashMap<>();

    /** What this run last reported about itself, field by field (declared progress, phase 34b). */
    private final Map<String, Object> progress = new LinkedHashMap<>();

    /**
     * A signal record: counts a message sent to, or read from, another run. A record missing its peer
     * or op is ignored, so a newer or odd process never breaks the page.
     */
    private void signalSeen(LogRec r) {
        String op = r.text("loom.data.op");
        String peer = r.text("loom.data.peer");
        if (op == null || peer == null || Boolean.TRUE.equals(r.attr("loom.data.sticky"))) return;
        if ("sent".equals(op)) signalsSent.merge(peer, 1, Integer::sum);
        else if ("read".equals(op)) signalsRead.merge(peer, 1, Integer::sum);
    }

    private void progressSeen(LogRec r) {
        for (Map.Entry<String, Object> a : r.attributes().entrySet())
            if (a.getKey().startsWith("loom.data.f.")) progress.put(a.getKey().substring("loom.data.f.".length()), a.getValue());
    }

    /** How many messages this run sent to {@code peerRunId}. */
    public synchronized int signalsSentTo(String peerRunId) {
        return signalsSent.getOrDefault(peerRunId, 0);
    }

    /** How many messages this run read from {@code peerRunId}. */
    public synchronized int signalsReadFrom(String peerRunId) {
        return signalsRead.getOrDefault(peerRunId, 0);
    }

    private void runStart(LogRec r) {
        if (r.text(Semconv.LOOM_RUN_ID) != null) runId = r.text(Semconv.LOOM_RUN_ID);
        if (r.text(Semconv.LOOM_WORKFLOW) != null) workflow = r.text(Semconv.LOOM_WORKFLOW);
        if (r.text(Semconv.LOOM_PARENT_RUN_ID) != null) parentRunId = r.text(Semconv.LOOM_PARENT_RUN_ID);
        if (startedNanos == 0) startedNanos = r.timeNanos();
        if ("false".equals(r.text(Semconv.LOOM_EVALUATED))) evaluated = false;
        if (Boolean.TRUE.equals(r.attr(Semconv.LOOM_SERVED))) security.onServedRun();
        endedNanos = 0;
        status = Status.RUNNING;
        suspendReason = null;
        resumeAt = null;
        sleepWakeAt = null;
        open.clear(); // whatever the earlier process had open ended with it
        controlPending = null;
        heldByOperator = false;
        detectors.onResumed(r.timeNanos());
    }

    private void runEnd(LogRec r) {
        String outcome = String.valueOf(r.text(Semconv.LOOM_RUN_STATUS));
        switch (outcome) {
            case Semconv.STATUS_COMPLETED -> status = Status.FINISHED;
            case Semconv.STATUS_FAILED -> status = Status.FAILED;
            case Semconv.STATUS_STOPPED, Semconv.STATUS_BUDGET, Semconv.STATUS_HALTED -> status =
                    Status.STOPPED;
            case Semconv.STATUS_SUSPENDED -> {
                if (status != Status.SLEEPING && status != Status.WAITING) status = Status.PAUSED;
            }
            default -> {}
        }
        if (status == Status.FINISHED || status == Status.FAILED || status == Status.STOPPED) {
            endedNanos = r.timeNanos();
            controlPending = null; // nothing can be asked of a run that has ended
            heldByOperator = false;
            detectors.onRunEnd(r.timeNanos());
            security.onRunEnd(r.timeNanos());
            if (status == Status.FAILED && r.text(Semconv.LOOM_RUN_FAILED_NAME) != null) {
                detectors.onBroken(
                        r.text(Semconv.LOOM_RUN_FAILED_KIND),
                        r.text(Semconv.LOOM_RUN_FAILED_NAME),
                        r.text(Semconv.LOOM_RUN_FAILED_STEP),
                        r.text(Semconv.LOOM_RUN_FAILED_CATEGORY),
                        r.timeNanos());
            }
        }
        open.clear();
        controlPending = null;
    }

    /**
     * A pause, resume, suspend or stop an operator asked for: queued until the run reaches a step,
     * then in effect. Not an incident: someone meant it.
     */
    private void control(LogRec r) {
        String action = r.text(Semconv.LOOM_CONTROL_ACTION);
        String state = r.text(Semconv.LOOM_CONTROL_STATE);
        String by = r.text(Semconv.LOOM_CONTROL_BY);
        if (action == null || state == null) return;
        switch (state) {
            case "requested" -> {
                controlPending = action;
                controlBy = by;
            }
            case "held" -> {
                heldByOperator = true;
                controlPending = null;
                status = Status.PAUSED;
                suspendReason = "OPERATOR";
            }
            case "resumed", "cancelled" -> {
                if (action.equals(controlPending) || "pause".equals(action)) controlPending = null;
                if (heldByOperator) {
                    heldByOperator = false;
                    if (status == Status.PAUSED && "OPERATOR".equals(suspendReason)) {
                        status = Status.RUNNING;
                        suspendReason = null;
                    }
                }
            }
            case "applied" -> controlPending =
                    null; // the run ends next (stopped, or suspended by the operator)
            default -> {}
        }
    }

    private void runSuspended(LogRec r) {
        suspendReason = r.text(Semconv.LOOM_SUSPEND_REASON);
        resumeAt = r.text(Semconv.LOOM_RESUME_AT);
        if ("SLEEP".equals(suspendReason)) {
            status = Status.SLEEPING;
            sleepWakeAt = resumeAt;
        } else if ("HUMAN".equals(suspendReason)) {
            status = Status.WAITING;
        } else if ("OPERATOR".equals(suspendReason)) {
            status = Status.PAUSED; // suspended by a person: shown as paused, and not an incident
        } else {
            status = Status.PAUSED;
            detectors.onPaused(suspendReason, resumeAt, r.timeNanos());
        }
    }

    private void spanStart(LogRec r) {
        String id = r.spanId();
        if (id == null || finished.contains(id)) return;
        String kind = String.valueOf(r.text(Semconv.LOOM_SPAN_KIND));
        open.put(
                id,
                new Open(
                        id,
                        r.body(),
                        kind,
                        r.text(Semconv.GEN_AI_AGENT_NAME),
                        r.text(Semconv.GEN_AI_TOOL_NAME),
                        r.text(Semconv.LOOM_STEP),
                        r.timeNanos()));
        stepState(r.text(Semconv.LOOM_STEP), kind, "running");
        if (Semconv.KIND_SLEEP.equals(kind)) {
            sleepWakeAt = r.text(Semconv.LOOM_SLEEP_WAKE_AT);
            status = Status.SLEEPING;
        } else if (status == Status.SLEEPING
                || status == Status.PAUSED
                || status == Status.WAITING) {
            if (status == Status.PAUSED) detectors.onResumed(r.timeNanos());
            status = Status.RUNNING; // something started, so the run is going again
        }
        if (Semconv.KIND_TOOL.equals(kind)) {
            detectors.onToolStart(
                    r.text(Semconv.GEN_AI_AGENT_NAME),
                    r.text(Semconv.LOOM_STEP),
                    r.text(Semconv.GEN_AI_TOOL_NAME),
                    r.text(Semconv.LOOM_ACTION_HASH),
                    r.timeNanos());
        }
    }

    private void agentEnded(SpanRec s) {
        String name = s.text(Semconv.GEN_AI_AGENT_NAME);
        if (name == null) return;
        Agent a = agents.computeIfAbsent(name, k -> new Agent());
        long t = number(s.attr(Semconv.LOOM_USAGE_TOTAL_TOKENS));
        long c = number(s.attr(Semconv.LOOM_USAGE_CALLS));
        BigDecimal usd = decimal(s.attr(Semconv.LOOM_COST_USD));
        if (s.attr(Semconv.LOOM_COST_USD) == null && !prices.isEmpty()) {
            // the process has no price file: cost the step here, from the tokens it reported and
            // the model its agent uses
            BigDecimal priced =
                    prices.cost(
                            models.get(name),
                            number(s.attr(Semconv.GEN_AI_USAGE_INPUT_TOKENS)),
                            number(s.attr(Semconv.GEN_AI_USAGE_OUTPUT_TOKENS)));
            if (priced != null) usd = priced;
        }
        a.tokens += t;
        a.calls += c;
        a.cost = a.cost.add(usd);
        a.steps++;
        tokens += t;
        calls += c;
        cost = cost.add(usd);
        spendPoint(s.endNanos());
    }

    /**
     * Adds a point to the spend series at {@code endNanos}, with the totals as they stand, and
     * thins the series to every other point once it passes {@value #SPEND_POINTS} (keeping the
     * first and the last), so it stays bounded however long the run.
     */
    private void spendPoint(long endNanos) {
        spend.add(
                new Object[] {
                    startedNanos > 0 ? Math.max(0, (endNanos - startedNanos) / 1_000_000L) : 0L,
                    tokens,
                    cost.toPlainString()
                });
        if (spend.size() > SPEND_POINTS) {
            for (int i = spend.size() - 2; i >= 1; i -= 2) spend.remove(i);
        }
    }

    private void toolEnded(SpanRec s, Open was) {
        String name = s.text(Semconv.GEN_AI_TOOL_NAME);
        if (name == null) return;
        security.onTool(
                s.text(Semconv.GEN_AI_AGENT_NAME),
                name,
                s.text(Semconv.LOOM_TOOL_REACH),
                !Boolean.FALSE.equals(s.attr(Semconv.LOOM_TOOL_REACH_KNOWN)),
                s.text(Semconv.LOOM_INJECTION_PATTERNS),
                number(s.attr(Semconv.LOOM_INJECTION_COUNT)),
                s.text(Semconv.ERROR_TYPE),
                Boolean.TRUE.equals(s.attr(Semconv.LOOM_TOOL_NO_RESULT)),
                s.text(Semconv.LOOM_STEP),
                s.endNanos());
        Tool t = tools.computeIfAbsent(name, k -> new Tool());
        if (t.tally == null) t.tally = new ToolTally(name);
        t.calls++;
        long nanos = Math.max(0, s.endNanos() - s.startNanos());
        t.totalNanos += nanos;
        boolean noResult = Boolean.TRUE.equals(s.attr(Semconv.LOOM_TOOL_NO_RESULT));
        if (s.statusCode() == SpanRec.STATUS_ERROR) {
            t.errors++;
            String category = s.text(Semconv.ERROR_TYPE);
            t.failures.merge(category == null ? "other" : category, 1L, Long::sum);
            if (Boolean.TRUE.equals(s.attr(Semconv.LOOM_TOOL_SOFT_FAILURE))) t.softFailures++;
        } else if (!noResult) {
            t.successes++;
        }
        if (!noResult) {
            long millis =
                    s.attr(Semconv.LOOM_TOOL_DURATION_MS) != null
                            ? number(s.attr(Semconv.LOOM_TOOL_DURATION_MS))
                            : nanos / 1_000_000L;
            boolean failed = s.statusCode() == SpanRec.STATUS_ERROR;
            detectors.onToolCall(
                    s.text(Semconv.GEN_AI_AGENT_NAME),
                    name,
                    !failed,
                    s.text(Semconv.ERROR_TYPE),
                    millis,
                    t.latency.p50(),
                    t.latency.count(),
                    s.endNanos());
            t.latency.add(millis);
            t.tally.record(
                    s.text(Semconv.GEN_AI_AGENT_NAME),
                    !failed,
                    s.text(Semconv.ERROR_TYPE),
                    OtlpJson.instant(s.endNanos()).toString(),
                    millis,
                    Boolean.TRUE.equals(s.attr(Semconv.LOOM_TOOL_SOFT_FAILURE)));
        } else {
            t.tally.skipped();
        }
    }

    /**
     * A task finished: it counts like a tool call (a replayed or simulated one ran nowhere, so it
     * counts for nothing).
     */
    private void taskEnded(SpanRec s) {
        String name = s.text(Semconv.LOOM_TASK);
        if (name == null
                || Boolean.TRUE.equals(s.attr("loom.replayed"))
                || "simulated".equals(s.text(Semconv.LOOM_TASK_OUTCOME))) return;
        Tool t = tasks.computeIfAbsent(name, k -> new Tool());
        if (t.tally == null) t.tally = new ToolTally(name, "task");
        boolean failed = s.statusCode() == SpanRec.STATUS_ERROR;
        long millis = Math.max(0, s.endNanos() - s.startNanos()) / 1_000_000L;
        t.calls++;
        t.totalNanos += Math.max(0, s.endNanos() - s.startNanos());
        if (failed) {
            t.errors++;
            String category = s.text(Semconv.ERROR_TYPE);
            t.failures.merge(category == null ? "other" : category, 1L, Long::sum);
        } else {
            t.successes++;
        }
        t.latency.add(millis);
        t.tally.record(
                null,
                !failed,
                s.text(Semconv.ERROR_TYPE),
                OtlpJson.instant(s.endNanos()).toString(),
                millis,
                false);
    }

    /**
     * A task or delegate failed. If its {@code on_failure} took over, that is an incident; if not,
     * the run's end says so.
     */
    /** The words the runtime uses when a channel's question limit is spent. */
    private static final String QUESTION_LIMIT_MARK = "question limit";

    private void failureSeen(LogRec r) {
        if ("remote".equals(r.text(Semconv.LOOM_FAILURE_KIND)))
            detectors.onRemoteFailed(
                    r.text(Semconv.LOOM_FAILURE_NAME),
                    r.text(Semconv.LOOM_STEP),
                    number(r.attr(Semconv.LOOM_FAILURE_ATTEMPTS)),
                    Boolean.TRUE.equals(r.attr(Semconv.LOOM_FAILURE_HANDLED)),
                    String.valueOf(r.text(Semconv.LOOM_FAILURE_ERROR)).contains(QUESTION_LIMIT_MARK),
                    r.timeNanos());
        if (!Boolean.TRUE.equals(r.attr(Semconv.LOOM_FAILURE_HANDLED))) return;
        detectors.onDiverted(
                r.text(Semconv.LOOM_FAILURE_KIND),
                r.text(Semconv.LOOM_FAILURE_NAME),
                r.text(Semconv.LOOM_STEP),
                r.text(Semconv.LOOM_FAILURE_CATEGORY),
                number(r.attr(Semconv.LOOM_FAILURE_ATTEMPTS)),
                r.timeNanos());
    }

    /**
     * Adds an extractor's model call to the run's totals. An agent's calls reach the totals when
     * its step ends; an extract step is no agent's step, so its call would be in the models table
     * and missing from the tokens, the calls and the cost of the run.
     */
    private void extractCounted(SpanRec s, String model, ModelStat row) {
        long in = number(s.attr(Semconv.GEN_AI_USAGE_INPUT_TOKENS));
        long out = number(s.attr(Semconv.GEN_AI_USAGE_OUTPUT_TOKENS));
        tokens += in + out;
        calls++;
        if (!prices.isEmpty()) {
            boolean nativeBatch = Semconv.BATCH_NATIVE.equals(row.batch);
            BigDecimal priced =
                    nativeBatch ? prices.batchCost(model, in, out) : prices.cost(model, in, out);
            if (nativeBatch && priced != null && !prices.hasBatchPrice(model))
                row.standardRate = true;
            if (priced != null) cost = cost.add(priced);
        }
        spendPoint(s.endNanos());
    }

    private void modelEnded(SpanRec s) {
        String model = s.text(Semconv.GEN_AI_RESPONSE_MODEL);
        if (model == null) model = s.text(Semconv.GEN_AI_REQUEST_MODEL);
        // a batched call waited in a queue for up to a day: its own row, never in the latency
        String batch = s.text(Semconv.LLM4J_BATCH_MODE);
        String row = (model == null ? "unknown" : model) + (batch == null ? "" : BATCH_ROW);
        ModelStat m = modelStats.computeIfAbsent(row, k -> new ModelStat());
        m.batch = batch;
        m.calls++;
        m.prompt += number(s.attr(Semconv.GEN_AI_USAGE_INPUT_TOKENS));
        m.completion += number(s.attr(Semconv.GEN_AI_USAGE_OUTPUT_TOKENS));
        if (Semconv.OP_EXTRACT.equals(s.text(Semconv.GEN_AI_OPERATION_NAME)))
            extractCounted(s, model, m);
        long attempts =
                s.attr(Semconv.LOOM_MODEL_ATTEMPTS) == null
                        ? 1
                        : number(s.attr(Semconv.LOOM_MODEL_ATTEMPTS));
        m.retries += Math.max(0, attempts - 1);
        m.waited += number(s.attr(Semconv.LOOM_MODEL_WAITED_MS));
        String failovers = s.text(Semconv.LOOM_MODEL_FAILOVERS);
        if (failovers != null && !failovers.isBlank()) m.failovers += failovers.split(",").length;
        if (Boolean.TRUE.equals(s.attr(Semconv.LOOM_MODEL_TRUNCATED))) m.truncated++;
        m.searches += number(s.attr(Semconv.LOOM_MODEL_SEARCHES));
        m.citations += number(s.attr(Semconv.LOOM_MODEL_CITATIONS));
        if (s.statusCode() == SpanRec.STATUS_ERROR) {
            String category = s.text(Semconv.ERROR_TYPE);
            m.failures.merge(category == null ? "other" : category, 1L, Long::sum);
        }
        long millis =
                s.attr(Semconv.LOOM_MODEL_DURATION_MS) != null
                        ? number(s.attr(Semconv.LOOM_MODEL_DURATION_MS))
                        : Math.max(0, s.endNanos() - s.startNanos()) / 1_000_000L;
        String agent = s.text(Semconv.GEN_AI_AGENT_NAME);
        detectors.onModelCall(
                agent,
                s.text(Semconv.LOOM_STEP),
                Boolean.TRUE.equals(s.attr(Semconv.LOOM_MODEL_TRUNCATED)),
                number(s.attr(Semconv.GEN_AI_USAGE_OUTPUT_TOKENS)),
                s.text(Semconv.GEN_AI_RESPONSE_FINISH_REASONS),
                s.endNanos());
        if (batch != null) return;
        if (s.statusCode() != SpanRec.STATUS_ERROR)
            detectors.onModelDuration(
                    model == null ? "unknown" : model,
                    agent,
                    millis,
                    m.latency.p50(),
                    m.latency.count(),
                    s.endNanos());
        m.latency.add(millis);
    }

    private void contextSample(LogRec r) {
        String agent = r.text(Semconv.GEN_AI_AGENT_NAME);
        if (agent == null) return;
        ContextStat c = contexts.computeIfAbsent(agent, k -> new ContextStat());
        c.used = number(r.attr(Semconv.LOOM_CONTEXT_USED));
        c.window =
                r.attr(Semconv.LOOM_CONTEXT_WINDOW) == null
                        ? null
                        : number(r.attr(Semconv.LOOM_CONTEXT_WINDOW));
        c.usable =
                r.attr(Semconv.LOOM_CONTEXT_USABLE) == null
                        ? null
                        : number(r.attr(Semconv.LOOM_CONTEXT_USABLE));
        c.fraction =
                r.attr(Semconv.LOOM_CONTEXT_FRACTION) instanceof Number f ? f.doubleValue() : null;
        c.source = r.text(Semconv.LOOM_CONTEXT_SOURCE);
        if (c.fraction != null) {
            c.series.addLast(c.fraction);
            while (c.series.size() > SERIES) c.series.removeFirst();
        }
        c.calls++;
        c.lastNanos = r.timeNanos();
        c.points.addLast(new Object[] {c.calls, c.used, c.fraction});
        while (c.points.size() > POINTS) c.points.removeFirst();
        Window w = windowOf(agent, c);
        detectors.onContext(agent, w.fraction(), c.used, w.usable(), c.compactions, r.timeNanos());
    }

    private void compactionSeen(LogRec r) {
        String agent = r.text(Semconv.GEN_AI_AGENT_NAME);
        if (agent == null) return;
        ContextStat c = contexts.computeIfAbsent(agent, k -> new ContextStat());
        c.compactionAttempts++;
        String outcome = r.text(Semconv.LOOM_COMPACTION_OUTCOME);
        if ("COMPACTED".equals(outcome)) c.compactions++;
        Map<String, Object> last = new LinkedHashMap<>();
        last.put("strategy", r.text(Semconv.LOOM_COMPACTION_STRATEGY));
        last.put("outcome", outcome);
        last.put("before", number(r.attr(Semconv.LOOM_COMPACTION_BEFORE)));
        last.put("after", number(r.attr(Semconv.LOOM_COMPACTION_AFTER)));
        last.put("at", OtlpJson.instant(r.timeNanos()).toString());
        c.last = last;
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("n", c.calls);
        event.put("strategy", last.get("strategy"));
        event.put("outcome", outcome);
        event.put("before", last.get("before"));
        event.put("after", last.get("after"));
        c.events.addLast(event);
        while (c.events.size() > EVENTS) c.events.removeFirst();
        detectors.onCompaction(
                agent,
                outcome,
                number(r.attr(Semconv.LOOM_COMPACTION_BEFORE)),
                number(r.attr(Semconv.LOOM_COMPACTION_AFTER)),
                r.timeNanos());
    }

    /**
     * A tool call shares its step id with the agent that made it, so only agent, task and sleep
     * spans speak for a step.
     */
    private void stepState(String step, String kind, String state) {
        if (step == null || Semconv.KIND_TOOL.equals(kind) || Semconv.KIND_WORKFLOW.equals(kind))
            return;
        Object[] st = steps.computeIfAbsent(StepPaths.normalize(step), k -> new Object[] {"", 0});
        if ("running".equals(state)) st[1] = (Integer) st[1] + 1;
        st[0] = state;
    }

    private void touch(long nanos) {
        if (nanos > lastEventNanos) lastEventNanos = nanos;
    }

    private void remember(LogRec r) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("at", OtlpJson.instant(r.timeNanos()).toString());
        line.put("event", r.eventName());
        String agent = r.text(Semconv.GEN_AI_AGENT_NAME);
        if (agent != null) line.put("agent", agent);
        String text = r.body();
        String kind = r.text(Semconv.LOOM_SPAN_KIND);
        if (Semconv.EV_SPAN_START.equals(r.eventName()) && kind != null) {
            line.put("kind", kind);
            // a started step reads as what it is doing: the tool and its input, or the task given
            // to the agent
            String input = r.text(Semconv.LOOM_TEXT);
            String tool = r.text(Semconv.GEN_AI_TOOL_NAME);
            if (tool != null) text = tool + (input != null ? " " + input : "");
            else if (input != null) text = input;
            if (Semconv.KIND_SLEEP.equals(kind)) {
                text = "sleeping";
                if (r.text(Semconv.LOOM_SLEEP_WAKE_AT) != null)
                    line.put("until", r.text(Semconv.LOOM_SLEEP_WAKE_AT));
            }
        }
        line.put("text", text);
        recent.addLast(line);
        while (recent.size() > RECENT) recent.removeFirst();
    }

    /**
     * A finished step goes in the latest-events feed too, with its result text when the detail
     * level allows one.
     */
    private void rememberEnd(SpanRec s, String kind) {
        if (Semconv.KIND_WORKFLOW.equals(kind)) return;
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("at", OtlpJson.instant(s.endNanos()).toString());
        line.put("event", "loom." + kind + ".end");
        line.put("kind", kind);
        String agent = s.text(Semconv.GEN_AI_AGENT_NAME);
        if (agent != null) line.put("agent", agent);
        String text = s.text(Semconv.LOOM_TEXT);
        boolean failed = s.statusCode() == SpanRec.STATUS_ERROR;
        if (text == null && Semconv.KIND_SLEEP.equals(kind)) text = "woke up";
        line.put("text", text != null ? text : s.name() + (failed ? " failed" : ""));
        if (failed) line.put("failed", true);
        recent.addLast(line);
        while (recent.size() > RECENT) recent.removeFirst();
    }

    // ------------------------------------------------------------------------------ history

    private void keep(Fed f) {
        if (historyMax <= 0) return;
        fed.addLast(f);
        fedTotal++;
        while (fed.size() > historyMax) fed.removeFirst();
    }

    /** How many records are kept. */
    public synchronized int historySize() {
        return fed.size();
    }

    /** The number of the oldest kept record (the first record of a run is 0). */
    public synchronized long firstSeq() {
        return fedTotal - fed.size();
    }

    /** The number of the newest record, or -1 before any. */
    public synchronized long lastSeq() {
        return fedTotal - 1;
    }

    /** When the oldest kept record happened, or null before any. */
    public synchronized Instant historyStartsAt() {
        return fed.isEmpty() ? null : OtlpJson.instant(fed.peekFirst().nanos());
    }

    private Map<String, Object> historyInfo() {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("firstSeq", firstSeq());
        h.put("lastSeq", lastSeq());
        h.put("from", historyStartsAt().toString());
        return h;
    }

    private void configureLike(RunState o) {
        if (baseThresholds != null) o.setThresholds(baseThresholds);
        o.setRules(processRules);
        o.setCentralRules(centralRules);
        o.setModels(models);
        o.setPrices(prices);
        o.setWindows(windows);
        o.setGraph(graph);
        o.setSecurityProfile(securityProfile);
        o.setLadders(ladders);
    }

    /**
     * The view as it was after record number {@code seq}: the kept records up to it are fed to a
     * scratch run set up like this one, by the very code that builds the live view, so the two
     * cannot differ. Empty before the kept history or after its end. What the server knows now
     * (rules, prices, windows) is applied to the past as well; a run whose earliest records were
     * dropped is marked {@code partial}, its totals missing what was dropped.
     */
    public synchronized java.util.Optional<Map<String, Object>> viewAt(long seq) {
        if (fed.isEmpty() || seq < firstSeq() || seq > lastSeq()) return java.util.Optional.empty();
        RunState scratch = new RunState(client, traceId, 0);
        configureLike(scratch);
        long at = firstSeq();
        long nanos = 0;
        for (Fed f : fed) {
            if (at++ > seq) break;
            if (f.log() != null) scratch.apply(f.instance(), f.log());
            else scratch.apply(f.span());
            nanos = f.nanos();
        }
        Instant asOf = OtlpJson.instant(nanos);
        Map<String, Object> v = scratch.view(asOf);
        v.put("live", false);
        v.put("asOf", asOf.toString());
        v.put("seq", seq);
        v.put("history", historyInfo());
        if (firstSeq() > 0) v.put("partial", true);
        return java.util.Optional.of(v);
    }

    /**
     * The first record at or after {@code nanos}: the point at which something that happened then
     * is already in the view.
     */
    private long seqAtOrAfter(long nanos) {
        long at = firstSeq();
        for (Fed f : fed) {
            if (f.nanos() >= nanos) return at;
            at++;
        }
        return lastSeq();
    }

    /**
     * The run's marks, oldest first and at most 300: its start and end, each incident opened and
     * closed, failures, compactions and changes of state.
     */
    public synchronized List<Map<String, Object>> timeline() {
        List<Map<String, Object>> marks = new ArrayList<>();
        long at = firstSeq();
        for (Fed f : fed) {
            long seq = at++;
            LogRec r = f.log();
            if (r == null) continue;
            String kind =
                    switch (r.eventName() == null ? "" : r.eventName()) {
                        case Semconv.EV_RUN_START -> "start";
                        case Semconv.EV_RUN_END -> "end";
                        case Semconv.EV_FAILURE -> "failure";
                        case Semconv.EV_COMPACTION -> "compaction";
                        case Semconv.EV_RUN_SUSPENDED, Semconv.EV_CONTROL -> "state";
                        default -> null;
                    };
            if (kind != null) marks.add(mark(seq, f.nanos(), kind, r.body(), null));
        }
        for (Map<String, Object> i : incidents.view()) {
            String title = String.valueOf(i.get("title"));
            marks.add(
                    mark(
                            seqAtOrAfter(
                                    OtlpJson.nanos(Instant.parse(String.valueOf(i.get("since"))))),
                            OtlpJson.nanos(Instant.parse(String.valueOf(i.get("since")))),
                            "incident-open",
                            title,
                            String.valueOf(i.get("severity"))));
            if (i.get("closedAt") != null) {
                long closed = OtlpJson.nanos(Instant.parse(String.valueOf(i.get("closedAt"))));
                marks.add(
                        mark(
                                seqAtOrAfter(closed),
                                closed,
                                "incident-close",
                                title,
                                String.valueOf(i.get("severity"))));
            }
        }
        marks.sort((a, b) -> Long.compare((Long) a.get("seq"), (Long) b.get("seq")));
        if (marks.size() > TIMELINE_MAX) {
            List<Map<String, Object>> keepFirst = new ArrayList<>();
            List<Map<String, Object>> rest = new ArrayList<>();
            for (Map<String, Object> m : marks) {
                String k = String.valueOf(m.get("kind"));
                if (k.equals("start") || k.equals("end") || k.startsWith("incident"))
                    keepFirst.add(m);
                else rest.add(m);
            }
            int room = Math.max(0, TIMELINE_MAX - keepFirst.size());
            if (rest.size() > room)
                rest =
                        new ArrayList<>(
                                rest.subList(rest.size() - room, rest.size())); // the newest ones
            keepFirst.addAll(rest);
            keepFirst.sort((a, b) -> Long.compare((Long) a.get("seq"), (Long) b.get("seq")));
            marks =
                    keepFirst.size() > TIMELINE_MAX
                            ? new ArrayList<>(keepFirst.subList(0, TIMELINE_MAX))
                            : keepFirst;
        }
        return marks;
    }

    static final int TIMELINE_MAX = 300;

    private static Map<String, Object> mark(
            long seq, long nanos, String kind, String label, String severity) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("seq", seq);
        m.put("at", OtlpJson.instant(nanos).toString());
        m.put("kind", kind);
        m.put("label", label == null ? "" : label);
        if (severity != null) m.put("severity", severity);
        return m;
    }

    // ------------------------------------------------------------------------------ reading

    /**
     * A copy of everything the console shows for this run, as plain maps and lists (ready for
     * JSON).
     */
    public Map<String, Object> view() {
        return view(Instant.now());
    }

    /**
     * As {@link #view()}, with {@code now} as the moment of looking: a run that has not ended has
     * been going until now, even while it sleeps.
     */
    public synchronized Map<String, Object> view(Instant now) {
        detectors.refreshPaused(OtlpJson.nanos(now));
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("client", client);
        v.put("traceId", traceId);
        v.put("runId", runId);
        v.put("workflow", workflow);
        if (!evaluated) v.put("evaluated", false);
        v.put("status", status.name().toLowerCase(java.util.Locale.ROOT));
        v.put("live", true);
        if (!fed.isEmpty()) v.put("history", historyInfo());
        if (startedNanos > 0) v.put("startedAt", OtlpJson.instant(startedNanos).toString());
        if (endedNanos > 0) v.put("endedAt", OtlpJson.instant(endedNanos).toString());
        if (lastEventNanos > 0) v.put("lastEventAt", OtlpJson.instant(lastEventNanos).toString());
        long until = endedNanos > 0 ? endedNanos : Math.max(lastEventNanos, OtlpJson.nanos(now));
        v.put(
                "elapsedMillis",
                startedNanos > 0 && until >= startedNanos
                        ? (until - startedNanos) / 1_000_000L
                        : 0L);

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("tokens", tokens);
        totals.put("calls", calls);
        totals.put("cost", cost.toPlainString());
        v.put("totals", totals);

        if (status == Status.SLEEPING && sleepWakeAt != null) {
            v.put("sleeping", Map.of("wakeAt", sleepWakeAt));
        }
        if (suspendReason != null && status != Status.RUNNING) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("reason", suspendReason);
            if (resumeAt != null) s.put("resumeAt", resumeAt);
            v.put("suspended", s);
        }

        List<Map<String, Object>> agentList = new ArrayList<>();
        Set<String> names = new java.util.LinkedHashSet<>(agents.keySet());
        for (Open o : open.values()) if (o.agent() != null) names.add(o.agent());
        names.addAll(contexts.keySet());
        for (String name : names) {
            Agent a = agents.getOrDefault(name, new Agent());
            List<String> activeTools = new ArrayList<>();
            String currentStep = null;
            boolean running = false;
            for (Open o : open.values()) {
                if (!name.equals(o.agent())) continue;
                if (Semconv.KIND_AGENT.equals(o.kind())) {
                    running = true;
                    currentStep = o.step();
                } else if (Semconv.KIND_TOOL.equals(o.kind()) && o.tool() != null) {
                    activeTools.add(o.tool());
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("status", running ? "running" : a.steps > 0 ? "done" : "idle");
            if (currentStep != null) m.put("currentStep", currentStep);
            m.put("tokens", a.tokens);
            m.put("calls", a.calls);
            m.put("cost", a.cost.toPlainString());
            m.put("activeTools", activeTools);
            ContextStat cs = contexts.get(name);
            if (cs != null) m.put("context", contextView(name, cs));
            agentList.add(m);
        }
        v.put("agents", agentList);

        List<Map<String, Object>> toolList = new ArrayList<>();
        Set<String> toolNames = new java.util.LinkedHashSet<>(tools.keySet());
        for (Open o : open.values())
            if (Semconv.KIND_TOOL.equals(o.kind()) && o.tool() != null) toolNames.add(o.tool());
        for (String name : toolNames) {
            Tool t = tools.getOrDefault(name, new Tool());
            long inFlight =
                    open.values().stream()
                            .filter(
                                    o ->
                                            Semconv.KIND_TOOL.equals(o.kind())
                                                    && name.equals(o.tool()))
                            .count();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("calls", t.calls);
            m.put("errors", t.errors);
            m.put("inFlight", inFlight);
            m.put("avgMillis", t.calls == 0 ? 0L : t.totalNanos / t.calls / 1_000_000L);
            m.put("successes", t.successes);
            long ran =
                    t.successes
                            + t.errors; // a call the runtime never ran says nothing about whether
            // the tool works
            if (ran > 0) m.put("successRate", t.successes / (double) ran);
            m.put("softFailures", t.softFailures);
            m.put("failures", new LinkedHashMap<>(t.failures));
            m.put("p50Ms", t.latency.p50());
            m.put("p95Ms", t.latency.p95());
            if (t.tally != null) {
                ToolSummary sum = t.tally.snapshot(detectors.thresholdsFor(null));
                m.put("health", sum.toHealthMap());
                recentAndHistogram(m, sum);
            }
            toolList.add(m);
        }
        v.put("tools", toolList);
        v.put(
                "security",
                security.view(securityProfile == null ? List.of() : securityProfile.get()));
        List<Map<String, Object>> taskList = new ArrayList<>();
        tasks.forEach(
                (name, t) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", name);
                    m.put("calls", t.calls);
                    m.put("errors", t.errors);
                    m.put("successes", t.successes);
                    if (t.calls > 0) m.put("successRate", t.successes / (double) t.calls);
                    m.put("avgMillis", t.calls == 0 ? 0L : t.totalNanos / t.calls / 1_000_000L);
                    m.put("failures", new LinkedHashMap<>(t.failures));
                    m.put("p50Ms", t.latency.p50());
                    m.put("p95Ms", t.latency.p95());
                    ToolSummary sum = t.tally.snapshot(detectors.thresholdsFor(null));
                    m.put("health", sum.toHealthMap());
                    recentAndHistogram(m, sum);
                    taskList.add(m);
                });
        v.put("tasks", taskList);
        List<Map<String, Object>> modelList = new ArrayList<>();
        modelStats.forEach(
                (name, ms) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", name);
                    m.put("calls", ms.calls);
                    m.put("failures", new LinkedHashMap<>(ms.failures));
                    m.put("promptTokens", ms.prompt);
                    m.put("completionTokens", ms.completion);
                    m.put("retries", ms.retries);
                    m.put("failovers", ms.failovers);
                    m.put("truncated", ms.truncated);
                    m.put("waitedMs", ms.waited);
                    m.put("searches", ms.searches);
                    m.put("citations", ms.citations);
                    m.put("p50Ms", ms.latency.p50());
                    m.put("p95Ms", ms.latency.p95());
                    if (ms.batch != null) m.put("batch", ms.batch);
                    if (ms.standardRate) m.put("priceNote", PriceBook.STANDARD_RATE_NOTE);
                    modelList.add(m);
                });
        v.put("models", modelList);

        List<Map<String, Object>> steps = new ArrayList<>();
        for (Open o : open.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("span", o.spanId());
            m.put("name", o.name());
            m.put("kind", o.kind());
            if (o.agent() != null) m.put("agent", o.agent());
            if (o.step() != null) m.put("step", o.step());
            m.put("since", OtlpJson.instant(o.startNanos()).toString());
            steps.add(m);
        }
        v.put("openSteps", steps);
        List<Map<String, Object>> rungs = List.of();
        if (ladders != null) {
            try {
                rungs = ladders.get();
            } catch (RuntimeException e) {
                rungs = List.of(); // a store that cannot be read must not take the page down
            }
        }
        v.put("ladders", rungs);
        Map<String, Object> stepStates = new LinkedHashMap<>();
        this.steps.forEach((k, st) -> stepStates.put(k, Map.of("state", st[0], "runs", st[1])));
        v.put("steps", stepStates);
        List<Map<String, Object>> series = new ArrayList<>();
        for (Object[] p : spend) series.add(Map.of("t", p[0], "tokens", p[1], "cost", p[2]));
        v.put("spend", series);

        v.put("gaps", gaps);
        v.put("incidents", incidents.view());
        Map<String, Object> ctl = new LinkedHashMap<>();
        ctl.put("held", heldByOperator);
        if (controlPending != null) ctl.put("pending", controlPending);
        if (controlBy != null && (controlPending != null || heldByOperator))
            ctl.put("by", controlBy);
        v.put("control", ctl);
        v.put("duplicates", duplicates);
        v.put("recent", new ArrayList<>(recent));
        return v;
    }

    private static final java.util.Set<String> SECURITY_KINDS =
            java.util.Set.of("TRIFECTA", "INJECTION", "ACCESS");

    /** Open security incidents (trifecta, injection, access), as the incident view shows them. */
    private List<Map<String, Object>> openSecurityIncidents() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> i : incidents.view())
            if ("open".equals(i.get("state"))
                    && SECURITY_KINDS.contains(String.valueOf(i.get("kind")))) out.add(i);
        return out;
    }

    /** How many security incidents are open now: what a tab shows. */
    public synchronized int openSecurityCount() {
        return openSecurityIncidents().size();
    }

    /**
     * The open security incidents of this run, each with the run it belongs to. For a server's
     * security page.
     */
    public synchronized List<Map<String, Object>> securityIncidents() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> i : openSecurityIncidents()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("client", client);
            m.put("traceId", traceId);
            m.put("runId", runId);
            m.putAll(i);
            out.add(m);
        }
        return out;
    }

    /**
     * The agents of this run whose security verdict matters (exercised, accepted or armed), each
     * with the run it belongs to.
     */
    public synchronized List<Map<String, Object>> securityAgents() {
        List<Map<String, Object>> out = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> all =
                (List<Map<String, Object>>)
                        security.view(securityProfile == null ? List.of() : securityProfile.get())
                                .get("agents");
        for (Map<String, Object> a : all) {
            String verdict = String.valueOf(a.get("verdict"));
            if (!verdict.equals("exercised")
                    && !verdict.equals("accepted")
                    && !verdict.equals("armed")) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("client", client);
            m.put("traceId", traceId);
            m.put("runId", runId);
            m.put("workflow", workflow);
            m.put("agent", a.get("agent"));
            m.put("verdict", verdict);
            if (a.get("acceptedReason") != null) m.put("acceptedReason", a.get("acceptedReason"));
            m.put("assumed", a.get("assumed"));
            out.add(m);
        }
        return out;
    }

    /** The security counts of this run, for a server to add up across runs. */
    public synchronized Map<String, Long> securityCounts() {
        return security.counts();
    }

    /**
     * Every tool this run has seen, with its health (see {@link ToolSummary}); for a server to
     * merge across runs.
     */
    public synchronized List<ToolSummary> toolSummaries() {
        List<ToolSummary> out = new ArrayList<>();
        Thresholds t = detectors.thresholdsFor(null);
        for (Tool tool : tools.values()) if (tool.tally != null) out.add(tool.tally.snapshot(t));
        for (Tool task : tasks.values()) if (task.tally != null) out.add(task.tally.snapshot(t));
        return out;
    }

    /**
     * The last ten outcomes of a tool or task (an empty string is a success, anything else the
     * failure's category) and its latency histogram with the bounds of its buckets.
     */
    private static void recentAndHistogram(Map<String, Object> row, ToolSummary sum) {
        row.put("recent", new ArrayList<>(sum.recent()));
        row.put("histogram", new ArrayList<>(sum.histogram()));
        List<Long> bounds = new ArrayList<>();
        for (long b : ToolSummary.BOUNDS) bounds.add(b);
        row.put("histogramBounds", bounds);
    }

    private Map<String, Object> contextView(String agent, ContextStat c) {
        Window w = windowOf(agent, c);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("used", c.used);
        if (w.window() != null) m.put("window", w.window());
        if (w.usable() != null) m.put("usable", w.usable());
        if (w.fraction() != null) m.put("fraction", w.fraction());
        if (w.source() != null) m.put("windowSource", w.source());
        Thresholds in = detectors.thresholdsFor(agent);
        m.put("warnAt", in.contextWarn()); // where this agent's "nearly full" incident starts, and
        // where it becomes high
        m.put("highAt", in.contextHigh());
        if (c.source != null) m.put("source", c.source);
        m.put("compactions", c.compactions);
        m.put("attempts", c.compactionAttempts);
        if (c.last != null) m.put("lastCompaction", new LinkedHashMap<>(c.last));
        if (!c.series.isEmpty()) m.put("series", new ArrayList<>(c.series));
        List<Map<String, Object>> pts = new ArrayList<>();
        for (Object[] p : c.points) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("n", p[0]);
            pm.put("used", p[1]);
            Double reported = (Double) p[2];
            if (reported != null) pm.put("fraction", reported);
            else if (w.source() != null && w.usable() != null)
                pm.put("fraction", ((Number) p[1]).longValue() / (double) w.usable());
            pts.add(pm);
        }
        m.put("points", pts);
        List<Map<String, Object>> evs = new ArrayList<>();
        for (Map<String, Object> e : c.events) evs.add(new LinkedHashMap<>(e));
        m.put("events", evs);
        return m;
    }

    /** A short view for a list of runs: who, what, how it is going, and the totals. */
    public synchronized Map<String, Object> summary() {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("client", client);
        v.put("traceId", traceId);
        v.put("runId", runId);
        if (parentRunId != null) v.put("parent", parentRunId);
        v.put("workflow", workflow);
        v.put("status", status.name().toLowerCase(java.util.Locale.ROOT));
        if (startedNanos > 0) v.put("startedAt", OtlpJson.instant(startedNanos).toString());
        if (lastEventNanos > 0) v.put("lastEventAt", OtlpJson.instant(lastEventNanos).toString());
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("tokens", tokens);
        totals.put("calls", calls);
        totals.put("cost", cost.toPlainString());
        v.put("totals", totals);
        if (!progress.isEmpty()) v.put("progress", new LinkedHashMap<>(progress));
        v.put(
                "runningAgents",
                open.values().stream().filter(o -> Semconv.KIND_AGENT.equals(o.kind())).count());
        v.put("incidents", incidents.openCount());
        v.put("security", openSecurityIncidents().size());
        contexts.entrySet().stream()
                .map(e -> windowOf(e.getKey(), e.getValue()).fraction())
                .filter(java.util.Objects::nonNull)
                .max(Double::compare)
                .ifPresent(f -> v.put("contextFraction", f));
        if (incidents.worst() != null) v.put("worstIncident", incidents.worst());
        return v;
    }

    /** The instant of the last record applied, or null before any. */
    public synchronized Instant lastEventAt() {
        return lastEventNanos == 0 ? null : OtlpJson.instant(lastEventNanos);
    }

    private static long number(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    private static BigDecimal decimal(Object o) {
        if (o == null) return BigDecimal.ZERO;
        try {
            return new BigDecimal(String.valueOf(o));
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }
}
