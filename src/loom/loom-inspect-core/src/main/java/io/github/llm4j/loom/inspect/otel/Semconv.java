package io.github.llm4j.loom.inspect.otel;

/**
 * Every attribute and event name loom-inspect puts on the wire, in one place. The {@code gen_ai.*}
 * names come from OpenTelemetry's GenAI semantic conventions, which are still in development: when
 * they change, this is the one file that does. Everything Loom-specific is under {@code loom.*}.
 */
public final class Semconv {

    private Semconv() {}

    // ---- OpenTelemetry resource and general ----
    public static final String SERVICE_NAME = "service.name";
    public static final String SERVICE_INSTANCE_ID = "service.instance.id";
    public static final String SERVICE_VERSION = "service.version";
    public static final String HOST_NAME = "host.name";
    public static final String PROCESS_PID = "process.pid";
    public static final String TELEMETRY_SDK_NAME = "telemetry.sdk.name";
    public static final String EVENT_NAME = "event.name";
    public static final String ERROR_TYPE = "error.type";

    // ---- OpenTelemetry GenAI conventions (development) ----
    public static final String GEN_AI_OPERATION_NAME = "gen_ai.operation.name";
    public static final String GEN_AI_AGENT_NAME = "gen_ai.agent.name";
    public static final String GEN_AI_TOOL_NAME = "gen_ai.tool.name";
    public static final String GEN_AI_REQUEST_MODEL = "gen_ai.request.model";
    public static final String GEN_AI_USAGE_INPUT_TOKENS = "gen_ai.usage.input_tokens";
    public static final String GEN_AI_USAGE_OUTPUT_TOKENS = "gen_ai.usage.output_tokens";
    public static final String OP_INVOKE_AGENT = "invoke_agent";
    public static final String OP_EXECUTE_TOOL = "execute_tool";

    // ---- Loom attributes ----
    public static final String LOOM_RUN_ID = "loom.run.id";
    public static final String LOOM_WORKFLOW = "loom.workflow";

    /** The run that started this one with {@code start}: set on the start record of a child run. */
    public static final String LOOM_PARENT_RUN_ID = "loom.run.parent";
    public static final String LOOM_STEP = "loom.step";
    public static final String LOOM_SEQ = "loom.seq";
    public static final String LOOM_SPAN_KIND = "loom.span.kind";
    public static final String LOOM_RESUMED = "loom.run.resumed";
    /** True on a run that other agents started through an {@code expose} block. */
    public static final String LOOM_SERVED = "loom.run.served";

    /** Present and false on a run start when nothing measures the script's agents. */
    public static final String LOOM_EVALUATED = "loom.run.evaluated";
    public static final String LOOM_RUN_STATUS = "loom.run.status";
    public static final String LOOM_SUSPEND_REASON = "loom.suspend.reason";
    public static final String LOOM_RESUME_AT = "loom.resume_at";
    public static final String LOOM_SLEEP_WAKE_AT = "loom.sleep.wake_at";

    /** The name of the remote agent a span is a call to. */
    public static final String LOOM_REMOTE = "loom.remote.name";

    /** The remote agent's task id, once it has made one. */
    public static final String LOOM_REMOTE_TASK = "loom.remote.task_id";
    public static final String LOOM_USAGE_TOTAL_TOKENS = "loom.usage.total_tokens";
    public static final String LOOM_USAGE_CALLS = "loom.usage.calls";
    public static final String LOOM_COST_USD = "loom.cost.usd";
    public static final String LOOM_TASK = "loom.task";
    public static final String LOOM_TASK_OUTCOME = "loom.task.outcome";
    public static final String LOOM_TASK_ATTEMPTS = "loom.task.attempts";

    /**
     * A task or delegate failed: its kind, name, failure category, attempts, and whether {@code
     * on_failure} took over.
     */
    public static final String EV_FAILURE = "loom.failure";

    public static final String LOOM_FAILURE_KIND = "loom.failure.kind";
    public static final String LOOM_FAILURE_NAME = "loom.failure.name";
    public static final String LOOM_FAILURE_CATEGORY = "loom.failure.category";
    public static final String LOOM_FAILURE_ATTEMPTS = "loom.failure.attempts";
    public static final String LOOM_FAILURE_HANDLED = "loom.failure.handled";
    public static final String LOOM_FAILURE_ERROR = "loom.failure.error";

    /** On the run's end: the task or delegate that broke the run. */
    public static final String LOOM_RUN_FAILED_KIND = "loom.run.failed_kind";

    public static final String LOOM_RUN_FAILED_NAME = "loom.run.failed_name";
    public static final String LOOM_RUN_FAILED_STEP = "loom.run.failed_step";
    public static final String LOOM_RUN_FAILED_CATEGORY = "loom.run.failed_category";
    public static final String LOOM_TEXT = "loom.text";

