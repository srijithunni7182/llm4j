package io.github.llm4j.provider.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.AuthenticationException;
import io.github.llm4j.exception.ContentBlockedException;
import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.exception.LLMException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.exception.RateLimitException;
import io.github.llm4j.exception.ServiceUnavailableException;
import io.github.llm4j.grounding.GroundingOption;
import io.github.llm4j.grounding.GroundingSupport;
import io.github.llm4j.http.HttpClientWrapper;
import io.github.llm4j.http.StreamingBody;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.model.Message;
import io.github.llm4j.model.PromptCache;
import io.github.llm4j.model.ToolCall;
import io.github.llm4j.model.ToolCallDelta;
import io.github.llm4j.model.ToolSpec;
import io.github.llm4j.provider.DescribableProvider;
import io.github.llm4j.provider.ModelListing;
import io.github.llm4j.provider.Providers;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import okhttp3.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Claude, through the Messages API ({@code POST /v1/messages}) over plain HTTP.
 *
 * <p>Anthropic's differences from other providers are handled here, so callers see the common
 * contract: system messages go in the top-level {@code system} field; {@code max_tokens} is always
 * sent (16,000 by default, 64,000 when streaming); {@code temperature} and {@code top_p} are left
 * out for models that reject them ({@link AnthropicModels}); thinking blocks are not part of the
 * answer; a refusal throws {@link ContentBlockedException}; "overloaded" (529) is retried, then
 * reported as {@link ServiceUnavailableException}.
 */
public class AnthropicProvider implements DescribableProvider {

