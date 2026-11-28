package io.github.llm4j.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.LLMClient;
import io.github.llm4j.agent.memory.ConversationHistory;
import io.github.llm4j.agent.memory.SemanticMemoryConfig;
import io.github.llm4j.agent.memory.SemanticMemoryFactory;
import io.github.llm4j.agent.memory.SemanticMemoryService;
import io.github.llm4j.agent.persona.AgentPersona;
import io.github.llm4j.agent.prompt.PromptRegistry;
import io.github.llm4j.agent.prompt.PromptTemplate;
import io.github.llm4j.agent.skill.AgentSkill;
import io.github.llm4j.audit.AuditEvent;
import io.github.llm4j.audit.AuditLogger;
import io.github.llm4j.audit.NoOpAuditLogger;
import io.github.llm4j.budget.Budget;
import io.github.llm4j.budget.BudgetExceeded;
import io.github.llm4j.budget.BudgetPolicy;
import io.github.llm4j.budget.BudgetedLLMClient;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.budget.TokenEstimator;
import io.github.llm4j.context.CompactionEvent;
import io.github.llm4j.context.ContextCompactor;
import io.github.llm4j.context.ContextEvents;
import io.github.llm4j.context.ContextManager;
import io.github.llm4j.context.ContextPolicy;
import io.github.llm4j.context.ContextUsage;
import io.github.llm4j.context.ContextWindow;
import io.github.llm4j.context.ContextWindows;
import io.github.llm4j.fairness.BiasContext;
import io.github.llm4j.fairness.BiasEvent;
import io.github.llm4j.fairness.BiasMonitor;
import io.github.llm4j.fairness.NoOpBiasMonitor;
import io.github.llm4j.media.AudioPlayer;
import io.github.llm4j.media.JavaAudioPlayer;
import io.github.llm4j.model.ConfidenceScore;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.model.Media;
import io.github.llm4j.model.MediaPolicy;
import io.github.llm4j.model.Message;
import io.github.llm4j.model.PromptCache;
import io.github.llm4j.model.TextToSpeechRequest;
import io.github.llm4j.model.TextToSpeechResponse;
import io.github.llm4j.model.ToolCall;
import io.github.llm4j.model.ToolSpec;
import io.github.llm4j.model.TranscriptionRequest;
import io.github.llm4j.model.TranscriptionResponse;
import io.github.llm4j.provider.SpeechToTextProvider;
import io.github.llm4j.provider.TextToSpeechProvider;
import io.github.llm4j.telemetry.CallTrace;
import io.github.llm4j.telemetry.ErrorCategory;
import io.github.llm4j.telemetry.ModelCallEvent;
import io.github.llm4j.telemetry.RunStats;
import io.github.llm4j.telemetry.StatsAccumulator;
import io.github.llm4j.telemetry.ToolCallEvent;
import io.github.llm4j.telemetry.ToolOutcome;
import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ReActAgent {

    private static final Logger logger = LoggerFactory.getLogger(ReActAgent.class);
    private static final ObjectMapper objectMapper = new ObjectMapper();

    private static final String DEFAULT_SYSTEM_PROMPT =
            """
            Answer the following questions as best you can. You have access to the following tools:

            {tool_descriptions}

            Use the following format as a JSON object inside a ```json code block:

            {
              "plan": "one short sentence on the next step",
              "action": "the action to take, should be one of [{tool_names}]",
              "action_input": {
                "parameter_name": "parameter_value"
              }
            }

            When you have the final answer, use this format:
            {
              "plan": "I have the answer",
              "final_answer": "the final answer to the original input question"
            }

            IMPORTANT: If you do not need to use any tool to answer the question, or if you are simply acknowledging a statement, you must provide your response directly in the "final_answer" field.
            You must ONLY provide a single valid JSON object inside a ```json code block. Do NOT generate the Observation yourself.
            """;

    // Legacy patterns for backward compatibility
    private static final Pattern THOUGHT_PATTERN =
            Pattern.compile("(?:Thought|Plan):\\s*(.+?)(?=\\r?\\n|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTION_PATTERN =
            Pattern.compile("Action:\\s*(.+?)(?=\\r?\\n|$)", Pattern.CASE_INSENSITIVE);

    /**
     * The input runs to the next protocol line (or the end), so a multi-line JSON input survives.
     */
    private static final Pattern ACTION_INPUT_PATTERN =
            Pattern.compile(
                    "Action Input:\\s*(.+?)(?=\\r?\\n\\s*(?:Observation|Thought|Plan|Action|Final Answer)\\s*:|\\z)",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern FINAL_ANSWER_PATTERN =
            Pattern.compile("Final Answer:\\s*(.*)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * A fenced JSON block: any case of {@code json}, spaces, LF or CRLF, with or without a newline
     * before the closing fence.
     */
    private static final Pattern JSON_PATTERN =
            Pattern.compile(
                    "```[ \\t]*json\\b\\s*(.*?)\\s*```", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    /** How the agent asks the model to use tools. */
    public enum ToolCalling {
        /**
         * Native tool calling when the client supports it and the default prompt is used; otherwise
         * the text protocol. The default.
         */
        AUTO,
        /**
         * Always native; building the agent fails when the client or the tools cannot support it.
         */
        NATIVE,
        /** The text protocol: the model writes a JSON block that the agent parses. */
        TEXT
    }

    private static final String NATIVE_SYSTEM_PROMPT =
            """
            You are a helpful assistant with access to tools. Call a tool when it helps, using the exact tool name and its arguments.
            Use a tool's result as given and never invent one. When you have the answer, or no tool is needed, reply directly in plain text.
            """;

    // ... (fields remain the same)
    private final ToolCalling toolCalling;
    private final boolean nativeCalling;
    private final boolean customPrompt;
    private final String nativePrompt;
    private final LLMClient llmClient;
    private final LLMClient baseClient; // as given to the builder, before any budget wrapping
    private final Budget budget;
    private final Integer maxTokensPerCall;
    private final BudgetPolicy budgetPolicy;
    private final PriceTable priceTable;
    private final String budgetModel;
    private final TokenEstimator tokenEstimator;
    private final java.time.Clock clock;
    private final ContextPolicy contextPolicy;
    private final ContextCompactor compactor;
    // as given to the builder, so toBuilder() can resolve the window again
    private final ContextPolicy givenContextPolicy;
    private final Integer givenContextWindow;
    private final ContextWindows givenContextWindows;
    private final Map<String, Tool> tools;
    private final String systemPrompt;
    private final int maxIterations;
    private final double temperature;
    private final io.github.llm4j.grounding.Grounding grounding;
    private final boolean promptCaching;
    private final MediaPolicy mediaPolicy;
    private final AgentPersona persona;
    private final List<AgentSkill> skills;
    private final PromptRegistry promptRegistry;
    private final String systemPromptId;
    private final ConversationHistory conversationHistory;
    private final SemanticMemoryService semanticMemoryService;
    private final int recallTopK;
    private final float recallMinSimilarity;
    private final List<AgentEventListener> listeners;
    private final AuditLogger auditLogger;
    private final String sessionId;
    private final BiasMonitor biasMonitor;
    private final TextToSpeechProvider ttsProvider;
    private final ApprovalCallback approvalCallback;

    private final SpeechToTextProvider sttProvider;
    private final AudioPlayer audioPlayer;
    private final boolean autoPlayAudio;
    private final boolean streaming;
    private final boolean reasoning;
    private final EffectClassifier effectClassifier;
    private final List<ToolHook> toolHooks;
    private final List<RunHook> runHooks;
    private final int maxSettleRetries;
    private final boolean validateToolArguments;
    private final String ttsLanguage;
    private final String ttsModel;
    private final String ttsVoice;

    private ReActAgent(Builder builder) {
        // ... (constructor remains the same)
        this.baseClient = Objects.requireNonNull(builder.llmClient, "llmClient cannot be null");
        this.budget = builder.budget;
        this.maxTokensPerCall = builder.maxTokensPerCall;
        this.budgetPolicy = builder.budgetPolicy;
        this.priceTable = builder.priceTable;
        this.budgetModel = builder.budgetModel;
        this.tokenEstimator = builder.tokenEstimator;
        this.clock = builder.clock != null ? builder.clock : java.time.Clock.systemUTC();
        this.givenContextPolicy = builder.contextPolicy;
        this.givenContextWindow = builder.contextWindow;
        this.givenContextWindows = builder.contextWindows;
        this.compactor = builder.compactor;
        this.contextPolicy = resolveContextPolicy(builder);
        this.llmClient = budgeted(baseClient);
        this.tools = new HashMap<>(builder.tools);
        this.persona = builder.persona;
        this.skills = Collections.unmodifiableList(new ArrayList<>(builder.skills));
        this.promptRegistry = builder.promptRegistry;
        this.systemPromptId = builder.systemPromptId;
        this.systemPrompt = resolveSystemPrompt(builder);
        this.customPrompt =
                builder.inheritedPrompt
                        ? false
                        : builder.systemPrompt != null || usesRegistryTemplate(builder);
        this.nativePrompt =
                builder.inheritedPrompt
                        ? builder.inheritedNativePrompt
                        : buildNativePrompt(builder);
        this.toolCalling = builder.toolCalling;
        this.nativeCalling = decideNative(builder);
        this.maxIterations = builder.maxIterations;
        this.temperature = builder.temperature;
        this.grounding = builder.grounding;
        this.promptCaching = builder.promptCaching;
        this.mediaPolicy = builder.mediaPolicy;
        this.conversationHistory = builder.conversationHistory;
        this.semanticMemoryService = builder.semanticMemoryService;
        this.recallTopK = builder.recallTopK;
        this.recallMinSimilarity = builder.recallMinSimilarity;
        this.listeners = new ArrayList<>(builder.listeners);
        if (budget != null && !listeners.isEmpty()) {
            budget.addListener(event -> listeners.forEach(l -> l.onBudget(event)));
        }
        this.auditLogger =
                builder.auditLogger != null ? builder.auditLogger : new NoOpAuditLogger();
        this.sessionId =
                builder.sessionId != null ? builder.sessionId : UUID.randomUUID().toString();
        this.biasMonitor =
                builder.biasMonitor != null ? builder.biasMonitor : new NoOpBiasMonitor();
        this.ttsProvider = builder.ttsProvider;
        this.approvalCallback = builder.approvalCallback;

        this.sttProvider = builder.sttProvider;
        this.audioPlayer = builder.audioPlayer; // null: a JavaAudioPlayer, made on first play
        this.autoPlayAudio = builder.autoPlayAudio;
        this.streaming = builder.streaming;
        this.reasoning = builder.reasoning;
        this.effectClassifier =
                builder.effectClassifier != null
                        ? builder.effectClassifier
                        : EffectClassifier.CAUTIOUS;
        this.toolHooks = List.copyOf(builder.toolHooks);
        this.runHooks = List.copyOf(builder.runHooks);
        this.maxSettleRetries = builder.maxSettleRetries;
        this.validateToolArguments = builder.validateToolArguments;
        this.ttsLanguage = builder.ttsLanguage;
        this.ttsModel = builder.ttsModel;
        this.ttsVoice = builder.ttsVoice;
    }

    private static boolean usesRegistryTemplate(Builder builder) {
        return builder.promptRegistry != null
                && builder.systemPromptId != null
                && builder.promptRegistry.get(builder.systemPromptId).isPresent();
    }

    private String buildNativePrompt(Builder builder) {
        if (builder.systemPrompt != null) return builder.systemPrompt; // their prompt, as given
        StringBuilder prompt = new StringBuilder();
        if (builder.instructions != null && !builder.instructions.isBlank())
            prompt.append(builder.instructions.trim()).append("\n\n");
        if (persona != null) prompt.append(persona.toSystemPromptAddition()).append("\n\n");
        if (!skills.isEmpty()) {
            prompt.append("## Skills\n\n");
            for (AgentSkill skill : skills)
                prompt.append(skill.toSystemPromptSection()).append("\n\n");
        }
        return prompt.append(NATIVE_SYSTEM_PROMPT).toString();
    }

    /**
     * Native calling needs a client that supports it, at least one tool, and function-legal tool
     * names.
     */
    private boolean decideNative(Builder builder) {
        if (builder.toolCalling == ToolCalling.TEXT) return false;
        boolean supported = llmClient.supportsToolCalling();
        boolean hasTools = !tools.isEmpty();
        boolean legal = tools.values().stream().allMatch(t -> ToolSpec.isLegalName(t.getName()));
        if (builder.toolCalling == ToolCalling.NATIVE) {
            if (!supported)
                throw new IllegalStateException(
                        "toolCalling(NATIVE) needs an LLMClient that supports tool calling (Gemini or Claude); this one does not");
            if (!hasTools)
                throw new IllegalStateException("toolCalling(NATIVE) needs at least one tool");
            if (!legal)
                throw new IllegalStateException(
                        "toolCalling(NATIVE) needs tool names of letters, digits, _ or - (at most 64): "
                                + tools.values().stream()
                                        .map(Tool::getName)
                                        .filter(n -> !ToolSpec.isLegalName(n))
                                        .toList());
            return true;
        }
        if (supported && hasTools && legal && !customPrompt) return true;
        if (supported && hasTools && !legal)
            logger.info("Using the text protocol: some tool names are not legal function names");
        return false;
    }

    /**
     * The policy with its window settled: the policy's own, else the shorthand, else the catalogue
     * entry for the model name.
     */
    private static ContextPolicy resolveContextPolicy(Builder b) {
        ContextPolicy policy =
                b.contextPolicy != null ? b.contextPolicy : ContextPolicy.builder().build();
        if (policy.window() != null) return policy;
        if (b.contextWindow != null) return policy.withWindow(ContextWindow.of(b.contextWindow));
        if (b.contextWindows != null && b.budgetModel != null) {
            return b.contextWindows.window(b.budgetModel).map(policy::withWindow).orElse(policy);
        }
        return policy;
    }

    /**
     * A manager for one run, or null when nothing about context was asked for (then the loop
     * behaves exactly as it always has).
     */
    private ContextManager newContextManager(List<ToolSpec> specs) {
        if (compactor == null && listeners.isEmpty() && contextPolicy.window() == null) return null;
        TokenEstimator estimator =
                tokenEstimator != null
                        ? tokenEstimator
                        : io.github.llm4j.budget.CharsPerTokenEstimator.INSTANCE;
        long overhead =
                specs.isEmpty()
                        ? 0
                        : estimator.prompt(
                                LLMRequest.builder()
                                        .messages(List.of(Message.user("")))
                                        .tools(specs)
                                        .build());
        return new ContextManager(
                contextPolicy,
                compactor,
                estimator,
                overhead,
                new ContextEvents() {
                    @Override
                    public void onUsage(ContextUsage usage) {
                        notifyContextUsage(usage);
                    }

                    @Override
                    public void onCompaction(CompactionEvent event) {
                        notifyCompaction(event);
                    }
                });
    }

    /**
     * Wraps the client in a {@link BudgetedLLMClient} when this agent has a budget or a per-call
     * cap.
     */
    private LLMClient budgeted(LLMClient client) {
        if ((budget == null && maxTokensPerCall == null) || client instanceof BudgetedLLMClient)
            return client;
        BudgetedLLMClient.Builder b =
                BudgetedLLMClient.builder(client)
                        .perCallCap(maxTokensPerCall)
                        .prices(priceTable)
                        .model(budgetModel)
                        .estimator(tokenEstimator);
        if (budget != null) b.budget(budget);
        return b.build();
    }

    public AgentResult run(String question) {
        return run(question, List.of(), (RunHandle) null);
    }

    /**
     * Which kinds of media the agent's model can take, so a caller can refuse before it loads a
     * file. {@link io.github.llm4j.model.MediaCapabilities#NONE} when the client does not say.
     */
    public io.github.llm4j.model.MediaCapabilities mediaCapabilities() {
        return llmClient.mediaCapabilities(null);
    }

    /**
     * Runs the agent on a question that comes with pictures, sound, video or documents. The media
     * goes to the model with the question, in the first user message of the run, and stays there
     * for every later call of the loop; compaction keeps that message. A model that cannot take a
     * kind is never called: the client refuses the request ({@link
     * io.github.llm4j.model.MediaCapabilities}). Run hooks and personal-data guards see the
     * question only, not the media.
     *
     * @param media what to send with the question; empty for none
     * @see #mediaPolicy
     */
    public AgentResult run(String question, List<Media> media) {
        return run(question, media, null);
    }

    /**
     * Runs the agent under the control of {@code handle}: while this call blocks, another thread
     * can steer, pause, resume or cancel the run through the handle. See {@link RunHandle} for when
     * each takes effect.
     *
     * @param handle the run's remote control; {@code null} for a run nobody controls
     */
    public AgentResult run(String question, RunHandle handle) {
        return run(question, List.of(), handle);
    }

    /**
     * As {@link #run(String, RunHandle)}, with media sent beside the question (see {@link
     * #run(String, List)}).
     */
    public AgentResult run(String question, List<Media> media, RunHandle handle) {
        Objects.requireNonNull(question, "question cannot be null");
        Objects.requireNonNull(media, "media cannot be null");
        RunTelemetry telemetry = new RunTelemetry();
        if (handle != null) handle.bind();
        try {
            for (RunHook hook : runHooks) {
                RunHook.Input decision;
                try {
                    decision = hook.onInput(question);
                } catch (RuntimeException e) {
                    logger.error("A run hook failed to check the question; it is refused", e);
                    decision =
                            RunHook.Input.reject(
                                    "The question could not be checked, so it was not run.");
                }
                if (decision == null || decision.kind() == RunHook.Input.Kind.ALLOW) continue;
                if (decision.kind() == RunHook.Input.Kind.REJECT) {
                    notifyRunHook("input", "rejected", decision.text());
                    return AgentResult.builder()
                            .finalAnswer(decision.text())
                            .completed(false)
                            .inputRejected(true)
                            .iterations(0)
                            .confidence(ConfidenceScore.low("Question refused by a hook"))
                            .uncertaintyDetected(true)
                            .uncertaintyReason("Question refused by a hook")
                            .build();
                }
                notifyRunHook("input", "replaced", decision.text());
                question = decision.text();
            }
            AgentResult result =
                    nativeCalling
                            ? runNative(question, media, telemetry, handle)
                            : runText(question, media, telemetry, handle);
            return result.toBuilder()
                    .stats(telemetry.snapshot())
                    .citations(telemetry.citations())
                    .build();
        } finally {
            if (handle != null) handle.release();
        }
    }

    /** What the hooks want the model to read in this one call, or an empty string. */
    private String modelNote(int iteration, List<AgentResult.AgentStep> steps) {
        if (runHooks.isEmpty()) return "";
        RunHook.CallView view = new RunHook.CallView(iteration, maxIterations, steps);
        StringBuilder note = new StringBuilder();
        for (RunHook hook : runHooks) {
            RunHook.ModelCall call = hook.beforeModelCall(view);
            if (call == null || call.note() == null || call.note().isBlank()) continue;
            notifyRunHook("model_call", "note", call.note());
            if (note.length() > 0) note.append('\n');
            note.append(call.note().strip());
        }
        return note.toString();
    }

    /**
     * What became of an answer the model was about to finish with: the answer to use, or the
     * message to send back (when {@code sendBack} is set).
     */
    private record Settled(String answer, String sendBack) {}

    /**
     * The conversation as one call sees it: with the hooks' note as a last message, which is not
     * kept.
     */
    /**
     * What a call of the loop lets the provider cache, or null when caching is off. The system
     * prompt and tools do not change between calls or even between runs; the conversation is the
     * same up to its newest message, which is where the next call picks up. The first call has
     * nothing to reuse but the fixed part, so it does not pay to cache its single question.
     */
    private PromptCache promptCache(List<Message> conversation, int iteration) {
        if (!promptCaching) return null;
        PromptCache.Builder cache = PromptCache.builder().system().tools();
        if (iteration > 0) cache.throughMessage(conversation.size() - 1);
        return cache.build();
    }

    private static List<Message> withNote(List<Message> conversation, String note) {
        if (note.isEmpty()) return conversation;
        List<Message> shown = new ArrayList<>(conversation);
        shown.add(Message.user(note));
        return shown;
    }

    private Settled settle(String answer, List<AgentResult.AgentStep> steps, int sentBackSoFar) {
        String current = answer;
        for (RunHook hook : runHooks) {
            RunHook.Settle decision = hook.beforeSettle(current, steps);
            if (decision == null || decision.kind() == RunHook.Settle.Kind.ACCEPT) continue;
            if (decision.kind() == RunHook.Settle.Kind.REPLACE) {
                notifyRunHook("settle", "replaced", decision.text());
                current = decision.text();
                continue;
            }
            if (sentBackSoFar >= maxSettleRetries) {
                notifyRunHook("settle", "limit_reached", decision.text());
                continue;
            }
            notifyRunHook("settle", "sent_back", decision.text());
            return new Settled(current, decision.text());
        }
        return new Settled(current, null);
    }

    private void notifyRunHook(String seam, String outcome, String message) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onRunHook(seam, outcome, message);
            } catch (Exception e) {
                logger.error("Error in listener onRunHook", e);
            }
        }
    }

    /** The loop's checkpoint: go on, end (cancelled), or wrap up. A paused run waits here. */
    private RunHandle.Signal checkpoint(RunHandle handle) {
        return handle == null
                ? RunHandle.Signal.GO
                : handle.proceed(this::notifyPaused, this::notifyResumed);
    }

    private static final String WRAP_UP_NOTE =
            "Stop using tools now. Give your best final answer from what you have so far; say what you could not finish.";

    /**
     * Whether any step that ran may have changed something outside the process, as the {@link
     * EffectClassifier} sees it.
     */
    private boolean mayHaveChanged(List<AgentResult.AgentStep> steps) {
        for (AgentResult.AgentStep step : steps) {
            if (step.getAction() == null) continue;
            if (step.getOutcome() != AgentResult.StepOutcome.EXECUTED
                    && step.getOutcome() != AgentResult.StepOutcome.EXECUTION_ERROR) continue;
            Tool tool = tools.get(step.getAction().toLowerCase());
            if (tool == null) continue;
            Map<String, Object> args;
            try {
                args =
                        step.getActionInput() == null || step.getActionInput().isBlank()
                                ? Map.of()
                                : objectMapper.readValue(
                                        step.getActionInput(),
                                        new TypeReference<Map<String, Object>>() {});
            } catch (Exception e) {
                args = Map.of("input", step.getActionInput());
            }
            try {
                if (effectClassifier.mayChange(tool, args)) return true;
            } catch (RuntimeException e) {
                return true; // a classifier that cannot tell is a reason for caution
            }
        }
        return false;
    }

    private StopReport stopReport(
            RunHandle handle,
            StopReport.Kind kind,
            StopReport.Phase phase,
            String partial,
            List<AgentResult.AgentStep> steps) {
        return new StopReport(
                kind,
                handle.stopReason(),
                handle.stopOrigin(),
                phase,
                partial,
                steps,
                mayHaveChanged(steps));
    }

    private static StopReport.Phase phaseAtCheckpoint(
            StopReport.Phase aborted, int iteration, List<AgentResult.AgentStep> steps) {
        if (aborted != null) return aborted;
        return iteration == 0 && steps.isEmpty()
                ? StopReport.Phase.BEFORE_START
                : StopReport.Phase.BETWEEN_STEPS;
    }

    /**
     * The messages sent through the handle since the last model call, oldest first, each announced
     * to the listeners.
     */
    private List<String> steering(RunHandle handle) {
        if (handle == null) return List.of();
        List<String> messages = handle.drainSteering();
        for (String message : messages) notifySteered(message);
        return messages;
    }

    private AgentResult buildCancelledResult(
            RunHandle handle,
            StopReport.Phase phase,
            List<AgentResult.AgentStep> steps,
            String bestSoFar,
            int iteration,
            AgentResult.Usage usage,
            int redundantActionCount,
            boolean protocolFollowed) {
        logger.info("Agent run cancelled after {} iteration(s)", iteration);
        notifyCancelled();
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer(
                                bestSoFar == null || bestSoFar.isBlank()
                                        ? "Run cancelled."
                                        : bestSoFar)
                        .steps(steps)
                        .iterations(iteration)
                        .completed(false)
                        .stop(stopReport(handle, StopReport.Kind.CANCEL, phase, bestSoFar, steps))
                        .confidence(ConfidenceScore.low("Run cancelled"))
                        .uncertaintyDetected(true)
                        .uncertaintyReason("Run cancelled")
                        .usage(usage)
                        .redundantActionCount(redundantActionCount)
                        .protocolFollowed(protocolFollowed)
                        .build();
        auditLogger.logAgentDecision(
                AuditEvent.builder().sessionId(sessionId).agentResult(result).build());
        return result;
    }

    /**
     * The wrap-up in the text protocol: tell the model to stop using tools, ask once more, and take
     * whatever final answer it gives.
     */
    private AgentResult wrapUpText(
            RunHandle handle,
            StopReport.Phase phase,
            List<Media> media,
            Scratchpad scratchpad,
            List<AgentResult.AgentStep> steps,
            String best,
            int iteration,
            AgentResult.Usage usageNow,
            int redundantActionCount,
            boolean protocolFollowed,
            RunTelemetry telemetry) {
        scratchpad.steer(WRAP_UP_NOTE);
        String history =
                conversationHistory == null
                        ? ""
                        : "Previous conversation history:\n"
                                + conversationHistory.getFormattedHistory()
                                + "\n\n";
        LLMRequest request =
                LLMRequest.builder()
                        .addSystemMessage(systemPrompt)
                        .addMessage(Message.user(history + scratchpad.render(), media))
                        .mediaPolicy(mediaPolicy)
                        .temperature(temperature)
                        .build();
        String answer = best;
        AgentResult.Usage usage = usageNow;
        try {
            LLMResponse response = chatObserved(request, iteration, telemetry);
            String out = response.getContent() == null ? "" : response.getContent();
            answer = out;
            try {
                Map<String, Object> json = parseResponse(out);
                if (json.get("final_answer") != null)
                    answer = asAnswerText(json.get("final_answer"));
            } catch (Exception notJson) {
                // the model answered in plain words: that is the answer
            }
            usage = withCall(usageNow, response);
        } catch (BudgetExceeded exhausted) {
            // there is no budget for the last call: what the agent had stands
        }
        return buildWrappedUpResult(
                handle,
                phase,
                steps,
                answer,
                best,
                iteration,
                usage,
                redundantActionCount,
                protocolFollowed);
    }

    /** The wrap-up with native tool calling: one more call with tools switched off. */
    private AgentResult wrapUpNative(
            RunHandle handle,
            StopReport.Phase phase,
            List<Message> conversation,
            List<ToolSpec> specs,
            List<AgentResult.AgentStep> steps,
            String best,
            int iteration,
            Tally tally,
            int redundantActionCount,
            RunTelemetry telemetry) {
        conversation.add(Message.user(Scratchpad.STEER + WRAP_UP_NOTE));
        LLMRequest request =
                LLMRequest.builder()
                        .messages(conversation)
                        .mediaPolicy(mediaPolicy)
                        .tools(specs)
                        .toolChoice(LLMRequest.ToolChoice.NONE)
                        .temperature(temperature)
                        .build();
        String answer = best;
        try {
            LLMResponse response = chatObserved(request, iteration, telemetry);
            tally.add(response);
            if (response.getContent() != null && !response.getContent().isBlank())
                answer = response.getContent();
        } catch (BudgetExceeded exhausted) {
            // there is no budget for the last call: what the agent had stands
        }
        return buildWrappedUpResult(
                handle,
                phase,
                steps,
                answer,
                best,
                iteration,
                tally.usage(),
                redundantActionCount,
                true);
    }

    /** The usage so far plus one more call. */
    private static AgentResult.Usage withCall(AgentResult.Usage before, LLMResponse response) {
        LLMResponse.TokenUsage u = response.getTokenUsage();
        java.math.BigDecimal cost = before.getCost();
        boolean estimated = before.isEstimated();
        if (response.getMetadata() != null) {
            if (Boolean.TRUE.equals(response.getMetadata().get(BudgetedLLMClient.ESTIMATED)))
                estimated = true;
            if (response.getMetadata().get(BudgetedLLMClient.COST)
                    instanceof java.math.BigDecimal c) cost = cost == null ? c : cost.add(c);
        }
        return new AgentResult.Usage(
                before.getLlmCalls() + 1,
                before.getPromptTokens() + (u == null ? 0 : u.getPromptTokens()),
                before.getCompletionTokens() + (u == null ? 0 : u.getCompletionTokens()),
                before.getTotalTokens() + (u == null ? 0 : u.getTotalTokens()),
                estimated,
                cost);
    }

    private AgentResult buildWrappedUpResult(
            RunHandle handle,
            StopReport.Phase phase,
            List<AgentResult.AgentStep> steps,
            String answer,
            String bestSoFar,
            int iteration,
            AgentResult.Usage usage,
            int redundantActionCount,
            boolean protocolFollowed) {
        logger.info("Agent run wrapped up after {} iteration(s)", iteration);
        notifyWrappedUp();
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer(
                                answer == null || answer.isBlank()
                                        ? (bestSoFar == null ? "" : bestSoFar)
                                        : answer)
                        .steps(steps)
                        .iterations(iteration)
                        .completed(false)
                        .stop(stopReport(handle, StopReport.Kind.WRAP_UP, phase, bestSoFar, steps))
                        .confidence(ConfidenceScore.low("Run wrapped up early"))
                        .uncertaintyDetected(true)
                        .uncertaintyReason("Run wrapped up early")
                        .usage(usage)
                        .redundantActionCount(redundantActionCount)
                        .protocolFollowed(protocolFollowed)
                        .build();
        auditLogger.logAgentDecision(
                AuditEvent.builder().sessionId(sessionId).agentResult(result).build());
        return result;
    }

    /**
     * What one run measures about its calls: the statistics that go on its result, and the events
     * its listeners hear.
     */
    private final class RunTelemetry {
        private final StatsAccumulator stats = new StatsAccumulator();

        void tool(ToolCallEvent event) {
            stats.onToolCall(event);
            notifyToolCall(event);
        }

        void model(ModelCallEvent event) {
            stats.onModelCall(event);
            notifyModelCall(event);
        }

        RunStats snapshot() {
            return stats.snapshot();
        }

        private final Map<String, io.github.llm4j.grounding.Citation> sources =
                new java.util.LinkedHashMap<>();

        /** Remembers the sources of one answer; a URL seen again keeps its first entry. */
        synchronized void sources(LLMResponse response) {
            for (io.github.llm4j.grounding.Citation c : response.getCitations())
                sources.putIfAbsent(c.url(), c);
        }

        /** The run's sources, numbered from 1 in order of first appearance, without spans. */
        synchronized List<io.github.llm4j.grounding.Citation> citations() {
            List<io.github.llm4j.grounding.Citation> out = new ArrayList<>();
            for (io.github.llm4j.grounding.Citation c : sources.values())
                out.add(
                        new io.github.llm4j.grounding.Citation(
                                out.size() + 1, c.url(), c.title(), c.snippet(), List.of()));
            return out;
        }
    }

    /** The loop on the text protocol: the model writes a JSON block that the agent parses. */
    private AgentResult runText(
            String question, List<Media> media, RunTelemetry telemetry, RunHandle handle) {

        // If question starts with "VOICE:" (or similar marker), we could infer?
        // But better to have explicit methods.

        List<AgentResult.AgentStep> steps = new ArrayList<>();
        Scratchpad scratchpad = new Scratchpad(question);
        ContextManager contextManager = newContextManager(List.of());

        Set<String> actionHistory = new HashSet<>();
        AtomicInteger redundantActionCount = new AtomicInteger(0);
        int llmCallCount = 0;
        int totalPromptTokens = 0;
        int totalCompletionTokens = 0;
        int totalTokens = 0;
        boolean usageEstimated = false;
        java.math.BigDecimal totalCost = null;
        String lastThought = null;
        String lastObservation = null;
        boolean protocolFollowed = true;
        int sentBack = 0;

        for (int i = 0; i < maxIterations; i++) {
            logger.debug("Agent iteration {}/{}", i + 1, maxIterations);
            RunHandle.Signal signal = checkpoint(handle);
            if (signal != RunHandle.Signal.GO) {
                AgentResult.Usage usageNow =
                        new AgentResult.Usage(
                                llmCallCount,
                                totalPromptTokens,
                                totalCompletionTokens,
                                totalTokens,
                                usageEstimated,
                                totalCost);
                String best = lastThought != null ? lastThought : lastObservation;
                StopReport.Phase phase = phaseAtCheckpoint(null, i, steps);
                if (signal == RunHandle.Signal.CANCEL) {
                    return buildCancelledResult(
                            handle,
                            phase,
                            steps,
                            best,
                            i,
                            usageNow,
                            redundantActionCount.get(),
                            protocolFollowed);
                }
                return wrapUpText(
                        handle,
                        phase,
                        media,
                        scratchpad,
                        steps,
                        best,
                        i,
                        usageNow,
                        redundantActionCount.get(),
                        protocolFollowed,
                        telemetry);
            }
            for (String said : steering(handle)) scratchpad.steer(said);

            // ... (request building is the same)
            String context = "";
            if (conversationHistory != null) {
                context +=
                        "Previous conversation history:\n"
                                + conversationHistory.getFormattedHistory()
                                + "\n\n";
            }
            if (semanticMemoryService != null && i == 0) {
                // Only recall on the very first iteration to save embedding tokens/time
                // Use a truncated version of the question to avoid massive embedding queries
                String memoryQuery =
                        question.length() > 500 ? question.substring(0, 500) : question;
                List<String> facts =
                        semanticMemoryService.recallRelevantFacts(
                                memoryQuery, recallTopK, recallMinSimilarity);
                if (!facts.isEmpty()) {
                    context += "Relevant context from user's long-term memory:\n";
                    for (String fact : facts) {
                        context += "- " + fact + "\n";
                    }
                    context += "\n";
                }
            }
            if (contextManager != null) {
                // the system prompt (which lists the tools) and the history are part of the prompt
                // too
                TokenEstimator estimator =
                        tokenEstimator != null
                                ? tokenEstimator
                                : io.github.llm4j.budget.CharsPerTokenEstimator.INSTANCE;
                long overhead =
                        estimator.prompt(
                                LLMRequest.builder()
                                        .addSystemMessage(systemPrompt)
                                        .addMessage(Message.user(context, media))
                                        .mediaPolicy(mediaPolicy)
                                        .build());
                ContextManager.Prepared prepared =
                        contextManager.prepare(scratchpad.messages(), i, overhead);
                if (prepared.changed()) scratchpad.replace(prepared.messages());
                io.github.llm4j.context.CompactionUsage spent = prepared.summarizerUsage();
                if (spent != null) {
                    llmCallCount += spent.calls();
                    totalPromptTokens += (int) spent.promptTokens();
                    totalCompletionTokens += (int) spent.completionTokens();
                    totalTokens += (int) (spent.promptTokens() + spent.completionTokens());
                    if (spent.cost() != null)
                        totalCost = totalCost == null ? spent.cost() : totalCost.add(spent.cost());
                }
            }
            int sent = scratchpad.size();
            String hookNote = modelNote(i, steps);
            LLMRequest request =
                    LLMRequest.builder()
                            .addSystemMessage(systemPrompt)
                            .addMessage(
                                    Message.user(
                                            context
                                                    + scratchpad.render()
                                                    + (hookNote.isEmpty() ? "" : "\n\n" + hookNote),
                                            media))
                            .mediaPolicy(mediaPolicy)
                            .temperature(temperature)
                            .grounding(grounding)
                            .build();
            LLMResponse response;
            try {
                try {
                    response = chatObserved(request, i, telemetry);
                } catch (io.github.llm4j.exception.ContextOverflowException overflow) {
                    // the provider says the prompt is too long: compact harder, once, and try again
                    // once
                    TokenEstimator estimator =
                            tokenEstimator != null
                                    ? tokenEstimator
                                    : io.github.llm4j.budget.CharsPerTokenEstimator.INSTANCE;
                    long overhead =
                            contextManager == null
                                    ? 0
                                    : estimator.prompt(
                                            LLMRequest.builder()
                                                    .addSystemMessage(systemPrompt)
                                                    .addMessage(Message.user(context, media))
                                                    .mediaPolicy(mediaPolicy)
                                                    .build());
                    ContextManager.Prepared again =
                            contextManager == null
                                    ? null
                                    : contextManager.recoverFromOverflow(
                                            scratchpad.messages(), i, overhead);
                    if (again == null || !again.changed()) throw overflow;
                    scratchpad.replace(again.messages());
                    io.github.llm4j.context.CompactionUsage spent = again.summarizerUsage();
                    if (spent != null) {
                        llmCallCount += spent.calls();
                        totalPromptTokens += (int) spent.promptTokens();
                        totalCompletionTokens += (int) spent.completionTokens();
                        totalTokens += (int) (spent.promptTokens() + spent.completionTokens());
                        if (spent.cost() != null)
                            totalCost =
                                    totalCost == null ? spent.cost() : totalCost.add(spent.cost());
                    }
                    sent = scratchpad.size();
                    request =
                            LLMRequest.builder()
                                    .addSystemMessage(systemPrompt)
                                    .addMessage(Message.user(context + scratchpad.render(), media))
                                    .mediaPolicy(mediaPolicy)
                                    .temperature(temperature)
                                    .grounding(grounding)
                                    .build();
                    response = chatObserved(request, i, telemetry);
                }
            } catch (io.github.llm4j.exception.RateLimitException limited) {
                // Too long to wait inline (the HTTP layer already waited out short limits): hand
                // the
                // reset time to the caller instead of retrying or answering half-way.
                throw new io.github.llm4j.ratelimit.RateLimited(
                        limited.infoOrEstimate(
                                java.time.Instant.now(), java.time.Duration.ofSeconds(60)),
                        io.github.llm4j.ratelimit.RateLimited.Reason.PROVIDER_LIMIT);
            } catch (BudgetExceeded exhausted) {
                if (budgetPolicy == BudgetPolicy.FAIL) throw exhausted;
                if (budgetPolicy == BudgetPolicy.SUSPEND && exhausted.resetAt().isPresent()) {
                    throw io.github.llm4j.ratelimit.RateLimited.of(exhausted);
                }
                return buildBudgetExhaustedResult(
                        exhausted,
                        lastThought != null
                                ? lastThought
                                : lastObservation != null ? lastObservation : "",
                        steps,
                        i,
                        new AgentResult.Usage(
                                llmCallCount,
                                totalPromptTokens,
                                totalCompletionTokens,
                                totalTokens,
                                usageEstimated,
                                totalCost),
                        redundantActionCount.get(),
                        protocolFollowed);
            }
            String llmOutput = response.getContent();
            logger.info("=== LLM Response (Iteration {}) ===\n{}", i + 1, llmOutput);

            llmCallCount++;
            LLMResponse.TokenUsage tokenUsage = response.getTokenUsage();
            if (contextManager != null && tokenUsage != null)
                contextManager.reported(tokenUsage.getPromptTokens(), sent);
            if (tokenUsage != null) {
                totalPromptTokens += tokenUsage.getPromptTokens();
                totalCompletionTokens += tokenUsage.getCompletionTokens();
                totalTokens += tokenUsage.getTotalTokens();
            }
            if (response.getMetadata() != null) {
                if (Boolean.TRUE.equals(response.getMetadata().get(BudgetedLLMClient.ESTIMATED)))
                    usageEstimated = true;
                if (response.getMetadata().get(BudgetedLLMClient.COST)
                        instanceof java.math.BigDecimal c) {
                    totalCost = totalCost == null ? c : totalCost.add(c);
                }
            }

            try {
                Map<String, Object> responseJson;
                try {
                    responseJson = parseResponse(llmOutput);
                } catch (Exception e) {
                    // Fallback: If parsing fails, treat the entire output as the final answer.
                    // The model didn't follow the expected response protocol at all here.
                    logger.warn(
                            "Failed to parse JSON, treating output as final answer: {}",
                            e.getMessage());
                    protocolFollowed = false;
                    responseJson = new HashMap<>();
                    responseJson.put("final_answer", llmOutput);
                    responseJson.put(
                            "thought", "The model responded directly without JSON format.");
                }

                if (!responseJson.containsKey("final_answer")
                        && !responseJson.containsKey("action")
                        && !responseJson.containsKey("thought")) {
                    // ("plan" alone is not the protocol: a structured answer may well have a "plan"
                    // field)
                    // A bare JSON payload (e.g. a structured-output reply) is the answer itself.
                    responseJson =
                            new HashMap<>(
                                    Map.of(
                                            "final_answer",
                                            objectMapper.writeValueAsString(responseJson)));
                }

                if (responseJson.containsKey("final_answer")) {
                    String finalAnswer = asAnswerText(responseJson.get("final_answer"));
                    String thought = noteOf(responseJson);
                    Settled settled = settle(finalAnswer, steps, sentBack);
                    if (settled.sendBack() != null) {
                        sentBack++;
                        scratchpad.sentBack(llmOutput, settled.sendBack());
                        continue;
                    }
                    finalAnswer = settled.answer();
                    return processFinalAnswer(
                            question,
                            finalAnswer,
                            thought,
                            steps,
                            i,
                            new AgentResult.Usage(
                                    llmCallCount,
                                    totalPromptTokens,
                                    totalCompletionTokens,
                                    totalTokens,
                                    usageEstimated,
                                    totalCost),
                            redundantActionCount.get(),
                            protocolFollowed);
                }

                String thought = noteOf(responseJson);
                String action = (String) responseJson.get("action");
                Object actionInputObj = responseJson.get("action_input");

                String actionInput =
                        (actionInputObj instanceof String)
                                ? (String) actionInputObj
                                : objectMapper.writeValueAsString(actionInputObj);

                logger.info(
                        "Parsed - Thought: {}, Action: {}, ActionInput: {}",
                        thought,
                        action,
                        actionInput);
                if (thought != null) {
                    notifyThought(thought);
                    lastThought = thought;
                }
                if (action != null) notifyAction(action, actionInput);

                if (action == null || action.isEmpty()) {
                    scratchpad.noAction(llmOutput);
                    continue;
                }

                ActionExecution execution =
                        executeAction(
                                action,
                                actionInput,
                                actionHistory,
                                thought,
                                redundantActionCount,
                                telemetry,
                                i);
                String observation = execution.observation();
                lastObservation = observation;

                AgentResult.AgentStep step =
                        new AgentResult.AgentStep(
                                thought, action, actionInput, observation, execution.outcome());
                steps.add(step);

                scratchpad.step(thought, action, actionInput, observation);

            } catch (AgentInterrupt interrupt) {
                throw interrupt;
            } catch (Exception e) {
                logger.error("Critical error in agent loop: {}", e.getMessage(), e);
                scratchpad.error(llmOutput, e.getMessage());
            }
        }
        return buildFailureResult(
                steps,
                new AgentResult.Usage(
                        llmCallCount,
                        totalPromptTokens,
                        totalCompletionTokens,
                        totalTokens,
                        usageEstimated,
                        totalCost),
                redundantActionCount.get(),
                protocolFollowed);
    }

    /** The tools as offered to a model that supports native tool calling. */
    private List<ToolSpec> toolSpecs() {
        List<ToolSpec> specs = new ArrayList<>();
        for (Tool tool : tools.values()) {
            specs.add(
                    new ToolSpec(
                            tool.getName(), tool.getDescription(), tool.getParametersSchema()));
        }
        return specs;
    }

    /**
     * What a tool with no declared parameters is sent as: a free-form {@code input} string, which
     * may hold a JSON object.
     */
    private static Map<String, Object> unwrapFreeForm(Tool tool, Map<String, Object> args) {
        Object declared = tool.getParametersSchema().get("properties");
        boolean none = !(declared instanceof Map<?, ?> m) || m.isEmpty();
        if (!none || args.size() != 1 || !(args.get("input") instanceof String text)) return args;
        String t = text.trim();
        if (!t.startsWith("{")) return args;
        try {
            return objectMapper.readValue(t, new TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException notJson) {
            return args;
        }
    }

    /** Running totals of a run, shared by the loop's exits. */
    private static final class Tally {
        int calls;
        int prompt;
        int completion;
        int total;
        boolean estimated;
        java.math.BigDecimal cost;

        void add(LLMResponse response) {
            calls++;
            LLMResponse.TokenUsage u = response.getTokenUsage();
            if (u != null) {
                prompt += u.getPromptTokens();
                completion += u.getCompletionTokens();
                total += u.getTotalTokens();
            }
            if (response.getMetadata() != null) {
                if (Boolean.TRUE.equals(response.getMetadata().get(BudgetedLLMClient.ESTIMATED)))
                    estimated = true;
                if (response.getMetadata().get(BudgetedLLMClient.COST)
                        instanceof java.math.BigDecimal c) cost = cost == null ? c : cost.add(c);
            }
        }

        /** Model calls a compaction strategy made on the agent's behalf (a summary). */
        void add(io.github.llm4j.context.CompactionUsage u) {
            if (u == null) return;
            calls += u.calls();
            prompt += (int) u.promptTokens();
            completion += (int) u.completionTokens();
            total += (int) (u.promptTokens() + u.completionTokens());
            if (u.cost() != null) cost = cost == null ? u.cost() : cost.add(u.cost());
        }

        AgentResult.Usage usage() {
            return new AgentResult.Usage(calls, prompt, completion, total, estimated, cost);
        }
    }

    /**
     * The loop on native tool calling: the model gets the tools as definitions and answers with
     * tool calls; each result goes back as a tool message, and a reply with no tool calls is the
     * final answer. Approvals, budgets, rate limits, duplicate blocking, listeners, audit and the
     * result are the same as on the text protocol.
     */
    private AgentResult runNative(
            String question, List<Media> media, RunTelemetry telemetry, RunHandle handle) {
        List<AgentResult.AgentStep> steps = new ArrayList<>();
        Set<String> actionHistory = new HashSet<>();
        AtomicInteger redundantActionCount = new AtomicInteger(0);
        Tally tally = new Tally();
        String lastThought = null;
        String lastObservation = null;
        int callNumber = 0;
        int sentBack = 0;

        String context = "";
        if (conversationHistory != null) {
            context +=
                    "Previous conversation history:\n"
                            + conversationHistory.getFormattedHistory()
                            + "\n\n";
        }
        if (semanticMemoryService != null) {
            String memoryQuery = question.length() > 500 ? question.substring(0, 500) : question;
            List<String> facts =
                    semanticMemoryService.recallRelevantFacts(
                            memoryQuery, recallTopK, recallMinSimilarity);
            if (!facts.isEmpty()) {
                context += "Relevant context from user's long-term memory:\n";
                for (String fact : facts) context += "- " + fact + "\n";
                context += "\n";
            }
        }
        List<Message> conversation = new ArrayList<>();
        conversation.add(Message.system(nativePrompt));
        conversation.add(Message.user(context + question, media));
        List<ToolSpec> specs = toolSpecs();
        ContextManager contextManager = newContextManager(specs);
        StopReport.Phase abortedIn =
                null; // set when a steer or wrap-up closed a streaming call, so a stop right after
        // says where it happened

        for (int i = 0; i < maxIterations; i++) {
            logger.debug("Agent iteration {}/{} (native tool calling)", i + 1, maxIterations);
            RunHandle.Signal signal = checkpoint(handle);
            StopReport.Phase phase = phaseAtCheckpoint(abortedIn, i, steps);
            abortedIn = null;
            if (signal == RunHandle.Signal.CANCEL) {
                return buildCancelledResult(
                        handle,
                        phase,
                        steps,
                        lastThought != null ? lastThought : lastObservation,
                        i,
                        tally.usage(),
                        redundantActionCount.get(),
                        true);
            }
            if (signal == RunHandle.Signal.WRAP_UP) {
                return wrapUpNative(
                        handle,
                        phase,
                        conversation,
                        specs,
                        steps,
                        lastThought != null ? lastThought : lastObservation,
                        i,
                        tally,
                        redundantActionCount.get(),
                        telemetry);
            }
            for (String said : steering(handle))
                conversation.add(Message.user(Scratchpad.STEER + said));
            if (contextManager != null) {
                ContextManager.Prepared prepared = contextManager.prepare(conversation, i);
                if (prepared.changed()) conversation = new ArrayList<>(prepared.messages());
                tally.add(prepared.summarizerUsage());
            }
            int sent = conversation.size();
            String hookNote = modelNote(i, steps);
            LLMRequest request =
                    LLMRequest.builder()
                            .messages(withNote(conversation, hookNote))
                            .mediaPolicy(mediaPolicy)
                            .tools(specs)
                            .temperature(temperature)
                            .grounding(grounding)
                            .reasoning(streaming && reasoning)
                            .promptCache(promptCache(conversation, i))
                            .build();
            LLMResponse response;
            try {
                try {
                    response = modelCall(request, i, telemetry, handle);
                } catch (io.github.llm4j.exception.ContextOverflowException overflow) {
                    // the provider says the prompt is too long: compact harder, once, and try again
                    // once
                    ContextManager.Prepared again =
                            contextManager == null
                                    ? null
                                    : contextManager.recoverFromOverflow(conversation, i, 0);
                    if (again == null || !again.changed()) throw overflow;
                    tally.add(again.summarizerUsage());
                    conversation = new ArrayList<>(again.messages());
                    sent = conversation.size();
                    request =
                            LLMRequest.builder()
                                    .messages(withNote(conversation, hookNote))
                                    .mediaPolicy(mediaPolicy)
                                    .tools(specs)
                                    .temperature(temperature)
                                    .grounding(grounding)
                                    .reasoning(streaming && reasoning)
                                    .promptCache(promptCache(conversation, i))
                                    .build();
                    response = modelCall(request, i, telemetry, handle);
                }
            } catch (io.github.llm4j.exception.RateLimitException limited) {
                throw new io.github.llm4j.ratelimit.RateLimited(
                        limited.infoOrEstimate(
                                java.time.Instant.now(), java.time.Duration.ofSeconds(60)),
                        io.github.llm4j.ratelimit.RateLimited.Reason.PROVIDER_LIMIT);
            } catch (BudgetExceeded exhausted) {
                if (budgetPolicy == BudgetPolicy.FAIL) throw exhausted;
                if (budgetPolicy == BudgetPolicy.SUSPEND && exhausted.resetAt().isPresent()) {
                    throw io.github.llm4j.ratelimit.RateLimited.of(exhausted);
                }
                return buildBudgetExhaustedResult(
                        exhausted,
                        lastThought != null
                                ? lastThought
                                : lastObservation != null ? lastObservation : "",
                        steps,
                        i,
                        tally.usage(),
                        redundantActionCount.get(),
                        true);
            }
            if (response.getMetadata().containsKey(StreamedReply.INTERRUPTED)) {
                // a steer or cancel closed the call. What the model had said so far stays in the
                // conversation; half a tool call does not.
                // The checkpoint at the top of the loop then ends the run (cancel) or delivers the
                // steering (steer).
                tally.add(response);
                if (!response.getContent().isBlank())
                    conversation.add(Message.assistant(response.getContent()));
                abortedIn = StopReport.Phase.MODEL_CALL;
                continue;
            }
            tally.add(response);
            if (contextManager != null && response.getTokenUsage() != null) {
                contextManager.reported(response.getTokenUsage().getPromptTokens(), sent);
            }
            String text = response.getContent() == null ? "" : response.getContent();
            logger.info(
                    "=== LLM Response (Iteration {}) ===\n{}{}",
                    i + 1,
                    text,
                    response.hasToolCalls()
                            ? "\n[tool calls: " + response.getToolCalls().size() + "]"
                            : "");

            if (response.getMetadata().get(StreamedReply.MALFORMED) instanceof List<?> broken
                    && !broken.isEmpty()) {
                // a call's arguments were cut off or not JSON: nothing from this turn runs (the
                // calls that did parse are dropped with it,
                // so the model writes them all again); say so, and let the model try again
                if (!text.isBlank()) conversation.add(Message.assistant(text));
                conversation.add(
                        Message.user(
                                "Your call to "
                                        + String.join(
                                                ", ", broken.stream().map(String::valueOf).toList())
                                        + " could not be read: its arguments were cut off or not valid JSON. Call it again."));
                continue;
            }

            if (!response.hasToolCalls()) {
                if (text.isBlank()) {
                    // an empty reply is not an answer: say so and let the model try again (this
                    // counts as an iteration)
                    conversation.add(
                            Message.user(
                                    "Your last reply was empty. Call a tool, or give your final answer."));
                    continue;
                }
                Settled settled = settle(text, steps, sentBack);
                if (settled.sendBack() != null) {
                    sentBack++;
                    conversation.add(Message.assistant(text));
                    conversation.add(Message.user(Scratchpad.SETTLE + settled.sendBack()));
                    continue;
                }
                return processFinalAnswer(
                        question,
                        settled.answer(),
                        null,
                        steps,
                        i,
                        tally.usage(),
                        redundantActionCount.get(),
                        true);
            }

            String thought = text.isBlank() ? null : text.trim();
            if (thought != null) {
                notifyThought(thought);
                lastThought = thought;
            }
            List<ToolCall> calls = new ArrayList<>();
            for (ToolCall c : response.getToolCalls())
                calls.add(
                        c.id() == null || c.id().isBlank()
                                ? c.withId("call_" + (++callNumber))
                                : c);
            conversation.add(Message.assistantToolCalls(text, calls, response.getProviderData()));

            boolean firstCall = true;
            for (ToolCall call : calls) {
                if (!firstCall && checkpoint(handle) == RunHandle.Signal.CANCEL) {
                    // cancelled between the calls of one turn: the rest are not run, and the run
                    // ends here. (A wrap-up waits for the end of the
                    // turn: the conversation cannot take another message while calls of this one
                    // still lack their results.)
                    return buildCancelledResult(
                            handle,
                            StopReport.Phase.BETWEEN_TOOLS,
                            steps,
                            lastObservation,
                            i + 1,
                            tally.usage(),
                            redundantActionCount.get(),
                            true);
                }
                firstCall = false;
                Tool tool = tools.get(call.name().toLowerCase());
                Map<String, Object> args =
                        tool == null ? call.arguments() : unwrapFreeForm(tool, call.arguments());
                String actionInput;
                try {
                    actionInput = objectMapper.writeValueAsString(args);
                } catch (JsonProcessingException e) {
                    actionInput = String.valueOf(args);
                }
                notifyAction(call.name(), actionInput);
                ActionExecution execution =
                        executeAction(
                                call.name(),
                                actionInput,
                                actionHistory,
                                thought,
                                redundantActionCount,
                                telemetry,
                                i);
                lastObservation = execution.observation();
                steps.add(
                        new AgentResult.AgentStep(
                                thought,
                                call.name(),
                                actionInput,
                                execution.observation(),
                                execution.outcome()));
                conversation.add(
                        Message.toolResult(call.id(), call.name(), execution.observation()));
                thought = null; // the model's note belongs to the first call of the turn
            }
        }
        return buildFailureResult(steps, tally.usage(), redundantActionCount.get(), true);
    }

    /**
     * Models asked for structured output often put a JSON object (rather than a string) in {@code
     * final_answer}; keep it as JSON text instead of failing the iteration.
     */
    private static String asAnswerText(Object finalAnswer) throws JsonProcessingException {
        if (finalAnswer == null) return "";
        if (finalAnswer instanceof String text) return text;
        return objectMapper.writeValueAsString(finalAnswer);
    }

    /**
     * The model's note on its next step. The prompt asks for {@code "plan"}: asking current Claude
     * models (Opus 5.5 and later) to fill in a {@code "thought"} field is refused as reasoning
     * extraction. {@code "thought"} is still read, for older prompts and models.
     */
    private static String noteOf(Map<String, Object> response) {
        Object note = response.containsKey("plan") ? response.get("plan") : response.get("thought");
        return note == null ? null : String.valueOf(note);
    }

    private Map<String, Object> parseResponse(String llmOutput) throws Exception {
        Matcher jsonMatcher = JSON_PATTERN.matcher(llmOutput);
        if (jsonMatcher.find()) {
            String jsonBlock = jsonMatcher.group(1);
            return objectMapper.readValue(jsonBlock, new TypeReference<>() {});
        }

        // A bare JSON object that follows the protocol (no fence)
        String trimmed = llmOutput.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                Map<String, Object> bare =
                        objectMapper.readValue(trimmed, new TypeReference<>() {});
                if (bare.containsKey("action") || bare.containsKey("final_answer")) return bare;
            } catch (JsonProcessingException notProtocolJson) {
                // fall through to the line formats
            }
        }

        // Fallback for backward compatibility with old tests
        Map<String, Object> map = new HashMap<>();
        Matcher finalAnswerMatcher = FINAL_ANSWER_PATTERN.matcher(llmOutput);
        if (finalAnswerMatcher.find()) {
            map.put("thought", extractPattern(THOUGHT_PATTERN, llmOutput));
            map.put("final_answer", finalAnswerMatcher.group(1).trim());
            return map;
        }

        Matcher actionMatcher = ACTION_PATTERN.matcher(llmOutput);
        if (actionMatcher.find()) {
            map.put("thought", extractPattern(THOUGHT_PATTERN, llmOutput));
            map.put("action", actionMatcher.group(1).trim());
            map.put("action_input", extractPattern(ACTION_INPUT_PATTERN, llmOutput));
            return map;
        }

        throw new Exception("No valid JSON block or legacy format found in LLM output.");
    }

    /**
     * Pairs a step's observation text with what actually happened, and with what was measured about
     * the call.
     */
    private record ActionExecution(
            String observation,
            AgentResult.StepOutcome outcome,
            long durationMillis,
            long approvalMillis,
            boolean softFailure,
            ErrorCategory category,
            String errorType) {

        ActionExecution(String observation, AgentResult.StepOutcome outcome) {
            this(observation, outcome, 0, 0, false, null, null);
        }
    }

    /**
     * One model call, timed and reported: an event for an answer and for a failure alike, and a
     * failure still propagates exactly as it would have. The summariser of a compaction strategy
     * has its own client and is not a call of the run (its usage is reported with the compaction).
     */
    private LLMResponse chatObserved(LLMRequest request, int iteration, RunTelemetry telemetry) {
        return observed(request, iteration, telemetry, () -> llmClient.chat(request));
    }

    /**
     * The model call as the loop makes it: streamed and put back together when streaming is on,
     * otherwise whole.
     */
    private LLMResponse modelCall(
            LLMRequest request, int iteration, RunTelemetry telemetry, RunHandle handle) {
        if (!streaming) return chatObserved(request, iteration, telemetry);
        return observed(
                request,
                iteration,
                telemetry,
                () ->
                        StreamedReply.read(
                                llmClient.chatStream(request),
                                handle,
                                new StreamedReply.Sink() {
                                    public void reasoning(String piece) {
                                        notifyReasoningDelta(piece);
                                    }

                                    public void text(String piece) {
                                        notifyTextDelta(piece);
                                    }

                                    public void toolCallStarted(String name) {
                                        notifyToolCallStarted(name);
                                    }
                                }));
    }

    private LLMResponse observed(
            LLMRequest request,
            int iteration,
            RunTelemetry telemetry,
            java.util.function.Supplier<LLMResponse> call) {
        java.time.Instant startedAt = clock.instant();
        long started = clock.millis();
        ModelCallEvent.Builder event =
                ModelCallEvent.builder()
                        .iteration(iteration)
                        .requestedModel(request.getModel())
                        .startedAt(startedAt);
        LLMResponse response;
        CallTrace.begin();
        try {
            response = call.get();
        } catch (RuntimeException e) {
            long duration = Math.max(0, clock.millis() - started);
            telemetry.model(
                    traced(event, duration, CallTrace.end())
                            .failed(ErrorCategory.of(e), e.getClass().getSimpleName())
                            .build());
            throw e;
        } catch (Error e) {
            CallTrace.end();
            throw e;
        }
        long duration = Math.max(0, clock.millis() - started);
        traced(event, duration, CallTrace.end());
        if (response != null) {
            telemetry.sources(response);
            event.model(response.getModel())
                    .finishReason(response.getFinishReason())
                    .toolCallsRequested(response.getToolCalls().size())
                    .searches(
                            response.getSearches() == null ? null : response.getSearches().count())
                    .citations(response.getCitations().size());
            LLMResponse.TokenUsage usage = response.getTokenUsage();
            if (usage != null)
                event.promptTokens(usage.getPromptTokens())
                        .completionTokens(usage.getCompletionTokens())
                        .totalTokens(usage.getTotalTokens());
            Map<String, Object> meta = response.getMetadata();
            if (meta != null) {
                event.usageEstimated(Boolean.TRUE.equals(meta.get(BudgetedLLMClient.ESTIMATED)));
                if (meta.get(BudgetedLLMClient.COST) instanceof java.math.BigDecimal cost)
                    event.cost(cost);
            }
        }
        telemetry.model(event.build());
        return response;
    }

    /**
     * Puts the duration and what the layers below reported on the event; the wait can never exceed
     * the time the agent saw.
     */
    private static ModelCallEvent.Builder traced(
            ModelCallEvent.Builder event, long duration, CallTrace.Totals t) {
        return event.durationMillis(duration)
                .attempts(t.attempts())
                .waitedMillis(Math.min(t.waitedMillis(), duration))
                .failovers(t.failovers());
    }

    /**
     * Runs one action and reports it: one {@link ToolCallEvent} for whatever happened, a deliberate
     * interrupt excepted.
     */
    private ActionExecution executeAction(
            String action,
            String actionInput,
            Set<String> actionHistory,
            String thought,
            AtomicInteger redundantActionCount,
            RunTelemetry telemetry,
            int iteration) {
        java.time.Instant startedAt = clock.instant();
        ActionExecution x =
                performAction(action, actionInput, actionHistory, thought, redundantActionCount);
        ToolOutcome outcome = toolOutcome(x.outcome());
        ToolCallEvent.Builder event =
                ToolCallEvent.builder()
                        .iteration(iteration)
                        .tool(action)
                        .startedAt(startedAt)
                        .durationMillis(x.durationMillis())
                        .approvalMillis(x.approvalMillis())
                        .argumentChars(actionInput == null ? 0 : actionInput.length())
                        .resultChars(x.observation() == null ? 0 : x.observation().length());
        if (outcome == ToolOutcome.EXECUTED) {
            if (x.softFailure()) event.softFailure(x.category());
        } else {
            event.outcome(
                    outcome,
                    x.category() != null ? x.category() : outcome.defaultCategory(),
                    x.errorType());
        }
        telemetry.tool(event.build());
        return x;
    }

    private ActionExecution performAction(
            String action,
            String actionInput,
            Set<String> actionHistory,
            String thought,
            AtomicInteger redundantActionCount) {
        String actionKey = action + ":" + (actionInput != null ? actionInput : "");
        if (actionHistory.contains(actionKey)) {
            logger.warn("Loop detected: {}", actionKey);
            redundantActionCount.incrementAndGet();
            return new ActionExecution(
                    "Error: You have already taken this action with this input. Please try a different approach.",
                    AgentResult.StepOutcome.DUPLICATE_BLOCKED);
        }
        actionHistory.add(actionKey);

        Tool tool = tools.get(action.toLowerCase());
        if (tool == null) {
            logger.warn("Unknown tool: {}", action);
            return new ActionExecution(
                    "Error: Unknown tool '"
                            + action
                            + "'. Available tools: "
                            + String.join(", ", tools.keySet()),
                    AgentResult.StepOutcome.UNKNOWN_TOOL);
        }

        long approvalMillis = 0;
        long executeStarted = -1;
        try {
            logger.debug("Executing tool '{}' with input: {}", action, actionInput);
            Map<String, Object> args;
            if (actionInput != null && !actionInput.trim().isEmpty()) {
                try {
                    args = objectMapper.readValue(actionInput, new TypeReference<>() {});
                } catch (JsonProcessingException e) {
                    args = Map.of("input", actionInput); // Fallback for raw string
                }
            } else {
                args = new HashMap<>();
            }

            // ── Checks on the arguments, before anyone is asked to approve them ─────────
            if (validateToolArguments) {
                String problems = ArgumentCheck.problems(tool.getParametersSchema(), args);
                if (problems != null) {
                    return rejectedByHook(
                            action,
                            "the arguments do not fit the tool: "
                                    + problems
                                    + ". Write the call again.",
                            ErrorCategory.INVALID_ARGUMENTS);
                }
            }
            for (ToolHook hook : toolHooks) {
                ToolHook.Decision decision;
                try {
                    decision = hook.beforeCall(action, args);
                } catch (RuntimeException e) {
                    logger.error(
                            "Tool hook {} failed on '{}': {}",
                            hook.getClass().getSimpleName(),
                            action,
                            e.toString());
                    return rejectedByHook(
                            action,
                            "a check on this call could not be completed, so it was not run.",
                            ErrorCategory.OTHER);
                }
                if (decision == null || decision.kind() == ToolHook.Decision.Kind.ALLOW) continue;
                if (decision.kind() == ToolHook.Decision.Kind.REJECT)
                    return rejectedByHook(action, decision.message(), decision.category());
                args = new HashMap<>(decision.arguments());
            }

            // ── Human-in-the-Loop approval gate ──────────────────────────────
            if (tool.requiresApproval(args)) {
                notifyApprovalRequired(action, args, thought);
                if (approvalCallback == null) {
                    logger.warn(
                            "Tool '{}' requires approval but no ApprovalCallback is set. Blocking.",
                            action);
                    return new ActionExecution(
                            "Error: Action '"
                                    + action
                                    + "' requires human approval, but no ApprovalCallback is configured."
                                    + " Add one via ReActAgent.Builder#approvalCallback().",
                            AgentResult.StepOutcome.APPROVAL_UNAVAILABLE);
                }
                long asked = clock.millis();
                boolean approved =
                        approvalCallback.approve(action, args, thought != null ? thought : "");
                approvalMillis = Math.max(0, clock.millis() - asked);
                if (!approved) {
                    logger.info("Human rejected action '{}'. Feeding back to agent.", action);
                    return new ActionExecution(
                            "Observation: A human supervisor rejected this action. "
                                    + "Do not attempt it again. Choose a different approach to accomplish the goal.",
                            AgentResult.StepOutcome.REJECTED_BY_HUMAN,
                            0,
                            approvalMillis,
                            false,
                            null,
                            null);
                }
                logger.info("Human approved action '{}'.", action);
            }
            // ─────────────────────────────────────────────────────────────────

            executeStarted = clock.millis();
            String observation = tool.execute(args);
            long durationMillis = Math.max(0, clock.millis() - executeStarted);
            for (ToolHook hook : toolHooks) {
                try {
                    String shown = hook.afterCall(action, args, observation);
                    observation = shown == null ? "" : shown;
                } catch (RuntimeException e) {
                    logger.error(
                            "Tool hook {} failed on the result of '{}': {}",
                            hook.getClass().getSimpleName(),
                            action,
                            e.toString());
                    observation =
                            "Error: the result was withheld because a check on it could not be completed.";
                    break;
                }
            }
            logger.info("Tool '{}' returned observation: {}", action, observation);
            try {
                auditLogger.logToolExecution(
                        sessionId,
                        action,
                        String.valueOf(args),
                        observation,
                        java.time.Instant.now());
            } catch (RuntimeException auditFailure) {
                logger.warn(
                        "Audit logging of tool '{}' failed: {}", action, auditFailure.getMessage());
            }
            notifyObservation(observation);
            boolean soft = readsAsFailure(tool, observation);
            return new ActionExecution(
                    observation,
                    AgentResult.StepOutcome.EXECUTED,
                    durationMillis,
                    approvalMillis,
                    soft,
                    soft ? ToolResults.categoryOf(observation) : null,
                    null);
        } catch (AgentInterrupt interrupt) {
            throw interrupt; // a deliberate stop (e.g. waiting for a human) is never a tool error
        } catch (Exception e) {
            logger.error("Error executing tool {}: {}", action, e.getMessage(), e);
            long durationMillis =
                    executeStarted < 0 ? 0 : Math.max(0, clock.millis() - executeStarted);
            return new ActionExecution(
                    "Error executing tool: " + e.getMessage(),
                    AgentResult.StepOutcome.EXECUTION_ERROR,
                    durationMillis,
                    approvalMillis,
                    false,
                    ErrorCategory.of(e),
                    e.getClass().getSimpleName());
        }
    }

    /**
     * A call refused before it ran: the model is shown the reason as the result, and listeners are
     * told.
     */
    private ActionExecution rejectedByHook(String action, String message, ErrorCategory category) {
        String shown = "Error: the call to '" + action + "' was not run: " + message;
        notifyToolRejected(action, shown);
        return new ActionExecution(
                shown, AgentResult.StepOutcome.REJECTED_BY_HOOK, 0, 0, false, category, "ToolHook");
    }

    /**
     * The telemetry name for a step outcome; a switch with no default, so a new outcome cannot be
     * added without deciding what it is called here.
     */
    private static ToolOutcome toolOutcome(AgentResult.StepOutcome outcome) {
        return switch (outcome) {
            case EXECUTED -> ToolOutcome.EXECUTED;
            case UNKNOWN_TOOL -> ToolOutcome.UNKNOWN_TOOL;
            case DUPLICATE_BLOCKED -> ToolOutcome.DUPLICATE_BLOCKED;
            case APPROVAL_UNAVAILABLE -> ToolOutcome.APPROVAL_UNAVAILABLE;
            case REJECTED_BY_HUMAN -> ToolOutcome.REJECTED_BY_HUMAN;
            case REJECTED_BY_HOOK -> ToolOutcome.REJECTED_BY_HOOK;
            case EXECUTION_ERROR -> ToolOutcome.EXECUTION_ERROR;
            case BUDGET_EXHAUSTED -> ToolOutcome.BUDGET_EXHAUSTED;
        };
    }

    /**
     * Whether the tool says its own result is a failure; a tool whose check itself breaks is taken
     * to have succeeded.
     */
    private static boolean readsAsFailure(Tool tool, String observation) {
        try {
            return observation != null && tool.isFailure(observation);
        } catch (RuntimeException e) {
            logger.warn(
                    "Tool '{}' could not tell whether its result is a failure: {}",
                    tool.getName(),
                    e.toString());
            return false;
        }
    }

    private AgentResult processFinalAnswer(
            String question,
            String finalAnswer,
            String thought,
            List<AgentResult.AgentStep> steps,
            int iteration,
            AgentResult.Usage usage,
            int redundantActionCount,
            boolean protocolFollowed) {
        if (thought != null) notifyThought(thought);
        if (conversationHistory != null) {
            conversationHistory.addUserMessage(question);
            conversationHistory.addAssistantMessage(finalAnswer);
        }

        AgentResult result =
                AgentResult.builder()
                        .finalAnswer(finalAnswer)
                        .steps(steps)
                        .iterations(iteration + 1)
                        .completed(true)
                        .confidence(calculateConfidence(steps, iteration + 1, finalAnswer))
                        .usage(usage)
                        .redundantActionCount(redundantActionCount)
                        .protocolFollowed(protocolFollowed)
                        .build();

        auditLogger.logAgentDecision(
                AuditEvent.builder().sessionId(sessionId).agentResult(result).build());

        BiasContext biasContext =
                BiasContext.builder().sessionId(sessionId).taskType("final_answer").build();
        List<BiasEvent> biasEvents = biasMonitor.detectBias(finalAnswer, biasContext);
        if (!biasEvents.isEmpty()) {
            logger.warn("Bias detected in final answer: {} events", biasEvents.size());
            biasEvents.forEach(
                    event ->
                            logger.warn(
                                    "  - {}: {} (severity: {})",
                                    event.getType(),
                                    event.getExplanation(),
                                    event.getSeverity()));
        }
        return result;
    }

    /** The budget ran out mid-task: return the best answer so far, clearly marked. */
    private AgentResult buildBudgetExhaustedResult(
            BudgetExceeded exhausted,
            String bestSoFar,
            List<AgentResult.AgentStep> steps,
            int iteration,
            AgentResult.Usage usage,
            int redundantActionCount,
            boolean protocolFollowed) {
        logger.warn("Agent stopped: {}", exhausted.getMessage());
        List<AgentResult.AgentStep> all = new ArrayList<>(steps);
        all.add(
                new AgentResult.AgentStep(
                        null,
                        null,
                        null,
                        exhausted.getMessage(),
                        AgentResult.StepOutcome.BUDGET_EXHAUSTED));
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer(bestSoFar)
                        .steps(all)
                        .iterations(iteration)
                        .completed(false)
                        .budgetExceeded(exhausted)
                        .confidence(ConfidenceScore.low(exhausted.getMessage()))
                        .uncertaintyDetected(true)
                        .uncertaintyReason(exhausted.getMessage())
                        .usage(usage)
                        .redundantActionCount(redundantActionCount)
                        .protocolFollowed(protocolFollowed)
                        .build();
        auditLogger.logAgentDecision(
                AuditEvent.builder().sessionId(sessionId).agentResult(result).build());
        return result;
    }

    private AgentResult buildFailureResult(
            List<AgentResult.AgentStep> steps,
            AgentResult.Usage usage,
            int redundantActionCount,
            boolean protocolFollowed) {
        logger.warn(
                "Agent reached max iterations ({}) without finding final answer", maxIterations);
        String uncertaintyReason = "Agent reached maximum iterations without certainty";
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("Maximum iterations reached without finding a final answer.")
                        .steps(steps)
                        .iterations(maxIterations)
                        .completed(false)
                        .confidence(ConfidenceScore.low(uncertaintyReason))
                        .uncertaintyDetected(true)
                        .uncertaintyReason(uncertaintyReason)
                        .usage(usage)
                        .redundantActionCount(redundantActionCount)
                        .protocolFollowed(protocolFollowed)
                        .build();
        auditLogger.logAgentDecision(
                AuditEvent.builder().sessionId(sessionId).agentResult(result).build());
        return result;
    }

    // ... (rest of the class remains the same: getTools, extractPattern,
    // resolveSystemPrompt, buildSystemPromptInjections, notify methods,
    // calculateConfidence, toBuilder, builder)

    /**
     * Speaks the given text using the configured TTS provider, with the {@link Builder#ttsLanguage
     * language}, {@link Builder#ttsModel model} and {@link Builder#ttsVoice voice} set on the
     * builder; any not set is left to the provider's own default. The audio is played on this
     * machine only when {@link Builder#autoPlayAudio(boolean)} is on.
     *
     * @param text The text to speak.
     * @return The audio data as byte array, in the provider's format (WAV, MP3, ...).
     */
    public byte[] speak(String text) {
        if (ttsProvider == null) {
            throw new IllegalStateException(
                    "TextToSpeechProvider is not configured for this agent.");
        }
        try {
            TextToSpeechRequest.Builder requestBuilder = TextToSpeechRequest.builder().text(text);

            // Resolve language and model
            if (ttsLanguage != null) {
                // Use LanguageMapper (assuming it's imported or fully qualified)
                String languageCode =
                        io.github.llm4j.util.LanguageMapper.getLanguageCode(ttsLanguage);
                requestBuilder.targetLanguageCode(languageCode);
            }

            // No model or voice set: the provider uses its own default.
            if (ttsModel != null) requestBuilder.model(ttsModel);
            if (ttsVoice != null) requestBuilder.speaker(ttsVoice);

            TextToSpeechRequest request = requestBuilder.build();
            TextToSpeechResponse response = ttsProvider.generateSpeech(request);
            byte[] audioData = response.getAudioData();

            if (autoPlayAudio) {
                AudioPlayer player = audioPlayer != null ? audioPlayer : new JavaAudioPlayer();
                player.play(audioData, this.sessionId);
            }
            return audioData;
        } catch (Exception e) {
            logger.error("Failed to speak text", e);
            throw new RuntimeException("Failed to speak text", e);
        }
    }

    /**
     * Listens to the given audio file and transcribes it using the configured STT provider.
     *
     * @param audioFile The audio file to listen to.
     * @return The transcribed text.
     */
    public String listen(File audioFile) {
        if (sttProvider == null) {
            throw new IllegalStateException(
                    "SpeechToTextProvider is not configured for this agent.");
        }
        TranscriptionRequest request = TranscriptionRequest.builder().build(); // Default request
        TranscriptionResponse response = sttProvider.transcribe(audioFile, request);
        return response.getText();
    }

    public Collection<Tool> getTools() {
        return Collections.unmodifiableCollection(tools.values());
    }

    private String extractPattern(Pattern pattern, String text) {
        if (text == null) return null;
        Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return null;
    }

    private String resolveSystemPrompt(Builder builder) {
        // ... (same)
        if (builder.systemPrompt != null) {
            return builder.systemPrompt;
        }
        String injected = resolveTemplatedPrompt(builder);
        if (builder.instructions != null && !builder.instructions.isBlank()) {
            return builder.instructions.trim() + "\n\n" + injected;
        }
        return injected;
    }

    private String resolveTemplatedPrompt(Builder builder) {
        String baseTemplate = DEFAULT_SYSTEM_PROMPT;
        if (builder.promptRegistry != null && builder.systemPromptId != null) {
            Optional<PromptTemplate> template = builder.promptRegistry.get(builder.systemPromptId);
            if (template.isPresent()) {
                baseTemplate = template.get().getTemplate();
            } else {
                logger.warn(
                        "System prompt ID '{}' not found in registry. Using default.",
                        builder.systemPromptId);
            }
        }
        return buildSystemPromptInjections(baseTemplate);
    }

    private String buildSystemPromptInjections(String baseTemplate) {
        // ... (same)
        StringBuilder prompt = new StringBuilder();
        if (persona != null) {
            prompt.append(persona.toSystemPromptAddition()).append("\n\n");
        }
        if (!skills.isEmpty()) {
            prompt.append("## Skills\n\n");
            for (AgentSkill skill : skills) {
                prompt.append(skill.toSystemPromptSection()).append("\n\n");
            }
        }
        StringBuilder toolDescriptions = new StringBuilder();
        List<String> toolNames = new ArrayList<>();
        for (Tool tool : tools.values()) {
            toolDescriptions
                    .append("- ")
                    .append(tool.getName())
                    .append(": ")
                    .append(tool.getDescription())
                    .append("\n");
            toolNames.add(tool.getName());
        }
        prompt.append(
                baseTemplate
                        .replace("{tool_descriptions}", toolDescriptions.toString())
                        .replace("{tool_names}", String.join(", ", toolNames)));
        return prompt.toString();
    }

    private void notifyToolRejected(String toolName, String message) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onToolRejected(toolName, message);
            } catch (Exception e) {
                logger.error("Error in listener onToolRejected", e);
            }
        }
    }

    private void notifyReasoningDelta(String piece) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onReasoningDelta(piece);
            } catch (Exception e) {
                logger.error("Error in listener onReasoningDelta", e);
            }
        }
    }

    private void notifyTextDelta(String piece) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onTextDelta(piece);
            } catch (Exception e) {
                logger.error("Error in listener onTextDelta", e);
            }
        }
    }

    private void notifyToolCallStarted(String name) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onToolCallStarted(name);
            } catch (Exception e) {
                logger.error("Error in listener onToolCallStarted", e);
            }
        }
    }

    private void notifySteered(String message) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onSteered(message);
            } catch (Exception e) {
                logger.error("Error in listener onSteered", e);
            }
        }
    }

    private void notifyPaused() {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onPaused();
            } catch (Exception e) {
                logger.error("Error in listener onPaused", e);
            }
        }
    }

    private void notifyResumed() {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onResumed();
            } catch (Exception e) {
                logger.error("Error in listener onResumed", e);
            }
        }
    }

    private void notifyWrappedUp() {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onWrappedUp();
            } catch (Exception e) {
                logger.error("Error in listener onWrappedUp", e);
            }
        }
    }

    private void notifyCancelled() {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onCancelled();
            } catch (Exception e) {
                logger.error("Error in listener onCancelled", e);
            }
        }
    }

    private void notifyThought(String thought) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onThought(thought);
            } catch (Exception e) {
                logger.error("Error in listener onThought", e);
            }
        }
    }

    private void notifyAction(String action, String input) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onAction(action, input);
            } catch (Exception e) {
                logger.error("Error in listener onAction", e);
            }
        }
    }

    private void notifyApprovalRequired(String toolName, Map<String, Object> args, String thought) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onApprovalRequired(toolName, args, thought);
            } catch (Exception e) {
                logger.error("Error in listener onApprovalRequired", e);
            }
        }
    }

    private void notifyContextUsage(ContextUsage usage) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onContextUsage(usage);
            } catch (Exception e) {
                logger.error("Error in listener onContextUsage", e);
            }
        }
    }

    private void notifyCompaction(CompactionEvent event) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onCompaction(event);
            } catch (Exception e) {
                logger.error("Error in listener onCompaction", e);
            }
        }
    }

    private void notifyToolCall(ToolCallEvent event) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onToolCall(event);
            } catch (Exception e) {
                logger.error("Error in listener onToolCall", e);
            }
        }
    }

    private void notifyModelCall(ModelCallEvent event) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onModelCall(event);
            } catch (Exception e) {
                logger.error("Error in listener onModelCall", e);
            }
        }
    }

    private void notifyObservation(String observation) {
        for (AgentEventListener listener : listeners) {
            try {
                listener.onObservation(observation);
            } catch (Exception e) {
                logger.error("Error in listener onObservation", e);
            }
        }
    }

    private static boolean isFailure(AgentResult.StepOutcome outcome) {
        return switch (outcome) {
            case EXECUTION_ERROR, UNKNOWN_TOOL, DUPLICATE_BLOCKED, APPROVAL_UNAVAILABLE -> true;
            default -> false;
        };
    }

    private ConfidenceScore calculateConfidence(
            List<AgentResult.AgentStep> steps, int iterations, String finalAnswer) {
        // ... (same)
        double baseScore = 0.7;
        String reasoning = "Clean execution";
        double iterationRatio = (double) iterations / maxIterations;
        if (iterationRatio > 0.8) {
            baseScore -= 0.3;
            reasoning = "High iteration count (" + iterations + "/" + maxIterations + ")";
        } else if (iterationRatio > 0.5) {
            baseScore -= 0.1;
        }
        // What happened, not what the text says: a tool may legitimately return text that begins
        // "Error".
        long failureCount =
                steps.stream()
                        .filter(step -> step.getOutcome() != null && isFailure(step.getOutcome()))
                        .count();
        if (failureCount > 0) {
            baseScore -= (failureCount * 0.15);
            reasoning = failureCount + " tool failure(s)";
        }
        if (finalAnswer != null) {
            String lowerAnswer = finalAnswer.toLowerCase();
            if (lowerAnswer.contains("i don't know")
                    || lowerAnswer.contains("i'm not sure")
                    || lowerAnswer.contains("cannot determine")
                    || lowerAnswer.contains("insufficient information")) {
                baseScore = 0.1;
                reasoning = "Agent expressed uncertainty";
            }
        }
        baseScore = Math.max(0.0, Math.min(1.0, baseScore));
        return ConfidenceScore.builder().score(baseScore).reasoning(reasoning).build();
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        // ... (same)
        private LLMClient llmClient;
        private Map<String, Tool> tools = new HashMap<>();
        private String systemPrompt;
        private String instructions;
        private int maxIterations = 10;
        private double temperature = 0.7;
        private io.github.llm4j.grounding.Grounding grounding;
        private boolean promptCaching = true;
        private MediaPolicy mediaPolicy = MediaPolicy.defaults();
        private AgentPersona persona;
        private List<AgentSkill> skills = new ArrayList<>();
        private PromptRegistry promptRegistry;
        private String systemPromptId;
        private ConversationHistory conversationHistory;
        private SemanticMemoryService semanticMemoryService;
        private int recallTopK = 5;
        private float recallMinSimilarity = 0.7f;
        private List<AgentEventListener> listeners = new ArrayList<>();
        private AuditLogger auditLogger;
        private String sessionId;
        private BiasMonitor biasMonitor;
        private TextToSpeechProvider ttsProvider;
        private ApprovalCallback approvalCallback;
        private SpeechToTextProvider sttProvider;
        private AudioPlayer audioPlayer;
        private boolean autoPlayAudio;
        private boolean streaming;
        private boolean reasoning;
        private EffectClassifier effectClassifier;
        private List<ToolHook> toolHooks = new ArrayList<>();
        private List<RunHook> runHooks = new ArrayList<>();
        private int maxSettleRetries = 2;
        private boolean validateToolArguments;
        private String ttsLanguage;
        private String ttsModel;
        private String ttsVoice;
        private Budget budget;
        private Integer maxTokensPerCall;
        private BudgetPolicy budgetPolicy = BudgetPolicy.RETURN_PARTIAL;
        private PriceTable priceTable;
        private String budgetModel;
        private TokenEstimator tokenEstimator;
        private java.time.Clock clock;
        private ContextPolicy contextPolicy;
        private Integer contextWindow;
        private ContextWindows contextWindows;
        private ContextCompactor compactor;
        private ToolCalling toolCalling = ToolCalling.AUTO;
        private boolean inheritedPrompt;
        private String inheritedNativePrompt;

        private Builder() {}

        private Builder(ReActAgent agent) {
            this.llmClient = agent.baseClient;
            this.budget = agent.budget;
            this.maxTokensPerCall = agent.maxTokensPerCall;
            this.budgetPolicy = agent.budgetPolicy;
            this.priceTable = agent.priceTable;
            this.budgetModel = agent.budgetModel;
            this.tokenEstimator = agent.tokenEstimator;
            this.clock = agent.clock;
            this.contextPolicy = agent.givenContextPolicy;
            this.contextWindow = agent.givenContextWindow;
            this.contextWindows = agent.givenContextWindows;
            this.compactor = agent.compactor;
            this.tools = new HashMap<>(agent.tools);
            this.systemPrompt = agent.systemPrompt;
            this.maxIterations = agent.maxIterations;
            this.temperature = agent.temperature;
            this.grounding = agent.grounding;
            this.promptCaching = agent.promptCaching;
            this.mediaPolicy = agent.mediaPolicy;
            this.persona = agent.persona;
            this.skills = new ArrayList<>(agent.skills);
            this.promptRegistry = agent.promptRegistry;
            this.systemPromptId = agent.systemPromptId;
            this.conversationHistory = agent.conversationHistory;
            this.semanticMemoryService = agent.semanticMemoryService;
            this.recallTopK = agent.recallTopK;
            this.recallMinSimilarity = agent.recallMinSimilarity;
            this.listeners = new ArrayList<>(agent.listeners);
            this.auditLogger = agent.auditLogger;
            this.sessionId = agent.sessionId;
            this.biasMonitor = agent.biasMonitor;
            this.ttsProvider = agent.ttsProvider;
            this.approvalCallback = agent.approvalCallback;

            this.sttProvider = agent.sttProvider;
            this.audioPlayer = agent.audioPlayer;
            this.autoPlayAudio = agent.autoPlayAudio;
            this.streaming = agent.streaming;
            this.reasoning = agent.reasoning;
            this.effectClassifier = agent.effectClassifier;
            this.toolHooks = new ArrayList<>(agent.toolHooks);
            this.runHooks = new ArrayList<>(agent.runHooks);
            this.maxSettleRetries = agent.maxSettleRetries;
            this.validateToolArguments = agent.validateToolArguments;
            this.ttsLanguage = agent.ttsLanguage;
            this.ttsModel = agent.ttsModel;
            this.ttsVoice = agent.ttsVoice;
            this.toolCalling = agent.toolCalling;
            this.inheritedPrompt = !agent.customPrompt;
            this.inheritedNativePrompt = agent.nativePrompt;
        }

        /** How the agent asks the model to use tools; {@link ToolCalling#AUTO} by default. */
        public Builder toolCalling(ToolCalling mode) {
            this.toolCalling = mode == null ? ToolCalling.AUTO : mode;
            return this;
        }

        /**
         * The clock that times model and tool calls in events and statistics: the system clock by
         * default; a test passes one it controls.
         */
        public Builder clock(java.time.Clock clock) {
            this.clock = clock;
            return this;
        }

        /**
         * When to compact the conversation and how far, and what must never be touched. Without a
         * compactor ({@link #compaction}) the agent only reports its context use to listeners.
         */
        public Builder contextPolicy(ContextPolicy policy) {
            this.contextPolicy = policy;
            return this;
        }

        /**
         * The model's context window in tokens; shorthand for a policy with this window. A window
         * in the policy wins over this. With a window the agent refuses, with a {@link
         * io.github.llm4j.exception.ContextOverflowException} and without calling the model, a
         * prompt that is still more than 25 % over it after any compaction.
         */
        public Builder contextWindow(int tokens) {
            this.contextWindow = tokens;
            return this;
        }

        /**
         * Where to look up the window by the model name set with {@link #budgetModel}, when neither
         * the policy nor {@link #contextWindow} gives one.
         */
        public Builder contextWindows(ContextWindows windows) {
            this.contextWindows = windows;
            return this;
        }

        /**
         * How to make the conversation smaller when it nears the window; see {@code
         * ContextCompactors} for the built-in strategies. Needs a window to act (from the policy,
         * {@link #contextWindow} or {@link #contextWindows}); without one it is never called.
         *
         * <p>It applies to both loops: native tool calling and the text protocol.
         */
        public Builder compaction(ContextCompactor compactor) {
            this.compactor = compactor;
            return this;
        }

        public Builder llmClient(LLMClient llmClient) {
            this.llmClient = llmClient;
            return this;
        }

        public Builder addTool(Tool tool) {
            this.tools.put(tool.getName().toLowerCase(), tool);
            return this;
        }

        public Builder addTools(Collection<Tool> tools) {
            for (Tool tool : tools) {
                addTool(tool);
            }
            return this;
        }

        public Builder clearTools() {
            this.tools.clear();
            return this;
        }

        public Builder systemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
            this.inheritedPrompt = false;
            return this;
        }

        /**
         * Role-specific instructions placed ahead of the default ReAct protocol. Unlike {@link
         * #systemPrompt(String)}, which replaces the whole prompt verbatim, this keeps the tool
         * descriptions and JSON response format, so tool-using agents can be given a role without
         * re-stating the protocol. Ignored when {@code systemPrompt} is set.
         */
        public Builder instructions(String instructions) {
            this.instructions = instructions;
            return this;
        }

        public Builder maxIterations(int maxIterations) {
            this.maxIterations = maxIterations;
            return this;
        }

        public Builder temperature(double temperature) {
            this.temperature = temperature;
            return this;
        }

        /**
         * Lets the model search the web in every model call of the run (except the final wrap-up
         * call, which has no tools). The run's sources are in {@link AgentResult#getCitations()}
         * and the searches in its statistics. A model client that cannot ground refuses the first
         * call, naming the provider; see {@link io.github.llm4j.grounding.Grounding}.
         */
        public Builder grounding(io.github.llm4j.grounding.Grounding grounding) {
            this.grounding = grounding;
            return this;
        }

        public Builder grounding(io.github.llm4j.grounding.Grounding.Builder grounding) {
            this.grounding = grounding == null ? null : grounding.build();
            return this;
        }

        /**
         * The limits the media of a run is held to ({@link MediaPolicy#defaults()} unless set): how
         * many items one message may carry and how many bytes a request may hold. Needed only to
         * send more than the defaults allow.
         */
        public Builder mediaPolicy(MediaPolicy mediaPolicy) {
            this.mediaPolicy = Objects.requireNonNull(mediaPolicy, "mediaPolicy cannot be null");
            return this;
        }

        /**
         * Whether each model call lets the provider cache what the loop resends: the system prompt
         * and tools always, and from the second call on the conversation so far. On by default,
         * because a loop is the case that reads the cache back; a provider that cannot cache, or
         * that caches by itself, ignores it. Turn it off for an agent whose runs are a single call,
         * where Anthropic's write premium is never repaid. See {@link PromptCache}.
         */
        public Builder promptCaching(boolean promptCaching) {
            this.promptCaching = promptCaching;
            return this;
        }

        public Builder persona(AgentPersona persona) {
            this.persona = persona;
            return this;
        }

        public Builder addSkill(AgentSkill skill) {
            this.skills.add(Objects.requireNonNull(skill, "skill cannot be null"));
            return this;
        }

        public Builder skills(List<AgentSkill> skills) {
            this.skills.addAll(Objects.requireNonNull(skills, "skills cannot be null"));
            return this;
        }

        public Builder clearSkills() {
            this.skills.clear();
            return this;
        }

        public Builder promptRegistry(PromptRegistry promptRegistry) {
            this.promptRegistry = promptRegistry;
            return this;
        }

        public Builder systemPromptId(String systemPromptId) {
            this.systemPromptId = systemPromptId;
            this.inheritedPrompt = false;
            return this;
        }

        public Builder conversationHistory(ConversationHistory history) {
            this.conversationHistory = history;
            return this;
        }

        /**
         * How many long-term facts are recalled before a task, and how similar (0–1) a fact must be
         * to the task to be included. Defaults: 5 and 0.7.
         */
        public Builder semanticRecall(int topK, float minSimilarity) {
            if (topK < 1) throw new IllegalArgumentException("topK must be positive");
            if (minSimilarity < 0 || minSimilarity > 1)
                throw new IllegalArgumentException("minSimilarity must be between 0 and 1");
            this.recallTopK = topK;
            this.recallMinSimilarity = minSimilarity;
            return this;
        }

        public Builder semanticMemory(SemanticMemoryService semanticMemoryService) {
            this.semanticMemoryService = semanticMemoryService;
            return this;
        }

        /**
         * One-liner convenience method that creates and wires up the full Semantic Memory stack
         * from a config object, and automatically registers the {@link
         * io.github.llm4j.agent.tool.MemoryManagementTool} so the agent can save facts.
         */
        public Builder semanticMemoryConfig(SemanticMemoryConfig config) {
            SemanticMemoryService service = SemanticMemoryFactory.create(config);
            this.semanticMemoryService = service;
            // Auto-register the MemoryManagementTool
            addTool(SemanticMemoryFactory.createTool(service));
            return this;
        }

        public Builder addListener(AgentEventListener listener) {
            this.listeners.add(listener);
            return this;
        }

        public Builder auditLogger(AuditLogger auditLogger) {
            this.auditLogger = auditLogger;
            return this;
        }

        public Builder sessionId(String sessionId) {
            this.sessionId = sessionId;
            return this;
        }

        public Builder biasMonitor(BiasMonitor biasMonitor) {
            this.biasMonitor = biasMonitor;
            return this;
        }

        /** The voice {@link ReActAgent#speak} uses. Not set: the agent cannot speak. */
        public Builder ttsProvider(TextToSpeechProvider ttsProvider) {
            this.ttsProvider = ttsProvider;
            return this;
        }

        /**
         * Sets the Human-in-the-Loop approval callback. When set, any tool that returns {@code
         * true} from {@link Tool#requiresApproval(java.util.Map)} will be gated on this callback
         * before execution. If no callback is set and a tool requires approval, the agent will
         * refuse to execute it and inform the LLM to try an alternative.
         *
         * @param approvalCallback the callback to invoke for sensitive tool calls
         * @return this builder
         */
        public Builder approvalCallback(ApprovalCallback approvalCallback) {
            this.approvalCallback = approvalCallback;
            return this;
        }

        /** The ears {@link ReActAgent#listen} uses. Not set: the agent cannot listen. */
        public Builder sttProvider(SpeechToTextProvider sttProvider) {
            this.sttProvider = sttProvider;
            return this;
        }

        /**
         * Plays what {@link ReActAgent#speak} says when {@link #autoPlayAudio(boolean)} is on. Not
         * set: a {@link JavaAudioPlayer}, made only when something is first played.
         */
        public Builder audioPlayer(AudioPlayer audioPlayer) {
            this.audioPlayer = audioPlayer;
            return this;
        }

        /**
         * Streams each model call (native tool calling only; the text protocol parses a whole
         * reply). Listeners then hear the reply as it is written ({@link
         * AgentEventListener#onTextDelta}, {@link AgentEventListener#onToolCallStarted}), and a
         * {@link RunHandle#steer steer} or {@link RunHandle#cancel cancel} ends the call in
         * progress at once instead of after it finishes. Off by default: a streamed call is billed
         * for what was generated before it was cut off, and a stream that fails half-way is not
         * retried.
         */
        public Builder streaming(boolean streaming) {
            this.streaming = streaming;
            return this;
        }

        /**
         * With {@link #streaming}, asks the model to show its reasoning, delivered to {@link
         * AgentEventListener#onReasoningDelta}. Off by default: it makes the provider think and
         * report it, which can cost more. Providers and models that cannot show reasoning ignore
         * it.
         */
        public Builder reasoning(boolean reasoning) {
            this.reasoning = reasoning;
            return this;
        }

        /**
         * Adds a check on every tool call; see {@link ToolHook}. Hooks run in the order added, on
         * the arguments as the model wrote them (or as an earlier hook replaced them), before
         * approval and before the tool runs.
         */
        public Builder effectClassifier(EffectClassifier classifier) {
            this.effectClassifier = classifier;
            return this;
        }

        /**
         * Adds a check at the start of a run, before each model call, and before the agent settles
         * on an answer; see {@link RunHook}. Hooks run in the order added.
         */
        public Builder addRunHook(RunHook hook) {
            this.runHooks.add(Objects.requireNonNull(hook, "hook cannot be null"));
            return this;
        }

        /**
         * The most times a {@link RunHook} may send an answer back in one run (default 2); after
         * that the answer is accepted.
         */
        public Builder maxSettleRetries(int max) {
            if (max < 0)
                throw new IllegalArgumentException(
                        "maxSettleRetries must not be negative, got " + max);
            this.maxSettleRetries = max;
            return this;
        }

        public Builder addToolHook(ToolHook hook) {
            this.toolHooks.add(Objects.requireNonNull(hook, "hook cannot be null"));
            return this;
        }

        /**
         * Checks each call's arguments against the tool's own parameter schema before anything
         * else: required arguments present, declared types and allowed values respected. A call
         * that fails is not run, and the model is told what is wrong so it can write the call
         * again. Off by default, since tools that declare no schema, or declare one loosely, would
         * then be held to it.
         */
        public Builder validateToolArguments(boolean validate) {
            this.validateToolArguments = validate;
            return this;
        }

        /**
         * Plays each spoken answer on this machine's speakers as well as returning it. Off by
         * default: a library on a server has no business making sound, and the audio is returned by
         * {@link ReActAgent#speak} either way.
         */
        public Builder autoPlayAudio(boolean autoPlayAudio) {
            this.autoPlayAudio = autoPlayAudio;
            return this;
        }

        /**
         * The language to speak, by name or code ({@code "Hindi"}, {@code "hi-IN"}). Not set: the
         * provider's default.
         */
        public Builder ttsLanguage(String ttsLanguage) {
            this.ttsLanguage = ttsLanguage;
            return this;
        }

        /**
         * The speech model, such as {@code "bulbul:v3"} or {@code "gpt-4o-mini-tts"}. Not set: the
         * provider's default.
         */
        public Builder ttsModel(String ttsModel) {
            this.ttsModel = ttsModel;
            return this;
        }

        /**
         * The voice to speak in, as the provider names it ({@code "anushka"}, {@code "alloy"},
         * {@code "eve"}). Not set: the provider's default.
         */
        public Builder ttsVoice(String ttsVoice) {
            this.ttsVoice = ttsVoice;
            return this;
        }

        /** Caps what this agent may spend; see {@link Budget}. */
        public Builder budget(Budget budget) {
            this.budget = budget;
            return this;
        }

        /** Caps every answer's output tokens. */
        public Builder maxTokensPerCall(int maxTokens) {
            if (maxTokens <= 0)
                throw new IllegalArgumentException("maxTokensPerCall must be positive");
            this.maxTokensPerCall = maxTokens;
            return this;
        }

        /**
         * What to do when the budget runs out mid-task. Default {@link
         * BudgetPolicy#RETURN_PARTIAL}.
         */
        public Builder onBudgetExhausted(BudgetPolicy policy) {
            this.budgetPolicy = Objects.requireNonNull(policy);
            return this;
        }

        /** Prices for cost budgets and cost reporting. */
        public Builder priceTable(PriceTable prices) {
            this.priceTable = prices;
            return this;
        }

        /** The model id to price calls with, when requests don't name one. */
        public Builder budgetModel(String model) {
            this.budgetModel = model;
            return this;
        }

        public Builder tokenEstimator(TokenEstimator estimator) {
            this.tokenEstimator = estimator;
            return this;
        }

        public ReActAgent build() {
            return new ReActAgent(this);
        }
    }
}
