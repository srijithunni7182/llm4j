package io.github.llm4j.loom.execution;

import io.github.llm4j.agent.ReActAgent;
import io.github.llm4j.audit.AuditEvent;
import io.github.llm4j.loom.ast.AgentDef;
import io.github.llm4j.loom.ast.DelegateStmt;
import io.github.llm4j.loom.ast.Statement;
import io.github.llm4j.loom.memory.MemoryEngine;
import io.github.llm4j.loom.runtime.RateLimitFailure;
import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.loom.runtime.RunSuspended;
import io.github.llm4j.loom.runtime.VariableContext;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Runs one {@code delegate} step: replays it from the journal on a resume, assembles what the agent
 * is told (memory, knowledge, guards, schema), runs it with retries, backoff, a timeout, budgets
 * and rate limits, and records the result or hands a failure to {@code on_failure}. {@link
 * HarnessExecutor} owns one and keeps the overridable hooks ({@code agentForDelegate}, {@code
 * beforeDelegateExecution}, ...) that embedders subclass; they reach this class through {@link
 * Host}.
 */
final class DelegateRunner {
    private static final Logger log = Logger.getLogger(HarnessExecutor.class.getName());

    /** What a delegate step needs from the run. */
    interface Host {
        /** A {@code delegate} step was reached; counted so a run can say how many fell back. */
        default void modelStepReached() {}

        /** A grounded agent's answer came back with no sources, so the run can say so. */
        default void groundedWithoutSources(String agent) {}

        /** The script's {@code intervention { }} defaults, or null. */
        io.github.llm4j.loom.ast.InterventionDef intervention();

        /** The {@code supervise} rules for this agent, or null. */
        io.github.llm4j.loom.ast.SuperviseDef supervision(String agent);

        /**
         * Counts a delegate started on this thread, so a retried delegate's tool calls are numbered
         * afresh.
         */
        void beginAttempt();

        /** A step may name its agent or variable by a {@code {path}} into the run's data. */
        String resolveName(String name);

        /** Fails the step when a supervisor has forbidden calling {@code name}. */
        void requireAllowed(String name);

        /** The variable an answer is stored in; refuses a dynamic name that could overwrite something. */
        String resolveResultName(String name);

        /** The agent the script defines under this name; throws when there is none. */
        AgentDef agentDef(String name);

        /** The built agent, or null. */
        ReActAgent activeAgent(String name);

        /** The id of the step the calling thread is executing. */
        String stepId();

        /**
         * Waits between a failed attempt and the next. The default really waits; a run with its own
         * sleeper (a test with a virtual clock) waits however that sleeper does.
         */
        default void pause(long millis) throws InterruptedException {
            Thread.sleep(millis);
        }

        RunJournal journal();

        VariableContext context();

        /** Sets a variable and records where its value came from (docs/specs/26, R15). */
        void bind(String name, Object value, Provenance.Tag origin);

        /** Variables as the current block sees them. */
        VariableContext view();

        String resolvePayload(String raw);

        /**
         * Reads the files a step attaches, or refuses the step.
         *
         * @throws MediaRefusal when any attachment cannot be used
         */
        java.util.List<io.github.llm4j.model.Media> attachmentsOf(
                java.util.List<io.github.llm4j.loom.ast.AttachItem> items);

        /**
         * Refuses media the agent's model cannot take.
         *
         * @throws MediaRefusal naming the agent, its model and what it accepts
         */
        void requireMediaFor(String agent, java.util.List<io.github.llm4j.model.Media> media);

        Path baseDir();

        AgentVoice voice(String agent);

        AgentMemory memory(String agent);

        AgentGuard guard(String agent);

        io.github.llm4j.loom.knowledge.Retriever retriever(String agent);

        /** Which memory session each running step belongs to. */
        Map<String, String> sessions();

        MemoryEngine memoryEngine();

        io.github.llm4j.audit.AuditLogger auditLogger();

        String sessionId();

        /** Who a stopped step can be put to; null when nobody is set up to answer. */
        io.github.llm4j.loom.runtime.HumanInterface humanInterface();

        java.util.Optional<io.github.llm4j.loom.prompt.PromptUse> promptUsed(AgentDef agent);

        /** The budgets that enclose the step this thread is running. */
        ThreadLocal<List<io.github.llm4j.budget.Budget>> scopes();

        void trace(String type, String agent, String text, Map<String, Object> data);

        /**
         * Runs an {@code on_stopped} rewind for the step this thread is on; throws to go back,
         * returns when the rewind is not taken.
         */
        /** Whether a rewind from where this thread is can reach the checkpoint. */
        boolean canRewindTo(String checkpoint);

        void rewindFromStop(
                io.github.llm4j.loom.ast.RewindStmt rewind, io.github.llm4j.agent.StopReport stop);

        void runFailureHandler(List<Statement> onFailure, String message);

        void traceFailure(
                String kind,
                String name,
                String message,
                Throwable cause,
                io.github.llm4j.telemetry.ErrorCategory given,
                int attempts,
                boolean handled);

