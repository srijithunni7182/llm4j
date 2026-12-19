package io.github.llm4j.loom.execution;

import java.time.Instant;
import java.util.Map;

/**
 * Something that happened during a run, as it happens: a delegate starting or ending, an agent's
 * thought, tool call or observation, spend, an approval, memory recall, a guard finding, a pause.
 *
 * @param type one of the constants below
 * @param agent the agent involved, or null
 * @param step the step id ({@code main/s0/f1}), or "" outside a step
 * @param text a human-readable summary
 * @param data details (never secrets)
 */
public record TraceEvent(
        String type, String agent, String step, String text, Map<String, Object> data, Instant at) {

    /**
     * A top-level run (or a resumed one) begins: {@code data} has {@code workflow}, {@code run}
     * (the run id, when there is one) and {@code resumed}.
     */
    public static final String RUN_START = "run_start";

    /**
     * A top-level run leaves {@code executeWorkflow}: {@code data.status} is completed, suspended,
     * stopped, budget or failed; {@code model_calls}, {@code tool_calls}, {@code tool_failures},
     * {@code retries}, {@code failovers} and {@code compactions} are the run's totals so far.
     */
    public static final String RUN_END = "run_end";

    public static final String DELEGATE_START = "delegate_start";
    public static final String DELEGATE_END = "delegate_end";
    public static final String DELEGATE_REPLAYED = "delegate_replayed";
    public static final String THOUGHT = "thought";
    public static final String ACTION = "action";
    public static final String OBSERVATION = "observation";
    public static final String BUDGET = "budget";
    public static final String APPROVAL = "approval";
    public static final String MEMORY = "memory";
    public static final String GUARD = "guard";
    public static final String VOICE = "voice";
    public static final String SUSPENDED = "suspended";

    /**
     * An observer's control on the run: {@code data.action} is pause, resume, suspend or stop;
     * {@code data.state} is requested, held, resumed, applied or cancelled; {@code data.by} says
     * who.
     */
    public static final String CONTROL = "control";

    /**
     * A {@code sleep} step: {@code data.state} is "start" (with {@code wakeAt} and {@code millis})
     * or "end".
     */
    public static final String SLEEP = "sleep";

    /**
     * Something happened in a step that calls a remote agent: {@code data.kind} is {@code send},
     * {@code state} (the task changed), {@code found} (an earlier send was found after a crash),
     * {@code cancel}, {@code done} or {@code failed}; with {@code remote}, {@code message_id},
     * {@code context_id}, {@code task_id} and {@code task_state} where they apply. The text of the
     * remote agent is never put here unshortened: it is untrusted.
     */
    public static final String REMOTE = "remote";

    /**
     * A question, request for authorization or file from outside reached a channel, or a workflow
     * asked one: {@code data.kind} is {@code question}, {@code authorization}, {@code file}, {@code
     * ask} or {@code reply}, with {@code channel}, {@code direction}, {@code digest} (never the
     * text) and the {@code key} that makes it idempotent.
     */
    public static final String EXCHANGE = "exchange";

    public static final String TOOL = "tool";
    public static final String CHECKPOINT = "checkpoint";
    public static final String REWIND = "rewind";

    /**
     * Someone steered, paused, resumed, wrapped up or cancelled a running agent (data: action,
     * step, origin, reason).
     */
    public static final String INTERVENTION = "intervention";

    /**
     * A step whose agent was stopped, and what the run decided to do about it (data: reason, phase,
     * outcome, changed, why).
     */
    public static final String STEP_STOPPED = "step_stopped";

    public static final String DECISION = "decision";

    /** A {@code note} step: a message the workflow wants shown (a result, a status). */
    public static final String NOTE = "note";

    /**
     * An agent's context use after a model call: {@code data} has {@code used} (tokens), {@code
     * source} (REPORTED or ESTIMATED) and, when the model's window is known, {@code window}, {@code
     * usable} and {@code fraction}.
     */
    public static final String CONTEXT = "context";

    /**
     * A compaction was tried: {@code data} has {@code strategy}, {@code outcome}, {@code reason},
     * {@code before} and {@code after} (tokens), {@code messages_before} and {@code
     * messages_after}, and, when a model wrote notes, {@code summary_tokens} and {@code
     * summary_cost}. Numbers and names only.
     */
    public static final String COMPACTION = "compaction";

    /**
     * One model call: {@code model}, {@code duration_ms}, {@code waited_ms}, {@code attempts},
     * {@code failovers}, token counts, {@code finish_reason}, {@code truncated}, {@code outcome}
     * and, for a failure, {@code category} and {@code error_type}.
     */
    public static final String MODEL_CALL = "model_call";

    /** A message sent or read between a parent and a child (phase 34): {@code op}, {@code peer} (the run on the other side), {@code name}, {@code sticky}. Never the text. */
    public static final String SIGNAL = "signal";

    /** A workflow's declared progress report (phase 34): each field under {@code f.<name>}. */
    public static final String PROGRESS = "progress";

    /**
     * One tool call: {@code tool}, {@code outcome}, {@code duration_ms}, {@code approval_ms},
     * {@code result_chars}, {@code soft_failure}, {@code reach} (the legs of the lethal trifecta
     * the tool touches: a sorted list of {@code outward}, {@code private}, {@code untrusted}; empty
     * for none), {@code reach_known} (false when the reach is assumed) and, for a failure, {@code
     * category}.
     */
    public static final String TOOL_CALL = "tool_call";

    /**
     * A task or delegate failed: {@code kind} (task or delegate), {@code name}, {@code step},
     * {@code category}, {@code error_type}, {@code attempts}, {@code handled} (true when its {@code
     * on_failure} took over; false when the run fails) and {@code error}.
     */
    public static final String FAILURE = "failure";

    /**
     * An agent's answer did not match its {@code output_schema}: {@code data} has {@code attempt}
     * and {@code problems}. The step is retried with a correction.
     */
    public static final String SCHEMA_VIOLATION = "schema_violation";

    /** A script's {@code halt} ended the run: {@code text} and {@code data.reason} say why. */
    public static final String HALT = "halt";

    /**
     * One {@code intentclassify} step: {@code classifier}, {@code step}, {@code backend}, {@code
     * model}, {@code requested_model}, {@code calibrated}, {@code samples}, {@code questions},
     * {@code input_tokens}, {@code output_tokens}, {@code duration_ms}, {@code attempts}, {@code
     * outcome} (ok, unsure, asked or replayed), {@code labels} (the answer to each question),
     * {@code confidence} (the lowest among the choose questions), {@code escalated}. Never the
     * state or a rationale.
     */
    public static final String CLASSIFY = "classify";

    /**
     * An {@code extract} step begins: {@code extractor}, {@code step}, {@code model}. Never an input.
     */
    public static final String EXTRACT_START = "extract_start";

    /**
     * An extractor's provider refused the response schema, so the call was made again without it.
     * Its data names the extractor and the model, never the schema's contents.
     */
    public static final String STRUCTURED_FALLBACK = "structured_fallback";

    /**
     * An {@code extract} step finished: {@code extractor}, {@code step}, {@code model}, {@code
     * attempts}, {@code duration_ms}, {@code input_tokens}, {@code output_tokens}, {@code present}
     * and {@code missing} (the <em>names</em> of the fields found and the optional ones absent).
     * Never an input or a value.
     */
    public static final String EXTRACT_END = "extract_end";

    /**
     * A {@code batch for each} sent its batch (docs/specs/38-batch-requests, R22): {@code step},
     * {@code list}, {@code items}, {@code mode} (native or concurrent) and {@code provider}. Never
     * an item.
     */
    public static final String BATCH_SUBMITTED = "batch_submitted";

    /**
     * How far a {@code batch for each}'s batch has got, each time it is polled: {@code step},
     * {@code list}, {@code mode}, {@code items}, {@code succeeded}, {@code failed}, {@code expired}
     * and {@code cancelled}.
     */
    public static final String BATCH_PROGRESS = "batch_progress";

    /** A {@code batch for each}'s batch ended: the same data as {@link #BATCH_PROGRESS}. */
    public static final String BATCH_ENDED = "batch_ended";

    /** A resumed run reused the recorded answer of an {@code extract} step. */
    public static final String EXTRACT_REPLAYED = "extract_replayed";

    /**
     * A {@code for each … max N} found more items than its bound, before any item started: {@code
     * count}, {@code max}, {@code list} (the path), {@code producer} (the agent or extractor that
     * wrote the list, when one did) and {@code producerLine}. Never an item.
     */
    public static final String FANOUT_EXCEEDED = "fanout_exceeded";

    /**
     * A {@code check … against} step finished (docs/specs/26-policy-boundary, R14): {@code step},
     * {@code evaluator}, {@code model}, {@code policies} (name, version and hash of each), {@code
     * violated} (rule ids), {@code unsure} (rule ids), {@code action} ({@code none}, {@code
     * rewritten}, {@code replaced}, {@code asked}, {@code failed}), {@code attempts}, {@code
     * duration_ms} and the tokens. Never the checked text and never a reason.
     */
    public static final String POLICY_CHECK = "policy_check";

    /**
     * The runtime refused to let a model-written value that no policy had checked leave the
     * workflow (docs/specs/26-policy-boundary, R8): {@code sink}, {@code variable} (the name, never
     * the value), {@code policies} (the ones it has not passed) and {@code step}.
     */
    public static final String SINK_BLOCKED = "sink_blocked";

    /**
     * The automatic check refused an agent's call to a tool that changes things (docs/specs/26,
     * R8): {@code agent}, {@code tool}, {@code rules} (ids) and {@code refusals} (so far in this
     * step). Never the arguments.
     */
    public static final String TOOL_REFUSED_BY_POLICY = "tool_refused_by_policy";

    /**
     * A model chose a delegate target outside the step's allow-list (docs/specs/27, R11): {@code
     * step}, {@code target} (the expression, never the value chosen) and {@code allowed}.
     */
    public static final String ROUTE_REFUSED = "route_refused";

    public static final String TASK_START = "task_start";
    public static final String TASK_END = "task_end";
    public static final String TASK_REPLAYED = "task_replayed";
}