    /**
     * A tool call that got no result: the runtime blocked it as an exact repeat of an earlier one.
     */
    public static final String LOOM_TOOL_NO_RESULT = "loom.tool.no_result";

    /**
     * Short hash of a tool call (tool and input), computed in the process so a loop can be seen
     * even when no text leaves it.
     */
    public static final String LOOM_ACTION_HASH = "loom.action.hash";

    /** Short hash of an agent's answer, for the same reason. */
    public static final String LOOM_OUTPUT_HASH = "loom.output.hash";

    /**
     * How many distinct figures an answer states, and how many of them appear in nothing the step
     * was given or fetched.
     */
    public static final String LOOM_GROUNDING_FIGURES = "loom.grounding.figures";

    public static final String LOOM_GROUNDING_UNGROUNDED = "loom.grounding.ungrounded";

    /**
     * A few of the ungrounded figures, for the evidence line. Absent at the metadata detail level.
     */
    public static final String LOOM_GROUNDING_EXAMPLES = "loom.grounding.examples";

    // ---- Model calls, tool outcomes, context and compaction (Phase 4) ----
    public static final String OP_CHAT = "chat";

    /** A model call made by an {@code extract} step: it belongs to no agent's step. */
    public static final String OP_EXTRACT = "extract";
    public static final String GEN_AI_RESPONSE_MODEL = "gen_ai.response.model";
    public static final String GEN_AI_RESPONSE_FINISH_REASONS = "gen_ai.response.finish_reasons";
    public static final String LOOM_MODEL_ATTEMPTS = "loom.model.attempts";
    public static final String LOOM_MODEL_WAITED_MS = "loom.model.waited_ms";
    public static final String LOOM_MODEL_FAILOVERS = "loom.model.failovers";
    public static final String LOOM_MODEL_TRUNCATED = "loom.model.truncated";

    /** Web searches the provider ran for the call (a count; the queries never travel). */
    public static final String LOOM_MODEL_SEARCHES = "loom.model.searches";

    /** Sources the answer cited (a count; never the addresses or the text). */
    public static final String LOOM_MODEL_CITATIONS = "loom.model.citations";

    public static final String LOOM_MODEL_DURATION_MS = "loom.model.duration_ms";

    /**
     * How a call was batched: {@code native} (the provider's batch API, at its batch price) or
     * {@code concurrent} (ordinary calls made for a batch, its fallback). Absent on an ordinary call. A batched
     * call's duration is a queue wait of up to a day, so it is kept out of latency (phase 38, R15).
     */
    public static final String LLM4J_BATCH_MODE = "llm4j.batch.mode";

    /** The provider's id of the batch a call belongs to (comma-separated for a split batch). */
    public static final String LLM4J_BATCH_ID = "llm4j.batch.id";

    /** The value of {@link #LLM4J_BATCH_MODE} for a call run on the provider's batch API. */
    public static final String BATCH_NATIVE = "native";
    public static final String LOOM_TOOL_OUTCOME = "loom.tool.outcome";

    /**
     * The legs of the lethal trifecta a tool touches (a sorted list of outward, private, untrusted;
     * empty for none) and whether that is known or assumed.
     */
    /**
     * What the injection scan found in an untrusted tool's result: the sorted group names
     * (override, role, exfil, reveal, hidden) and how many matches; never the text.
     */
    public static final String LOOM_INJECTION_PATTERNS = "loom.injection.patterns";