        ThreadScope.Snapshot captureScope();

        java.util.concurrent.ExecutorService branches();

        // The hooks an embedder overrides on the executor.

        ReActAgent agentForDelegate(DelegateStmt stmt, AgentDef agentDef, ReActAgent agent);

        String beforeDelegateExecution(
                DelegateStmt stmt,
                AgentDef agentDef,
                String resolvedPayload,
                String assembledContext);

        void afterDelegateExecution(
                DelegateStmt stmt,
                AgentDef agentDef,
                String resolvedPayload,
                String effectiveContext,
                io.github.llm4j.agent.AgentResult result,
                Object finalValue,
                HarnessExecutor.DelegateSuccessHandler successHandler);

        void onDelegateError(
                DelegateStmt stmt,
                AgentDef agentDef,
                String resolvedPayload,
                String effectiveContext,
                Exception error,
                int attemptNumber,
                int maxAttempts);

        void onDelegateReplayed(DelegateStmt stmt, AgentDef agentDef, Object value);

        /** What a watching run is told about this step (see {@link Decisions}). */
        Decisions decisions();
    }

    private final BudgetCoordinator budgets;
    private final LimitPolicy limits;
    private final InterventionCoordinator interventions;
    private final Host host;

    DelegateRunner(
            BudgetCoordinator budgets,
            LimitPolicy limits,
            InterventionCoordinator interventions,
            Host host) {
        this.budgets = budgets;
        this.limits = limits;
        this.interventions = interventions;
        this.host = host;
    }