    private static final Logger logger = LoggerFactory.getLogger(AnthropicProvider.class);
    private static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
    static final String API_VERSION = "2023-06-01";
    static final int DEFAULT_MAX_TOKENS = 16_000;
    static final int DEFAULT_STREAM_MAX_TOKENS = 64_000;
    private static final Set<String> EFFORTS = Set.of("low", "medium", "high", "xhigh", "max");
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Key in {@link io.github.llm4j.model.LLMResponse#getProviderData()}: the content blocks of a
     * tool-call reply, to be sent back verbatim.
     */
    static final String RAW_CONTENT = "anthropic.content";

    private static final String CACHE_CONTROL = "cache_control";

    /** The settings of a {@link io.github.llm4j.grounding.Grounding} this provider honours. */
    public static final Set<GroundingOption> GROUNDING_OPTIONS = AnthropicGrounding.OPTIONS;

    /** How many times a paused turn is continued before its partial answer is returned. */
    static final int MAX_CONTINUATIONS = 5;

    private final LLMConfig config;
    private final HttpClientWrapper http;
    private final String baseUrl;
    private final String effort;
    private io.github.llm4j.batch.BatchCapability batchCapability =
            io.github.llm4j.batch.BatchCapability.NONE;

    /**
     * What Anthropic's documentation said on 2026-12-19 about Message Batches: up to 100,000
     * requests or 256 MB in one batch, answered within 24 hours, at half the price; results kept 29
     * days. Not yet confirmed by a recorded batch (decision B6), so the provider does not use it
     * until declared with {@link #withBatch}.
     */
    public static final io.github.llm4j.batch.BatchCapability BATCH_DOCUMENTED =
            io.github.llm4j.batch.BatchCapability.of(
                    100_000,
                    256L * 1024 * 1024,
                    java.time.Duration.ofHours(24),
                    java.time.LocalDate.of(2026, 12, 19));

    public AnthropicProvider(LLMConfig config) {
        this(config, null);
    }

    /**
     * @param effort {@code low} … {@code max}, sent as {@code output_config.effort}; null for the
     *     model's default. A request's {@code additionalParameters.effort} overrides it.
     */
    public AnthropicProvider(LLMConfig config, String effort) {
        this(config, new HttpClientWrapper(config), effort);
    }

    AnthropicProvider(LLMConfig config, HttpClientWrapper http, String effort) {
        this.config = Objects.requireNonNull(config, "config cannot be null");
        this.http = http;
        String url = config.getBaseUrl() != null ? config.getBaseUrl() : DEFAULT_BASE_URL;
        this.baseUrl = url.replaceAll("/+$", "");
        if (effort != null && !EFFORTS.contains(effort)) {
            throw new IllegalArgumentException(
                    "effort must be one of " + EFFORTS + ", got " + effort);
        }
        this.effort = effort;
        validate();
    }

    @Override
    public LLMResponse chat(LLMRequest request) {
        Providers.requireMedia(this, request);
        String model = model(request);
        try {
            return parse(
                    completeTurn(body(request, model, false)),
                    model,
                    request.getGrounding() != null);
        } catch (IOException | LLMException e) {
            throw Providers.typed(getProviderName(), "Failed to process chat request", e);
        }
    }

    /**
     * Sends the request and, while Claude answers {@code pause_turn} (a long server-tool turn, such
     * as several web searches, that it stopped part-way), sends the same request again with the
     * paused content as the last assistant message, as the API asks, up to {@link
     * #MAX_CONTINUATIONS} times. The rounds are returned as one response: the content blocks in
     * order, the usage added up, and the last round's stop reason.
     */
    private JsonNode completeTurn(String requestBody) throws IOException {
        ObjectNode request = (ObjectNode) JSON.readTree(requestBody);
        JsonNode response = JSON.readTree(post(request));
        for (int round = 0;
                "pause_turn".equals(response.path("stop_reason").asText())
                        && round < MAX_CONTINUATIONS;
                round++) {
            ArrayNode content = JSON.createArrayNode();
            response.path("content").forEach(content::add);
            ((ArrayNode) request.get("messages"))
                    .addObject()
                    .put("role", "assistant")
                    .set("content", content);
            JsonNode next = JSON.readTree(post(request));
            response = joined(response, next);
        }
        return response;
    }

    private String post(ObjectNode request) throws IOException {
        return http.post(baseUrl + "/v1/messages", JSON.writeValueAsString(request), headers());
    }

    /** {@code next} with the content of {@code earlier} before its own and the usage added up. */
    private static JsonNode joined(JsonNode earlier, JsonNode next) {
        ObjectNode out = next.deepCopy();
        ArrayNode content = JSON.createArrayNode();
        earlier.path("content").forEach(content::add);
        next.path("content").forEach(content::add);
        out.set("content", content);
        if (earlier.path("usage").isObject() && next.path("usage").isObject()) {
            out.set("usage", addUsage(earlier.path("usage"), next.path("usage")));
        }
        return out;
    }

    private static ObjectNode addUsage(JsonNode a, JsonNode b) {
        ObjectNode sum = JSON.createObjectNode();
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        a.fieldNames().forEachRemaining(names::add);
        b.fieldNames().forEachRemaining(names::add);
        for (String name : names) {
            JsonNode x = a.path(name);
            JsonNode y = b.path(name);
            if (x.isObject() || y.isObject()) {
                sum.set(
                        name,
                        addUsage(
                                x.isObject() ? x : JSON.createObjectNode(),
                                y.isObject() ? y : JSON.createObjectNode()));
            } else if (x.isNumber() || y.isNumber()) {
                sum.put(name, x.asLong(0) + y.asLong(0));
            } else {
                sum.set(name, y.isMissingNode() ? x : y); // service_tier and the like: the last
            }
        }
        return sum;
    }

    /**
     * Server-sent events: {@code message_start} (model, input usage), {@code content_block_delta}
     * with {@code text_delta} (a chunk), {@code message_delta} (stop reason, output usage), {@code
     * message_stop} (the final chunk), {@code error}. A {@code tool_use} block start and its {@code
     * input_json_delta}s become tool-call chunks, and {@code thinking_delta}s become reasoning
     * chunks when the request asked for reasoning. Everything else — pings, signatures — is
     * skipped.
     */
    @Override
    public Stream<LLMResponse> chatStream(LLMRequest request) {
        Providers.requireMedia(this, request);
        String model = model(request);
        StreamingBody body;
        try {
            body = http.stream(baseUrl + "/v1/messages", body(request, model, true), headers());
        } catch (IOException | LLMException e) {
            throw Providers.typed(getProviderName(), "Failed to start streaming", e);
        }
        String[] answering = {model};
        String[] stop = {null};
        JsonNode[] stopDetails = {null};
        Integer[] usage = {null, null};
        JsonNode[] serverTools = {null}; // usage.server_tool_use, with the search count
        JsonNode[] cacheUsage = {null}; // the usage object that last named the prompt cache
        // the content blocks as Claude sends them, built up, so a tool turn can be continued with
        // its thinking blocks intact
        java.util.Map<Integer, ObjectNode> blocks = new java.util.TreeMap<>();
        java.util.Map<Integer, StringBuilder> toolInput = new java.util.HashMap<>();
        return body.events()
                .flatMap(
                        event -> {
                            JsonNode data;
                            try {
                                data = JSON.readTree(event.data());
                            } catch (IOException e) {
                                throw new ProviderException(
                                        getProviderName(),
                                        "Unreadable stream event: " + event.data(),
                                        e);
                            }
                            String type =
                                    data.path("type")
                                            .asText(event.name() == null ? "" : event.name());
                            switch (type) {
                                case "message_start" -> {
                                    JsonNode message = data.path("message");
                                    if (message.hasNonNull("model"))
                                        answering[0] = message.get("model").asText();
                                    usage[0] = inputTokens(message.path("usage"));
                                    cacheUsage[0] = message.path("usage");
                                    if (message.path("usage").has("server_tool_use"))
                                        serverTools[0] =
                                                message.path("usage").get("server_tool_use");
                                    return Stream.empty();
                                }
                                case "content_block_start" -> {
                                    JsonNode block = data.path("content_block");
                                    if (block.isObject())
                                        blocks.put(
                                                data.path("index").asInt(),
                                                ((ObjectNode) block).deepCopy());
                                    if (!"tool_use".equals(block.path("type").asText()))
                                        return Stream.empty();
                                    return Stream.of(
                                            Providers.toolCallChunk(
                                                    new ToolCallDelta(
                                                            data.path("index").asInt(),
                                                            block.path("id").asText(null),
                                                            block.path("name").asText(null),
                                                            ""),
                                                    answering[0]));
                                }
                                case "content_block_delta" -> {
                                    JsonNode delta = data.path("delta");
                                    ObjectNode mine = blocks.get(data.path("index").asInt());
                                    switch (delta.path("type").asText()) {
                                        case "text_delta":
                                            if (mine != null)
                                                mine.put(
                                                        "text",
                                                        mine.path("text").asText("")
                                                                + delta.path("text").asText(""));
                                            return Stream.of(
                                                    Providers.textChunk(
                                                            delta.path("text").asText(""),
                                                            answering[0]));
                                        case "thinking_delta":
                                            {
                                                String thought = delta.path("thinking").asText("");
                                                if (mine != null)
                                                    mine.put(
                                                            "thinking",
                                                            mine.path("thinking").asText("")
                                                                    + thought);
                                                return !request.isReasoning() || thought.isEmpty()
                                                        ? Stream.empty()
                                                        : Stream.of(
                                                                Providers.reasoningChunk(
                                                                        thought, answering[0]));
                                            }
                                        case "signature_delta":
                                            if (mine != null)
                                                mine.put(
                                                        "signature",
                                                        delta.path("signature").asText(""));
                                            return Stream.empty();
                                        case "citations_delta":
                                            if (mine != null) {
                                                if (!mine.has("citations"))
                                                    mine.putArray("citations");
                                                ((ArrayNode) mine.get("citations"))
                                                        .add(delta.path("citation"));
                                            }
                                            return Stream.empty();
                                        case "input_json_delta":
                                            toolInput
                                                    .computeIfAbsent(
                                                            data.path("index").asInt(),
                                                            k -> new StringBuilder())
                                                    .append(delta.path("partial_json").asText(""));
                                            // the search query of a server tool is not a call for
                                            // the caller to run
                                            if (mine != null
                                                    && "server_tool_use"
                                                            .equals(mine.path("type").asText()))
                                                return Stream.empty();
                                            return Stream.of(
                                                    Providers.toolCallChunk(
                                                            new ToolCallDelta(
                                                                    data.path("index").asInt(),
                                                                    null,
                                                                    null,
                                                                    delta.path("partial_json")
                                                                            .asText("")),
                                                            answering[0]));
                                        default:
                                            return Stream.empty();
                                    }
                                }
                                case "message_delta" -> {
                                    JsonNode delta = data.path("delta");
                                    if (delta.hasNonNull("stop_reason"))
                                        stop[0] = delta.get("stop_reason").asText();
                                    if (delta.has("stop_details"))
                                        stopDetails[0] = delta.get("stop_details");
                                    JsonNode u = data.path("usage");
                                    if (u.has("output_tokens"))
                                        usage[1] = u.get("output_tokens").asInt();
                                    if (u.has("server_tool_use"))
                                        serverTools[0] = u.get("server_tool_use");
                                    if (u.has("input_tokens")) usage[0] = inputTokens(u);
                                    if (u.has("cache_read_input_tokens")
                                            || u.has("cache_creation_input_tokens"))
                                        cacheUsage[0] = u;
                                    return Stream.empty();
                                }
                                case "message_stop" -> {
                                    if ("refusal".equals(stop[0])) throw refusal(stopDetails[0]);
                                    java.util.Map<String, Object> raw = java.util.Map.of();
                                    boolean calls = false;
                                    for (java.util.Map.Entry<Integer, ObjectNode> b :
                                            blocks.entrySet()) {
                                        String blockType = b.getValue().path("type").asText();
                                        if (!"tool_use".equals(blockType)
                                                && !"server_tool_use".equals(blockType)) continue;
                                        if (blockType.equals("tool_use")) calls = true;
                                        StringBuilder json = toolInput.get(b.getKey());
                                        if (json != null && json.length() > 0) {
                                            try {
                                                b.getValue()
                                                        .set(
                                                                "input",
                                                                JSON.readTree(json.toString()));
                                            } catch (IOException e) {
                                                // cut off or malformed: the caller sees the same
                                                // text in the tool-call deltas and decides
                                            }
                                        }
                                    }
                                    if (calls)
                                        raw =
                                                java.util.Map.of(
                                                        RAW_CONTENT,
                                                        JSON.convertValue(
                                                                blocks.values(),
                                                                new com.fasterxml.jackson.core.type
                                                                                .TypeReference<
                                                                        List<
                                                                                java.util.Map<
                                                                                        String,
                                                                                        Object>>>() {}));
                                    LLMResponse.Builder out =
                                            Providers.finalChunk(
                                                    stop[0], usage[0], usage[1], answering[0], raw)
                                                    .toBuilder();
                                    if (cacheUsage[0] != null) addCacheUsage(out, cacheUsage[0]);
                                    if (request.getGrounding() == null)
                                        return Stream.of(out.build());
                                    AnthropicGrounding.read(
                                            JSON.valueToTree(blocks.values()),
                                            JSON.createObjectNode()
                                                    .set(
                                                            "server_tool_use",
                                                            serverTools[0] == null
                                                                    ? JSON.createObjectNode()
                                                                    : serverTools[0]),
                                            out);
                                    return Stream.of(out.build());
                                }
                                case "error" -> throw streamError(data.path("error"));
                                default -> {
                                    return Stream.empty();
                                }
                            }
                        })
                .onClose(body::close);
    }

    @Override
    public String getProviderName() {
        return "anthropic";
    }

    /**
     * This provider, sharing its HTTP layer, with Message Batches switched on at these limits
     * ({@link #BATCH_DOCUMENTED} holds the documented ones).
     */
    public AnthropicProvider withBatch(io.github.llm4j.batch.BatchCapability capability) {
        AnthropicProvider copy = new AnthropicProvider(config, http, effort);
        copy.batchCapability =
                capability == null ? io.github.llm4j.batch.BatchCapability.NONE : capability;
        return copy;
    }

    /**
     * Message Batches, when switched on with {@link #withBatch}; empty otherwise (decision B6).
     * Each item is written and read exactly as a call; a paused server-tool turn is not continued
     * in a batch, and grounded requests are refused.
     */
    @Override
    public java.util.Optional<io.github.llm4j.batch.BatchProvider> batchProvider() {
        if (!batchCapability.supported()) return java.util.Optional.empty();
        AnthropicBatches.Codec codec =
                new AnthropicBatches.Codec() {
                    @Override
                    public String body(LLMRequest request) throws IOException {
                        Providers.requireMedia(AnthropicProvider.this, request);
                        return AnthropicProvider.this.body(request, model(request), false);
                    }

                    @Override
                    public LLMResponse read(JsonNode message, String model) {
                        return parse(message, model);
                    }
                };
        return java.util.Optional.of(
                new AnthropicBatches(baseUrl, batchCapability, codec, http, this::headers));
    }

    /** Every Claude model takes pictures and PDFs; none takes sound or video (confirmed live). */
    @Override
    public io.github.llm4j.model.MediaCapabilities mediaCapabilities(String model) {
        return mediaCapabilitiesOf(model != null ? model : config.getDefaultModel());
    }

    /** What the model of this name takes, with no provider or key needed; null takes nothing. */
    public static io.github.llm4j.model.MediaCapabilities mediaCapabilitiesOf(String name) {
        return name != null && name.startsWith("claude-")
                ? io.github.llm4j.model.MediaCapabilities.of(
                        io.github.llm4j.model.MediaKind.IMAGE,
                        io.github.llm4j.model.MediaKind.DOCUMENT)
                : io.github.llm4j.model.MediaCapabilities.NONE;
    }

    @Override
    public void validate() {
        if (!config.hasApiKey()) {
            throw new AuthenticationException(
                    config.missingApiKeyMessage(
                            "Anthropic API key is required (ANTHROPIC_API_KEY)"));
        }
    }

    // ── request ─────────────────────────────────────────────────────────────────────────────

    private String model(LLMRequest request) {
        String model = request.getModel() != null ? request.getModel() : config.getDefaultModel();
        if (model == null || model.isBlank()) {
            throw new InvalidRequestException(
                    "Model must be specified in request or config, e.g. claude-opus-5-5");
        }
        return model;
    }

    String body(LLMRequest request, String model, boolean stream) throws IOException {
        ObjectNode root = JSON.createObjectNode();
        root.put("model", model);
        root.put(
                "max_tokens",
                request.getMaxTokens() != null
                        ? request.getMaxTokens()
                        : stream ? DEFAULT_STREAM_MAX_TOKENS : DEFAULT_MAX_TOKENS);

        String system =
                request.getMessages().stream()
                        .filter(m -> m.getRole() == Message.Role.SYSTEM)
                        .map(Message::getContent)
                        .collect(Collectors.joining("\n\n"));
        PromptCache cache = request.getPromptCache();
        Set<Integer> marked = markedMessages(cache, request.getMessages());
        if (!system.isEmpty()) {
            if (cache != null && (cache.system() || markedSystem(marked, request.getMessages()))) {
                // a breakpoint sits on a block, so the string form becomes one marked block
                root.putArray("system").add(markedText(system));
            } else {
                root.put("system", system);
            }
        }

        // Anthropic has no system role and expects user/assistant turns: merge consecutive turns of
        // one role.
        // A tool result is a user turn holding a tool_result block; an assistant tool call is
        // tool_use blocks.
        List<String> roles = new ArrayList<>();
        List<List<ObjectNode>> blocks = new ArrayList<>();
        for (int index = 0; index < request.getMessages().size(); index++) {
            Message m = request.getMessages().get(index);
            if (m.getRole() == Message.Role.SYSTEM) continue;
            String role = m.getRole() == Message.Role.ASSISTANT ? "assistant" : "user";
            List<ObjectNode> mine = blocksOf(m);
            if (marked.contains(index)) mine.get(mine.size() - 1).set(CACHE_CONTROL, ephemeral());
            if (!roles.isEmpty() && roles.get(roles.size() - 1).equals(role)) {
                blocks.get(blocks.size() - 1).addAll(mine);
            } else {
                roles.add(role);
                blocks.add(new ArrayList<>(mine));
            }
        }
        ArrayNode messages = root.putArray("messages");
        for (int i = 0; i < roles.size(); i++) {
            ObjectNode turn = messages.addObject().put("role", roles.get(i));
            List<ObjectNode> turnBlocks = blocks.get(i);
            if (turnBlocks.stream().allMatch(AnthropicProvider::isPlainText)) {
                // plain text turns keep the simple string form
                turn.put(
                        "content",
                        turnBlocks.stream()
                                .map(x -> x.path("text").asText())
                                .collect(Collectors.joining("\n\n")));
            } else {
                ArrayNode content = turn.putArray("content");
                turnBlocks.forEach(content::add);
            }
        }

        if (!request.getTools().isEmpty()) {
            ArrayNode tools = root.putArray("tools");
            for (ToolSpec t : request.getTools()) {
                ObjectNode tool =
                        tools.addObject().put("name", t.name()).put("description", t.description());
                tool.set("input_schema", JSON.valueToTree(t.parameters()));
            }
            if (cache != null && cache.tools()) {
                ((ObjectNode) tools.get(tools.size() - 1)).set(CACHE_CONTROL, ephemeral());
            }
            root.putObject("tool_choice")
                    .put(
                            "type",
                            request.getToolChoice() == LLMRequest.ToolChoice.NONE
                                    ? "none"
                                    : "auto");
        }
        if (request.getGrounding() != null) {
            ArrayNode tools =
                    root.has("tools") ? (ArrayNode) root.get("tools") : root.putArray("tools");
            AnthropicGrounding.addTool(tools, request.getGrounding());
        }

        if (AnthropicModels.acceptsSampling(model)) {
            if (request.getTemperature() != null) root.put("temperature", request.getTemperature());
            if (request.getTopP() != null) root.put("top_p", request.getTopP());
        } else if (request.getTemperature() != null || request.getTopP() != null) {
            logger.debug("{} doesn't accept temperature/top_p; leaving them out", model);
        }
        if (request.getStopSequences() != null && !request.getStopSequences().isEmpty()) {
            ArrayNode stops = root.putArray("stop_sequences");
            request.getStopSequences().forEach(stops::add);
        }
        Object requested =
                request.getAdditionalParameters() == null
                        ? null
                        : request.getAdditionalParameters().get("effort");
        String level = requested != null ? String.valueOf(requested) : effort;
        if (level != null) {
            if (!EFFORTS.contains(level))
                throw new InvalidRequestException(
                        "effort must be one of " + EFFORTS + ", got " + level);
            root.putObject("output_config").put("effort", level);
        }
        io.github.llm4j.model.ResponseFormat format = request.getResponseFormat();
        if (format != null && AnthropicModels.supportsStructuredOutput(model)) {
            // output_config also carries effort, so add to it rather than replace it
            ObjectNode config =
                    root.has("output_config")
                            ? (ObjectNode) root.get("output_config")
                            : root.putObject("output_config");
            ObjectNode spec = config.putObject("format").put("type", "json_schema");
            spec.set("schema", JSON.valueToTree(format.schema()));
        }
        if (stream && request.isReasoning()) {
            if (AnthropicModels.supportsAdaptiveThinking(model)) {
                // "summarized" is what makes the thinking blocks carry text; the default leaves
                // them empty
                root.putObject("thinking").put("type", "adaptive").put("display", "summarized");
            } else {
                logger.debug("{} can't show its reasoning; streaming without it", model);
            }
        }
        if (stream) root.put("stream", true);
        return JSON.writeValueAsString(root);
    }

    private static boolean isText(ObjectNode block) {
        return "text".equals(block.path("type").asText());
    }

    /** A text block with nothing else on it, which the string form can stand for. */
    private static boolean isPlainText(ObjectNode block) {
        return isText(block) && !block.has(CACHE_CONTROL);
    }

    private static ObjectNode ephemeral() {
        return JSON.createObjectNode().put("type", "ephemeral");
    }

    private static ObjectNode markedText(String text) {
        ObjectNode block = JSON.createObjectNode().put("type", "text").put("text", text);
        block.set(CACHE_CONTROL, ephemeral());
        return block;
    }

    /**
     * The messages a cache breakpoint ends, checked against the request: an index past the end is
     * the caller's mistake, found here and not as an error from the API.
     */
    private static Set<Integer> markedMessages(PromptCache cache, List<Message> messages) {
        if (cache == null) return Set.of();
        for (int index : cache.throughMessages()) {
            if (index >= messages.size()) {
                throw new InvalidRequestException(
                        "prompt cache marks message "
                                + index
                                + " but the request has "
                                + messages.size()
                                + " messages (0 to "
                                + (messages.size() - 1)
                                + ")");
            }
        }
        return Set.copyOf(cache.throughMessages());
    }

    /** Whether a breakpoint ends a system message, which Anthropic holds in one system field. */
    private static boolean markedSystem(Set<Integer> marked, List<Message> messages) {
        return marked.stream().anyMatch(i -> messages.get(i).getRole() == Message.Role.SYSTEM);
    }

    /**
     * The content blocks of one message. An assistant tool-call turn re-sends the blocks Claude
     * produced (thinking included), verbatim.
     */
    private static List<ObjectNode> blocksOf(Message m) {
        List<ObjectNode> out = new ArrayList<>();
        if (m.getRole() == Message.Role.TOOL) {
            ObjectNode result =
                    JSON.createObjectNode()
                            .put("type", "tool_result")
                            .put("tool_use_id", m.getToolCallId() == null ? "" : m.getToolCallId());
            result.put("content", m.getContent());
            out.add(result);
            return out;
        }
        if (m.getRole() == Message.Role.ASSISTANT && !m.getToolCalls().isEmpty()) {
            Object raw = m.getProviderData().get(RAW_CONTENT);
            if (raw instanceof List<?> list && !list.isEmpty()) {
                for (Object block : list) out.add((ObjectNode) JSON.valueToTree(block));
                return out;
            }
            if (!m.getContent().isEmpty())
                out.add(JSON.createObjectNode().put("type", "text").put("text", m.getContent()));
            for (ToolCall c : m.getToolCalls()) {
                ObjectNode use =
                        JSON.createObjectNode()
                                .put("type", "tool_use")
                                .put("id", c.id() == null ? "" : c.id())
                                .put("name", c.name());
                use.set("input", JSON.valueToTree(c.arguments()));
                out.add(use);
            }
            return out;
        }
        // pictures and documents go before the question about them, as the API advises
        for (io.github.llm4j.model.Media item : m.getMedia()) out.add(mediaBlock(item));
        if (!m.getContent().isEmpty() || m.getMedia().isEmpty()) {
            out.add(JSON.createObjectNode().put("type", "text").put("text", m.getContent()));
        }
        return out;
    }

    /** An {@code image} or {@code document} block with the bytes inline as base64. */
    private static ObjectNode mediaBlock(io.github.llm4j.model.Media item) {
        String type =
                switch (item.kind()) {
                    case IMAGE -> "image";
                    case DOCUMENT -> "document";
                    default -> throw new InvalidRequestException(
                            "the Messages API takes images and PDFs, not " + item.kind().label());
                };
        ObjectNode block = JSON.createObjectNode().put("type", type);
        block.putObject("source")
                .put("type", "base64")
                .put("media_type", item.mediaType())
                .put("data", item.base64());
        return block;
    }

    @Override
    public GroundingSupport groundingSupport() {
        return GroundingSupport.NATIVE;
    }

    @Override
    public Set<GroundingOption> groundingOptions() {
        return GROUNDING_OPTIONS;
    }

    @Override
    public io.github.llm4j.model.StructuredOutput structuredOutput(String model) {
        return AnthropicModels.supportsStructuredOutput(
                        model != null ? model : config.getDefaultModel())
                ? io.github.llm4j.model.StructuredOutput.JSON_SCHEMA
                : io.github.llm4j.model.StructuredOutput.NONE;
    }

    @Override
    public boolean supportsToolCalling() {
        return true;
    }

    /**
     * The ids of the models this key may use ({@code GET /v1/models}, newest first as Anthropic
     * sends them; one page of up to 1000, which is more than exist).
     */
    @Override
    public String[] listModels() {
        try {
            return ModelListing.ids(
                    getProviderName(), http.get(baseUrl + "/v1/models?limit=1000", headers()));
        } catch (LLMException e) {
            throw Providers.typed(getProviderName(), "Failed to list models", e);
        }
    }

    /** The newest model {@link #listModels()} returns, or null when there is none. */
    @Override
    public String getFirstAvailableModel() {
        return ModelListing.first(listModels());
    }

    private Headers headers() {
        return new Headers.Builder()
                .add("x-api-key", config.requireApiKey("Anthropic", baseUrl))
                .add("anthropic-version", API_VERSION)
                .add("content-type", "application/json")
                .build();
    }

    // ── response ────────────────────────────────────────────────────────────────────────────

    LLMResponse parse(JsonNode root, String model) {
        return parse(root, model, false);
    }

    LLMResponse parse(JsonNode root, String model, boolean grounded) {
        if ("error".equals(root.path("type").asText())) throw streamError(root.path("error"));
        String stop = root.path("stop_reason").asText(null);
        if ("refusal".equals(stop)) throw refusal(root.path("stop_details"));

        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode block : root.path("content")) {
            String type = block.path("type").asText();
            if ("text".equals(type)) text.append(block.path("text").asText(""));
            else if ("tool_use".equals(type)) {
                calls.add(
                        new ToolCall(
                                block.path("id").asText(null),
                                block.path("name").asText(),
                                JSON.convertValue(
                                        block.path("input"),
                                        new com.fasterxml.jackson.core.type.TypeReference<
                                                java.util.Map<String, Object>>() {})));
            }
            // thinking and redacted_thinking blocks are the model's reasoning, not its answer
        }
        JsonNode u = root.path("usage");
        int input = inputTokens(u);
        int output = u.path("output_tokens").asInt(0);
        java.util.Map<String, Object> raw = java.util.Map.of();
        if (!calls.isEmpty()) {
            // thinking blocks must come back with the tool results, so keep what Claude sent,
            // untouched
            raw =
                    java.util.Map.of(
                            RAW_CONTENT,
                            JSON.convertValue(
                                    root.path("content"),
                                    new com.fasterxml.jackson.core.type.TypeReference<
                                            List<java.util.Map<String, Object>>>() {}));
        }
        LLMResponse.Builder out =
                LLMResponse.builder()
                        .content(text.toString())
                        .model(root.path("model").asText(model))
                        .tokenUsage(input, output, input + output)
                        .toolCalls(calls)
                        .providerData(raw)
                        .finishReason(calls.isEmpty() ? stop : "tool_use")
                        .addMetadata(Providers.FINISH_REASON_RAW, stop)
                        .addMetadata("id", root.path("id").asText(null));
        if (grounded) AnthropicGrounding.read(root.path("content"), u, out);
        addCacheUsage(out, u);
        return out.build();
    }