    public static final String LOOM_INJECTION_COUNT = "loom.injection.count";
    public static final String LOOM_TOOL_REACH = "loom.tool.reach";
    public static final String LOOM_TOOL_REACH_KNOWN = "loom.tool.reach_known";
    public static final String LOOM_TOOL_SOFT_FAILURE = "loom.tool.soft_failure";
    public static final String LOOM_TOOL_RESULT_CHARS = "loom.tool.result_chars";
    public static final String LOOM_TOOL_APPROVAL_MS = "loom.tool.approval_ms";
    public static final String LOOM_TOOL_DURATION_MS = "loom.tool.duration_ms";
    public static final String LOOM_CONTEXT_USED = "loom.context.used";
    public static final String LOOM_CONTEXT_WINDOW = "loom.context.window";
    public static final String LOOM_CONTEXT_USABLE = "loom.context.usable";
    public static final String LOOM_CONTEXT_FRACTION = "loom.context.fraction";
    public static final String LOOM_CONTEXT_SOURCE = "loom.context.source";
    public static final String LOOM_COMPACTION_STRATEGY = "loom.compaction.strategy";
    public static final String LOOM_COMPACTION_OUTCOME = "loom.compaction.outcome";
    public static final String LOOM_COMPACTION_REASON = "loom.compaction.reason";
    public static final String LOOM_COMPACTION_BEFORE = "loom.compaction.before";
    public static final String LOOM_COMPACTION_AFTER = "loom.compaction.after";
    public static final String LOOM_COMPACTION_MESSAGES_BEFORE = "loom.compaction.messages_before";
    public static final String LOOM_COMPACTION_MESSAGES_AFTER = "loom.compaction.messages_after";
    public static final String LOOM_COMPACTION_SUMMARY_TOKENS = "loom.compaction.summary_tokens";
    public static final String LOOM_COMPACTION_SUMMARY_COST = "loom.compaction.summary_cost";
    public static final String LOOM_RUN_MODEL_CALLS = "loom.run.model_calls";
    public static final String LOOM_RUN_TOOL_CALLS = "loom.run.tool_calls";
    public static final String LOOM_RUN_TOOL_FAILURES = "loom.run.tool_failures";
    public static final String LOOM_RUN_RETRIES = "loom.run.retries";
    public static final String LOOM_RUN_FAILOVERS = "loom.run.failovers";
    public static final String LOOM_RUN_COMPACTIONS = "loom.run.compactions";
    public static final String LOOM_RUN_SEARCHES = "loom.run.searches";

    // ---- Values of loom.span.kind ----
    public static final String KIND_WORKFLOW = "workflow";
    public static final String KIND_AGENT = "agent";
    public static final String KIND_TOOL = "tool";
    public static final String KIND_TASK = "task";
    public static final String KIND_SLEEP = "sleep";

    /** A call to a remote agent that someone else runs (docs/specs/32-a2a-integration). */
    public static final String KIND_REMOTE = "remote";
    public static final String KIND_MODEL = "model";

    // ---- Log record event names ----
    public static final String EV_RUN_START = "loom.run.start";
    public static final String EV_RUN_END = "loom.run.end";
    public static final String EV_RUN_SUSPENDED = "loom.run.suspended";
    public static final String EV_SPAN_START = "loom.span.start";
    public static final String EV_THOUGHT = "loom.thought";
    public static final String EV_OBSERVATION = "loom.observation";
    public static final String EV_BUDGET = "loom.budget";

    /**
     * A workflow variable read at the boundary between two loop rounds, for the no_progress rule.
     */
    /** An observer's control on the run (pause, resume, suspend, stop) and what became of it. */
    public static final String EV_CONTROL = "loom.control";

    public static final String LOOM_CONTROL_ACTION = "loom.control.action";
    public static final String LOOM_CONTROL_STATE = "loom.control.state";
    public static final String LOOM_CONTROL_BY = "loom.control.by";
    public static final String EV_INSPECT_SAMPLE = "loom.inspect.sample";
    public static final String LOOM_INSPECT_AGENT = "loom.inspect.agent";
    public static final String LOOM_INSPECT_VAR = "loom.inspect.variable";
    public static final String LOOM_INSPECT_LOOP = "loom.inspect.loop";
    public static final String LOOM_INSPECT_HASH = "loom.inspect.hash";
    public static final String EV_NOTE = "loom.note";

    /** A signal sent or read between a parent and a child (phase 34, additive): {@code loom.data.op} is sent or read. */
    public static final String EV_SIGNAL = "loom.signal";

    /** A workflow's declared progress report (phase 34, additive): each field is {@code loom.data.f.<name>}. */
    public static final String EV_PROGRESS = "loom.progress";

    /**
     * A {@code for each … max N} found more items than its bound before any item started. Carries
     * {@code loom.data.count}, {@code max}, {@code list}, {@code producer} and {@code
     * producerLine}; never an item.
     */
    public static final String EV_FANOUT_EXCEEDED = "loom.fanout_exceeded";
    public static final String EV_CONTEXT = "loom.context";
    public static final String EV_COMPACTION = "loom.compaction";

    /**
     * A guard acted: {@code loom.data.event} says which (pii_masked, pii_blocked, pii_detected,
     * bias_detected, bias_blocked).
     */
    public static final String EV_GUARD = "loom.guard";

    /**
     * Prefix for any other Loom trace event: {@code loom.approval}, {@code loom.rewind}, {@code
     * loom.guard}, …
     */
    public static final String EV_PREFIX = "loom.";

    // ---- Run statuses (values of loom.run.status) ----
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_SUSPENDED = "suspended";
    public static final String STATUS_STOPPED = "stopped";
    public static final String STATUS_BUDGET = "budget";

    /**
     * The workflow's own {@code halt} ended the run: shown as stopped, with the reason in the run's
     * trace.
     */
    public static final String STATUS_HALTED = "halted";

    public static final String STATUS_FAILED = "failed";
}