    void execute(DelegateStmt del) {
        host.modelStepReached();
        host.beginAttempt();
        String agentName = host.resolveName(del.getTargetAgent());
        host.requireAllowed(agentName);
        String variableName = host.resolveResultName(del.getVariableName());
        if (!del.getAllowedTargets().isEmpty() && !del.getAllowedTargets().contains(agentName)) {
            // A model chose the target; the script says where it may point (a prompt is not a boundary).
            String message =
                    "the route chose `"
                            + agentName
                            + "` for "
                            + del.getTargetAgent()
                            + "; this step allows "
                            + String.join(", ", del.getAllowedTargets());
            java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("step", host.stepId());
            data.put("target", del.getTargetAgent());
            data.put("allowed", java.util.List.copyOf(del.getAllowedTargets()));
            host.trace(TraceEvent.ROUTE_REFUSED, null, "route refused: " + del.getTargetAgent(), data);
            failStep(del, host.stepId(), String.valueOf(agentName), message, null);
            return;
        }
        AgentDef agentDef = host.agentDef(agentName);
        ReActAgent agent = host.activeAgent(agentName);
        if (agent == null) throw new IllegalStateException("Agent not found: " + agentName);

        // A resumed run: this step already happened — reuse its recorded result, don't call the
        // model.
        String stepId = host.stepId();
        var recorded =
                host.journal()
                        .get(stepId)
                        .filter(e -> !"retry".equals(e.kind())); // "retry": an operator
        // asked for a failed
        // step to be tried again
        if (recorded.isPresent() && host.decisions().asking())
            host.decisions().ask(asked(del, agentDef, agentName, stepId), true);
        if (recorded.isPresent()) {
            RunJournal.Entry entry = recorded.get();
            if ("failed".equals(entry.kind())) {
                handleExhausted(del, agentName, String.valueOf(entry.value()), null);
            } else if ("skipped".equals(entry.kind())) {
                if (!del.getOnFailure().isEmpty())
                    host.runFailureHandler(del.getOnFailure(), "skipped: " + entry.value());
            } else if ("discarded".equals(entry.kind())) {
                host.trace(
                        TraceEvent.DELEGATE_REPLAYED,
                        agentName,
                        "discarded earlier: " + entry.value(),
                        null);
            } else {
                try {
                    // the answer was about these files; if they are not these files, it is not reused
                    MediaJournal.verify(
                            host.journal(), stepId, host.attachmentsOf(del.getAttachments()));
                } catch (MediaRefusal changed) {
                    failStep(del, stepId, agentName, changed.getMessage(), changed);
                    return;
                }
                host.bind(variableName, entry.value(), answerOrigin(del, agentDef));
                bindModel(variableName, agentDef);
                host.journal()
                        .get(stepId + "#audio")
                        .ifPresent(
                                audio ->
                                        host.bind(
                                                variableName + "_audio",
                                                audio.value(),
                                                Provenance.NOT_MODEL));
                host.journal()
                        .get(stepId + "#citations")
                        .ifPresent(
                                sources ->
                                        host.bind(
                                                variableName + "_citations",
                                                sources.value(),
                                                Provenance.NOT_MODEL));
                host.onDelegateReplayed(del, agentDef, entry.value());
                host.trace(
                        TraceEvent.DELEGATE_REPLAYED,
                        agentName,
                        "reused the recorded result",
                        null);
            }
            return;
        }

        String payload = host.resolvePayload(del.getPayload());
        AgentVoice voice = host.voice(agentName);
        Path heard = voice == null ? null : voice.audioTask(payload);
        if (heard != null) {
            try {
                payload = voice.transcribe(heard);
                host.trace(
                        TraceEvent.VOICE,
                        agentName,
                        "heard "
                                + host.baseDir()
                                        .toAbsolutePath()
                                        .normalize()
                                        .relativize(heard.toAbsolutePath().normalize())
                                + ": "
                                + payload,
                        null);
            } catch (RuntimeException e) {
                failStep(
                        del,
                        stepId,
                        agentName,
                        "voice: couldn't transcribe " + heard.getFileName() + ": " + e.getMessage(),
                        e);
                return;
            }
        }
        final String resolvedPayload = payload;
        // The files are read and checked before the agent is told anything; a problem with them
        // stops the step here, and a retry would meet the same file, so it is never retried.
        final java.util.List<io.github.llm4j.model.Media> media;
        try {
            media = host.attachmentsOf(del.getAttachments());
            host.requireMediaFor(agentName, media);
            MediaJournal.record(host.journal(), stepId, media);
        } catch (MediaRefusal refused) {
            failStep(del, stepId, agentName, refused.getMessage(), refused);
            return;
        }
        if (host.decisions().asking()) {
            // a hook may already know this answer (the recorded one, when nothing it depends on
            // has changed): use it as a recorded step would be used
            Object known =
                    host.decisions()
                            .ask(
                                    new Ask(
                                            stepId,
                                            "delegate",
                                            agentName,
                                            resolvedPayload,
                                            configOf(agentDef)),
                                    false);
            if (known != null) {
                host.journal().put(stepId, new RunJournal.Entry("delegate", known));
                host.bind(variableName, known, answerOrigin(del, agentDef));
                bindModel(variableName, agentDef);
                host.onDelegateReplayed(del, agentDef, known);
                host.trace(
                        TraceEvent.DELEGATE_REPLAYED,
                        agentName,
                        "reused an answer already known",
                        null);
                return;
            }
        }

        String contextBriefing =
                host.memoryEngine().assembleContext(agentDef, resolvedPayload, host.view());
        io.github.llm4j.loom.knowledge.Retriever retriever = host.retriever(agentName);
        if (retriever != null) {
            String found =
                    io.github.llm4j.loom.knowledge.Retriever.format(
                            retriever.search(resolvedPayload, retriever.topK()));
            if (!found.isEmpty()) contextBriefing = found + "\n" + contextBriefing;
        }
        AgentMemory agentMemory = host.memory(agentName);
        final String session =
                agentMemory == null ? null : agentMemory.session(host::resolvePayload);
        if (agentMemory != null) {
            host.sessions().put(stepId, session);
            AgentMemory.Recall recall = agentMemory.recall(session, resolvedPayload);
            Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("agent", agentName);
            data.put("session", session);
            data.put("messages", String.valueOf(recall.messages().size()));
            data.put("facts", String.valueOf(recall.facts().size()));
            host.auditLogger()
                    .logConversationEvent(host.sessionId(), null, "memory_recalled", data);
            host.trace(
                    TraceEvent.MEMORY,
                    agentName,
                    "recalled "
                            + recall.messages().size()
                            + " messages and "
                            + recall.facts().size()
                            + " facts for "
                            + session,
                    data);
            if (!recall.isEmpty()) contextBriefing = recall.format(session) + contextBriefing;
        }
        contextBriefing =
                host.beforeDelegateExecution(del, agentDef, resolvedPayload, contextBriefing);
        AgentGuard guard = host.guard(agentName);
        if (guard != null) {
            try {
                guard.checkTask(contextBriefing);
            } catch (StepFailure blocked) {
                host.sessions().remove(stepId);
                failStep(del, stepId, agentName, blocked.getMessage(), blocked);
                return;
            }
        }
        Map<String, Object> startData = new java.util.LinkedHashMap<>();
        startData.put("variable", variableName);
        host.promptUsed(agentDef)
                .ifPresent(
                        u -> {
                            startData.put("prompt", u.label());
                            startData.put("promptHash", u.hash());
                        });
        if (!media.isEmpty()) startData.put("attachments", describe(media));
        host.trace(TraceEvent.DELEGATE_START, agentName, resolvedPayload, startData);

        // A step's own `expecting { ... }` schema wins over the agent's output_schema.
        io.github.llm4j.loom.ast.SchemaDef schema =
                del.getExpecting() != null ? del.getExpecting() : agentDef.getOutputSchema();
        if (schema != null) {
            contextBriefing +=
                    "\n\nCRITICAL: You MUST respond in valid JSON format only, following this schema: "
                            + PayloadText.stringify(schema);
        }

        int attempts = 0;
        int maxAttempts = del.getRetryCount() + 1;
        boolean corrected = false;
        int[] limitWaits = {0};
        int[] asks = {0};
        Exception lastError = null;
        io.github.llm4j.budget.BudgetExceeded refused = null;
        io.github.llm4j.budget.BudgetExceeded partial = null;
        int stopRetries = 0;
        boolean degraded = false;
        StopOutcome leftOut = null;
        io.github.llm4j.loom.ast.RewindStmt rewindWith = null;
        io.github.llm4j.agent.StopReport rewindStop = null;
        String stopWhy = null;
        List<io.github.llm4j.budget.Budget> outerScopes = host.scopes().get();
        if (del.getBudget() != null && budgets.budgeting()) {
            host.scopes()
                    .set(
                            BudgetCoordinator.plus(
                                    outerScopes,
                                    budgets.newBudget("step " + stepId, del.getBudget())));
        }
        try {
            attemptLoop:
            while (attempts < maxAttempts) {
                try {
                    if (attempts > 0 && del.getBackoffMillis() > 0) {
                        host.pause(del.getBackoffMillis() << Math.min(attempts - 1, 10));
                    }
                    log.info("Delegating to " + agentName + " (Attempt " + (attempts + 1) + ")");
                    ReActAgent runAgent = host.agentForDelegate(del, agentDef, agent);
                    // What the person has said to this step so far (also from before a restart) is
                    // part of what the agent is told.
                    String attemptBriefing =
                            withSteers(contextBriefing, interventions.steersFor(stepId));
                    // The agent runs under a handle that is registered while it runs, so a timeout
                    // (or anyone else) can stop it.
                    io.github.llm4j.agent.RunHandle handle =
                            interventions.open(stepId, agentName, rewindsIn(del));
                    io.github.llm4j.agent.AgentResult result;
                    try {
                        Supervision.Run watching =
                                host.supervision(agentName) == null
                                        ? null
                                        : new Supervision.Run(
                                                host.supervision(agentName),
                                                stepId,
                                                interventions.supervisor());
                        result =
                                del.getTimeoutMillis() > 0
                                        ? runWithTimeout(
                                                runAgent,
                                                attemptBriefing,
                                                media,
                                                del.getTimeoutMillis(),
                                                handle,
                                                watching)
                                        : supervised(
                                                watching, runAgent, attemptBriefing, media, handle);
                    } finally {
                        interventions.close(stepId);
                    }
                    io.github.llm4j.agent.StopReport stop = result.getStop();
                    if (stop != null) {
                        // Stopped through its handle. Never a success by accident: the interpreter
                        // decides, and what was decided is on the journal.
                        StopOutcome byPerson = interventions.namedOutcome(stepId);
                        StopHandlers.Declared declared = null;
                        if (byPerson == StopOutcome.REWIND) {
                            // a person sent the run back to a checkpoint: it takes the step's own
                            // rewind for its limits and for what it carries
                            String checkpoint = interventions.backTo(stepId);
                            io.github.llm4j.loom.ast.RewindStmt template =
                                    rewindsIn(del).stream().findFirst().orElse(null);
                            if (template != null
                                    && checkpoint != null
                                    && host.canRewindTo(checkpoint)) {
                                declared =
                                        new StopHandlers.Declared(
                                                StopOutcome.REWIND,
                                                StopHandlers.sendBackTo(template, checkpoint));
                            } else {
                                host.trace(
                                        TraceEvent.INTERVENTION,
                                        agentName,
                                        "cancel back refused: "
                                                + checkpoint
                                                + " cannot be reached from this step",
                                        Map.of(
                                                "action",
                                                "cancel_back_refused",
                                                "checkpoint",
                                                String.valueOf(checkpoint),
                                                "step",
                                                stepId));
                                byPerson =
                                        null; // the defaults decide, which for a person is to ask
                            }
                        }
                        if (byPerson == null && declared == null)
                            declared =
                                    StopHandlers.resolve(
                                                    del.getOnStopped(), host.intervention(), stop)
                                            .orElse(null);
                        if (byPerson == StopOutcome.REWIND) byPerson = null;
                        StopOutcome byScript = declared == null ? null : declared.outcome();
                        StopInterpreter.Decision decision =
                                StopInterpreter.decide(
                                        stop,
                                        byPerson != null ? byPerson : byScript,
                                        byPerson == null && byScript != null,
                                        host.humanInterface() != null);
                        StopOutcome outcome =
                                decision.outcome() == StopOutcome.ASK
                                        ? askAboutStop(stepId, agentName, stop, stopRetries)
                                        : decision.outcome();
                        String text =
                                stop.kind() == io.github.llm4j.agent.StopReport.Kind.WRAP_UP
                                        ? result.getFinalAnswer()
                                        : stop.partialAnswer();
                        if (outcome == StopOutcome.USE_PARTIAL && (text == null || text.isBlank()))
                            outcome = StopOutcome.SKIP; // nothing to keep
                        interventions.recordStop(stepId, agentName, stop, outcome, decision.why());
                        String reason =
                                stop.reason() == null || stop.reason().isBlank()
                                        ? "stopped"
                                        : stop.reason();
                        if (outcome == StopOutcome.RETRY) {
                            if (++stopRetries > MAX_STOP_RETRIES)
                                throw new StepFailure(
                                        "stopped again after a retry (" + reason + ")", null);
                            continue;
                        }
                        if (outcome == StopOutcome.SUSPEND)
                            throw RunSuspended.byOperator(
                                    stepId,
                                    stop.origin() == null || stop.origin().isBlank()
                                            ? "an intervention"
                                            : stop.origin());
                        if (outcome == StopOutcome.CONCLUDE
                                || outcome == StopOutcome.SKIP
                                || outcome == StopOutcome.DISCARD
                                || outcome == StopOutcome.REWIND) {
                            leftOut = outcome;
                            if (outcome == StopOutcome.REWIND) {
                                rewindWith = declared == null ? null : declared.rewind();
                                rewindStop = stop;
                            } // acted on once the loop is over (RunStopped would be taken for a
                            // failure in here)
                            stopWhy = reason;
                            break attemptLoop;
                        }
                        degraded =
                                true; // USE_PARTIAL: what the agent had stands, marked as degraded
                        result = result.toBuilder().finalAnswer(text).build();
                    }
                    if (result.budgetExhausted()) {
                        io.github.llm4j.budget.BudgetExceeded be = result.getBudgetExceeded();
                        if (budgets.refills(be))
                            throw io.github.llm4j.ratelimit.RateLimited.of(
                                    be); // pause until it refills
                        if (budgets.askForMore(be, asks))
                            continue; // a person allowed more: run the step again
                        budgets.markExhausted();
                        // Refused before its first call: nothing to keep, the step failed.
                        if (result.getUsage().getLlmCalls() == 0) throw result.getBudgetExceeded();
                        partial = result.getBudgetExceeded(); // ran out part-way: keep its best
                        // answer
                    }

                    String answer = result.getFinalAnswer();
                    if (guard != null) {
                        answer = guard.checkAnswer(answer);
                        if (!answer.equals(result.getFinalAnswer()))
                            result = result.toBuilder().finalAnswer(answer).build();
                    }
                    Object finalValue = answer;
                    if (schema != null && partial == null) {
                        // An answer that is not what the schema promised is a failed attempt, not a
                        // raw string to carry on with.
                        finalValue =
                                del.isLenientSchema()
                                        ? StructuredAnswer.parseOrRaw(answer, schema)
                                        : StructuredAnswer.parse(answer, schema);
                    }
                    String spoken = null;
                    if (voice != null && voice.speaks() && partial == null && !degraded) {
                        try {
                            spoken =
                                    voice.speak(
                                            answer,
                                            variableName.replaceAll("[^A-Za-z0-9_-]", "_")
                                                    + "-"
                                                    + shortHash(stepId));
                        } catch (Exception e) {
                            throw new StepFailure(
                                    "voice: couldn't speak the answer: " + e.getMessage(), e);
                        }
                        host.trace(
                                TraceEvent.VOICE, agentName, "spoke the answer to " + spoken, null);
                    }
                    final String audio = spoken;
                    final String remembered = answer;
                    HarnessExecutor.DelegateSuccessHandler successHandler =
                            (agentResult, value) -> {
                                host.bind(variableName, value, answerOrigin(del, agentDef));
                                bindModel(variableName, agentDef);
                                host.journal().put(stepId, new RunJournal.Entry("delegate", value));
                                if (!agentResult.getCitations().isEmpty()) {
                                    List<Map<String, Object>> sources = citationsOf(agentResult);
                                    host.bind(
                                            variableName + "_citations",
                                            sources,
                                            Provenance.NOT_MODEL);
                                    host.journal()
                                            .put(
                                                    stepId + "#citations",
                                                    new RunJournal.Entry("citations", sources));
                                } else if (agentDef.getGrounding() != null) {
                                    // {name}_citations is then not set at all; a script's fallback
                                    // for missing sources must not be the only sign of it
                                    host.groundedWithoutSources(agentName);
                                }
                                if (audio != null) {
                                    host.bind(
                                            variableName + "_audio", audio, Provenance.NOT_MODEL);
                                    host.journal()
                                            .put(
                                                    stepId + "#audio",
                                                    new RunJournal.Entry("audio", audio));
                                }
                                if (agentMemory != null) {
                                    agentMemory.remember(
                                            session,
                                            guard != null
                                                    ? guard.forStorage(resolvedPayload)
                                                    : resolvedPayload,
                                            remembered);
                                }
                                host.trace(
                                        TraceEvent.DELEGATE_END,
                                        agentName,
                                        remembered,
                                        usageData(agentResult));
                                host.memoryEngine()
                                        .storeOutcome(
                                                agentDef,
                                                resolvedPayload,
                                                agentResult,
                                                host.context());
                                host.auditLogger()
                                        .logAgentDecision(
                                                AuditEvent.builder()
                                                        .sessionId(host.sessionId())
                                                        .agentResult(agentResult)
                                                        .addMetadata("agent", agentName)
                                                        .addMetadata("statement", "delegate")
                                                        .timestamp(Instant.now())
                                                        .build());
                            };
                    host.afterDelegateExecution(
                            del,
                            agentDef,
                            resolvedPayload,
                            contextBriefing,
                            result,
                            finalValue,
                            successHandler);
                    break; // Success (possibly a partial answer)
                } catch (io.github.llm4j.budget.BudgetExceeded exceeded) {
                    budgets.markExhausted();
                    refused = exceeded; // never retried: a retry would only spend more
                    break;
                } catch (io.github.llm4j.ratelimit.RateLimited limited) {
                    try {
                        limits.onLimit(
                                limited,
                                limitWaits); // waited it out: run the step again (not a retry)
                        continue;
                    } catch (RateLimitFailure f) {
                        lastError = f; // not worth waiting for: the step failed, without retries
                        attempts = maxAttempts;
                        break;
                    }
                } catch (StepFailure failure) {
                    lastError = failure; // a guard or voice failure: retrying wouldn't change it
                    attempts = maxAttempts;
                    break;
                } catch (io.github.llm4j.agent.AgentInterrupt interrupt) {
                    throw interrupt; // waiting for a human is not a failure — never retried
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                            "Interrupted while delegating to " + agentName, e);
                } catch (StructuredAnswer.SchemaViolation violation) {
                    log.warning(
                            "Agent "
                                    + agentName
                                    + " broke its output schema: "
                                    + violation.getMessage());
                    Map<String, Object> violationData = new java.util.LinkedHashMap<>();
                    violationData.put("attempt", attempts + 1);
                    violationData.put("problems", violation.problems());
                    host.trace(
                            TraceEvent.SCHEMA_VIOLATION,
                            agentName,
                            violation.getMessage(),
                            violationData);
                    host.onDelegateError(
                            del,
                            agentDef,
                            resolvedPayload,
                            contextBriefing,
                            violation,
                            attempts + 1,
                            maxAttempts);
                    lastError = violation;
                    attempts++;
                    // One correction is always allowed, whatever `retry` says: telling a model what
                    // was wrong is the cheapest way to get it right.
                    if (!corrected) {
                        corrected = true;
                        maxAttempts++;
                    }
                    contextBriefing += violation.correction();
                } catch (Exception e) {
                    log.warning("Delegation failed: " + e.getMessage());
                    host.onDelegateError(
                            del,
                            agentDef,
                            resolvedPayload,
                            contextBriefing,
                            e,
                            attempts + 1,
                            maxAttempts);
                    lastError = e;
                    attempts++;
                }
            }
        } finally {
            host.scopes().set(outerScopes);
            host.sessions().remove(stepId);
        }