    /** Reports the prompt cache under the names every provider uses; nothing if it was not used. */
    private static void addCacheUsage(LLMResponse.Builder out, JsonNode usage) {
        int read = usage.path("cache_read_input_tokens").asInt(0);
        int written = usage.path("cache_creation_input_tokens").asInt(0);
        if (read > 0) out.addMetadata(Providers.CACHED_TOKENS, read);
        if (written > 0) out.addMetadata(Providers.CACHE_WRITE_TOKENS, written);
    }

    /** Input tokens including those written to or read from the prompt cache. */
    private static int inputTokens(JsonNode usage) {
        return usage.path("input_tokens").asInt(0)
                + usage.path("cache_creation_input_tokens").asInt(0)
                + usage.path("cache_read_input_tokens").asInt(0);
    }

    private ContentBlockedException refusal(JsonNode details) {
        String category =
                details == null || details.isMissingNode() || details.path("category").isNull()
                        ? "unspecified"
                        : details.path("category").asText("unspecified");
        String explanation = details == null ? "" : details.path("explanation").asText("");
        return new ContentBlockedException(
                getProviderName(),
                "refused (" + category + ")" + (explanation.isEmpty() ? "" : ": " + explanation));
    }

    /** An error reported inside a 200 (a stream's {@code error} event). */
    private RuntimeException streamError(JsonNode error) {
        String type = error.path("type").asText("error");
        String message = type + ": " + error.path("message").asText("");
        return switch (type) {
            case "authentication_error", "permission_error" -> new AuthenticationException(message);
            case "invalid_request_error", "not_found_error", "request_too_large" -> io.github.llm4j
                    .context.ContextOverflowClassifier.invalidRequest(
                    message, null, error.toString());
            case "rate_limit_error" -> new RateLimitException(message);
            case "overloaded_error", "api_error" -> new ServiceUnavailableException(
                    getProviderName(), message);
            default -> new ProviderException(getProviderName(), message);
        };
    }
}