        if (leftOut == StopOutcome.REWIND && rewindWith != null) {
            host.rewindFromStop(
                    rewindWith,
                    rewindStop); // goes back (throws) unless the rewind is not taken, in which case
            // the step is skipped
            leftOut = StopOutcome.SKIP;
            stopWhy = "no rewind: " + stopWhy;
        }
        if (leftOut == StopOutcome.CONCLUDE)
            throw new io.github.llm4j.loom.runtime.RunStopped(
                    "concluded at " + stepId + " (" + stopWhy + ")");
        if (leftOut != null) {
            host.journal()
                    .put(
                            stepId,
                            new RunJournal.Entry(
                                    leftOut == StopOutcome.DISCARD ? "discarded" : "skipped",
                                    stopWhy));
            if (leftOut == StopOutcome.SKIP && !del.getOnFailure().isEmpty())
                host.runFailureHandler(del.getOnFailure(), "skipped: " + stopWhy);
            return;
        }
        if (refused != null) {
            // Refused by a budget: on_failure handles it (outside the exhausted step budget), else
            // it propagates.
            if (del.getOnFailure().isEmpty()) throw refused;
            handleExhausted(del, agentName, refused.getMessage(), refused);
            return;
        }
        if (partial != null) {
            if (!del.getOnFailure().isEmpty())
                handleExhausted(del, agentName, partial.getMessage(), partial);
            return;
        }
        if (attempts < maxAttempts) return; // succeeded

        // Exhausted retries
        log.severe("Exhausted retries for delegate to " + agentName);
        String message =
                lastError != null && lastError.getMessage() != null
                        ? lastError.getMessage()
                        : "Unknown error";
        // Recorded only when on_failure lets the run continue past it; a step that fails the run is
        // retried when the run is resumed.
        if (!del.getOnFailure().isEmpty())
            host.journal().put(stepId, new RunJournal.Entry("failed", message));
        handleExhausted(del, agentName, message, lastError);
    }

    /** What a recorded step asked, rebuilt from the run's state (without asking anyone). */
    private Ask asked(DelegateStmt del, AgentDef agentDef, String agentName, String stepId) {
        String payload;
        try {
            payload = host.resolvePayload(del.getPayload());
        } catch (RuntimeException e) {
            payload = "";
        }
        return new Ask(stepId, "delegate", agentName, payload, configOf(agentDef));
    }

    /**
     * What {@code {name}_model} holds: the model the agent is declared with, or {@code routing:NAME}
     * for an agent on a routing policy, whose serving model can change between calls.
     */
    /** Binds {@code name_model}; not for a keyed target such as {@code results[k]}, which no path could read. */
    private void bindModel(String variableName, AgentDef agentDef) {
        if (variableName.indexOf('[') < 0) host.bind(variableName + "_model", declaredModel(agentDef), Provenance.NOT_MODEL);
    }

    static String declaredModel(AgentDef agent) {
        if (agent.getModel() != null && !agent.getModel().isBlank()) return agent.getModel();
        return agent.getRoutingPolicy() != null ? "routing:" + agent.getRoutingPolicy() : "";
    }

    /** The model and prompts an agent is asked with, as one string. */
    private static String configOf(AgentDef agent) {
        return ModelNames.real(agent.getModel())
                + "|"
                + agent.getSystemPrompt()
                + "|"
                + agent.getPrompt()
                + "|"
                + agent.getSystemTemplate();
    }

    /** How many times a stopped step is run again on a RETRY outcome before it is given up on. */
    static final int MAX_STOP_RETRIES = 1;

    /** The briefing plus what the person has told the agent while it worked on this step. */
    private static String withSteers(String briefing, List<String> steers) {
        if (steers.isEmpty()) return briefing;
        StringBuilder sb =
                new StringBuilder(briefing)
                        .append(
                                "\n\nThe person you are working for has told you, while you worked on this task:");
        for (String said : steers) sb.append("\n- ").append(said);
        return sb.toString();
    }

    /**
     * Puts a stopped step to a person: use what the agent had, skip the step, run it again, or end
     * the run. The answer is journaled, so a resumed run does not ask twice. An answer that is not
     * understood leaves the run suspended rather than guessing.
     */
    /** The rewinds written in a step's {@code on_stopped}, however deep. */
    static List<io.github.llm4j.loom.ast.RewindStmt> rewindsIn(DelegateStmt del) {
        List<io.github.llm4j.loom.ast.RewindStmt> out = new java.util.ArrayList<>();
        io.github.llm4j.loom.ast.StatementWalker.walk(
                del.getOnStopped(),
                st -> {
                    if (st instanceof io.github.llm4j.loom.ast.RewindStmt r) out.add(r);
                });
        return out;
    }

    private StopOutcome askAboutStop(
            String stepId, String agentName, io.github.llm4j.agent.StopReport stop, int asked) {
        String key = stepId + "#stopped." + asked;
        String answer = host.journal().get(key).map(e -> String.valueOf(e.value())).orElse(null);
        if (answer == null) {
            if (host.humanInterface() == null) return StopOutcome.SUSPEND;
            String said =
                    stop.partialAnswer().isBlank()
                            ? "nothing yet"
                            : "\""
                                    + (stop.partialAnswer().length() > 200
                                            ? stop.partialAnswer().substring(0, 200) + "..."
                                            : stop.partialAnswer())
                                    + "\"";
            String question =
                    agentName
                            + " was stopped"
                            + (stop.reason() == null || stop.reason().isBlank()
                                    ? ""
                                    : " (" + stop.reason() + ")")
                            + (stop.origin() == null || stop.origin().isBlank()
                                    ? ""
                                    : " by " + stop.origin())
                            + ". It had said: "
                            + said
                            + (stop.mayHaveChangedThings()
                                    ? ". It may already have changed something outside this run"
                                    : "")
                            + ". What now? use partial / skip / retry / end";
            answer =
                    host.humanInterface()
                            .promptHuman(
                                    key,
                                    question,
                                    new io.github.llm4j.loom.runtime.HumanInterface.Hints(
                                            io.github.llm4j.loom.runtime.HumanInterface.Hints.Kind
                                                    .PROMPT,
                                            List.of("use partial", "skip", "retry", "end"),
                                            null)); // may pause the run
            host.journal().put(key, new RunJournal.Entry("human", answer));
        }
        String a = answer.trim().toLowerCase(java.util.Locale.ROOT);
        if (a.startsWith("use") || a.startsWith("partial") || a.startsWith("keep"))
            return StopOutcome.USE_PARTIAL;
        if (a.startsWith("skip")) return StopOutcome.SKIP;
        if (a.startsWith("retry") || a.startsWith("again")) return StopOutcome.RETRY;
        if (a.startsWith("end") || a.startsWith("stop") || a.startsWith("conclude"))
            return StopOutcome.CONCLUDE;
        return StopOutcome.SUSPEND;
    }

    /**
     * A step that failed before its agent ran: recorded (when on_failure lets the run go on), then
     * handled.
     */
    private void failStep(
            DelegateStmt del, String stepId, String agentName, String message, Exception cause) {
        log.warning("Step " + stepId + " failed: " + message);
        if (!del.getOnFailure().isEmpty())
            host.journal().put(stepId, new RunJournal.Entry("failed", message));
        handleExhausted(del, agentName, message, cause);
    }

    private static String shortHash(String text) {
        try {
            byte[] h =
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h, 0, 4);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The sources of a grounded run as the script sees them in {@code <name>_citations}: a list of
     * {@code index}, {@code url}, {@code title} and {@code snippet} (a missing title or snippet is
     * left out).
     */
    static List<Map<String, Object>> citationsOf(io.github.llm4j.agent.AgentResult r) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (io.github.llm4j.grounding.Citation c : r.getCitations()) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("index", c.index());
            m.put("url", c.url());
            if (c.title() != null) m.put("title", c.title());
            if (c.snippet() != null) m.put("snippet", c.snippet());
            out.add(m);
        }
        return out;
    }

    static Map<String, Object> usageData(io.github.llm4j.agent.AgentResult r) {
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        if (r == null || r.getUsage() == null) return data;
        data.put("calls", r.getUsage().getLlmCalls());
        data.put("tokens", r.getUsage().getTotalTokens());
        data.put(
                "promptTokens",
                r.getUsage()
                        .getPromptTokens()); // the split lets a server with a price table cost the
        // step
        data.put("completionTokens", r.getUsage().getCompletionTokens());
        if (r.getUsage().getCost() != null)
            data.put("cost", r.getUsage().getCost().toPlainString());
        long searches = r.getStats() == null ? 0 : r.getStats().totalSearches();
        if (searches > 0) data.put("searches", searches);
        if (!r.getCitations().isEmpty()) data.put("citations", r.getCitations().size());
        return data;
    }

    /** Runs the on_failure block with {@code _error} in scope, or fails the workflow. */
    private void handleExhausted(
            DelegateStmt del, String agentName, String message, Exception cause) {
        host.traceFailure(
                "delegate",
                agentName,
                message,
                cause,
                null,
                del.getRetryCount() + 1,
                !del.getOnFailure().isEmpty());
        if (!del.getOnFailure().isEmpty()) {
            host.runFailureHandler(del.getOnFailure(), message);
        } else {
            throw new RuntimeException(
                    "Delegate to "
                            + agentName
                            + " failed after "
                            + del.getRetryCount()
                            + " retries: "
                            + message,
                    cause);
        }
    }

    private static io.github.llm4j.agent.AgentResult supervised(
            Supervision.Run watching,
            ReActAgent agent,
            String task,
            java.util.List<io.github.llm4j.model.Media> media,
            io.github.llm4j.agent.RunHandle handle)
            throws Exception {
        return watching == null
                ? agent.run(task, media, handle)
                : Supervision.watching(watching, () -> agent.run(task, media, handle));
    }

    /**
     * What may be written down about a step's attachments (a trace, a journal): kind, type, size,
     * SHA-256 and file name for each, never the bytes.
     */
    static List<Map<String, Object>> describe(List<io.github.llm4j.model.Media> media) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (io.github.llm4j.model.Media item : media) {
            io.github.llm4j.model.MediaDescriptor d = item.descriptor();
            Map<String, Object> entry = new java.util.LinkedHashMap<>();
            entry.put("kind", d.kind().name());
            entry.put("mediaType", d.mediaType());
            entry.put("bytes", d.bytes());
            entry.put("sha256", d.sha256());
            entry.put("name", d.name());
            out.add(entry);
        }
        return out;
    }

    private io.github.llm4j.agent.AgentResult runWithTimeout(
            ReActAgent agent,
            String task,
            java.util.List<io.github.llm4j.model.Media> media,
            long timeoutMillis,
            io.github.llm4j.agent.RunHandle handle,
            Supervision.Run watching)
            throws Exception {
        ThreadScope.Snapshot scope = host.captureScope();
        CompletableFuture<io.github.llm4j.agent.AgentResult> future =
                CompletableFuture.supplyAsync(
                        () -> {
                            try (ThreadScope.Installed ignored = scope.install()) {
                                return supervised(watching, agent, task, media, handle);
                            } catch (RuntimeException e) {
                                throw e;
                            } catch (Exception e) {
                                throw new IllegalStateException(e);
                            }
                        },
                        host.branches());
        try {
            return future.get(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            // A CompletableFuture does not interrupt its thread when cancelled, so the agent is
            // told to stop through its handle: without this it
            // goes on calling (and paying for) the model after the step has failed.
            handle.cancel();
            future.cancel(true);
            throw new java.util.concurrent.TimeoutException(
                    "Step timed out after " + timeoutMillis + " ms");
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) throw re;
            throw e;
        }
    }

    /**
     * An agent's answer is model-written. With a schema, only the text fields are; a number, a
     * true/false or an enum word in it is not (docs/specs/26, R7).
     */
    private static Provenance.Tag answerOrigin(DelegateStmt del, AgentDef agentDef) {
        io.github.llm4j.loom.ast.SchemaDef schema =
                del.getExpecting() != null ? del.getExpecting() : agentDef.getOutputSchema();
        if (schema == null
                || schema.getType() != io.github.llm4j.loom.ast.SchemaDef.Type.OBJECT)
            return Provenance.UNCHECKED;
        return Provenance.model(Provenance.textFieldsOf(schema));
    }
}
