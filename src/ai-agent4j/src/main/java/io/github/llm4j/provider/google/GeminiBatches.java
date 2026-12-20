package io.github.llm4j.provider.google;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchError;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.exception.LLMException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.http.HttpClientWrapper;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.telemetry.ErrorCategory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import okhttp3.Headers;

/**
 * Gemini's batch mode with inline requests: {@code POST <base>/models/{model}:batchGenerateContent}
 * with each {@code GenerateContentRequest} and its key in {@code metadata}, progress from the batch
 * operation's {@code metadata.batchStats}, and the answers inline in the finished operation, keyed
 * the same way. Inline input is limited by the vendor (about 20 MB), so the capability's byte limit
 * keeps every part, and so every inline answer, small.
 */
final class GeminiBatches implements BatchProvider {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> ENDED =
            Set.of(
                    "BATCH_STATE_SUCCEEDED",
                    "BATCH_STATE_FAILED",
                    "BATCH_STATE_CANCELLED",
                    "BATCH_STATE_EXPIRED",
                    "JOB_STATE_SUCCEEDED",
                    "JOB_STATE_FAILED",
                    "JOB_STATE_CANCELLED",
                    "JOB_STATE_EXPIRED");

    /** How one item's request body is written and its answer read: the provider's own code. */
    interface Codec {
        String body(LLMRequest request) throws IOException;

        LLMResponse read(String responseJson, String model) throws IOException;
    }

    private final String baseUrl;
    private final BatchCapability capability;
    private final Codec codec;
    private final HttpClientWrapper http;
    private final Supplier<Headers> headers;

    GeminiBatches(
            String baseUrl,
            BatchCapability capability,
            Codec codec,
            HttpClientWrapper http,
            Supplier<Headers> headers) {
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl").replaceAll("/+$", "");
        this.capability = Objects.requireNonNull(capability, "capability");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.http = Objects.requireNonNull(http, "http");
        this.headers = Objects.requireNonNull(headers, "headers");
    }

    @Override
    public String providerName() {
        return "google";
    }

    @Override
    public BatchCapability capability(BatchKind kind, String model) {
        return kind == BatchKind.CHAT && model != null ? capability : BatchCapability.NONE;
    }

    @Override
    public void check(BatchItem item) {
        if (!(item instanceof ChatItem chat)) {
            throw new IllegalArgumentException("Gemini batches chat items only here");
        }
        if (chat.request().getGrounding() != null) {
            throw new InvalidRequestException("a grounded request cannot be batched");
        }
        if (chat.request().getModel() == null) {
            throw new InvalidRequestException("a Gemini batch item must name its model");
        }
        model(chat.request().getModel());
    }

    @Override
    public long sizeOf(BatchItem item) {
        return entry(item).toString().getBytes(StandardCharsets.UTF_8).length + 1L;
    }

    @Override
    public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
        ObjectNode body = JSON.createObjectNode();
        ObjectNode batch = body.putObject("batch");
        batch.put("display_name", tag != null ? tag : "llm4j");
        ArrayNode requests =
                batch.putObject("input_config").putObject("requests").putArray("requests");
        for (BatchItem item : part) requests.add(entry(item));
        String url = baseUrl + "/models/" + model(model) + ":batchGenerateContent";
        return name(
                parse(http.withoutRetries().post(url, body.toString(), headers.get()))
                        .path("name")
                        .asText(null));
    }

    private ObjectNode entry(BatchItem item) {
        check(item);
        ObjectNode entry = JSON.createObjectNode();
        try {
            entry.set("request", JSON.readTree(codec.body(((ChatItem) item).request())));
        } catch (IOException e) {
            throw new InvalidRequestException("could not write the request: " + e.getMessage());
        }
        entry.putObject("metadata").put("key", item.id());
        return entry;
    }

    @Override
    public BatchProgress progress(String providerId) {
        JsonNode op = operation(providerId);
        JsonNode meta = op.path("metadata");
        String state = meta.path("state").asText("");
        boolean ended = op.path("done").asBoolean(false) || ENDED.contains(state);
        JsonNode stats = meta.path("batchStats");
        int total = stats.path("requestCount").asInt(0);
        int ok = stats.path("successfulRequestCount").asInt(0);
        int failed = stats.path("failedRequestCount").asInt(0);
        int open = Math.max(0, total - ok - failed);
        boolean expired = state.endsWith("_EXPIRED");
        boolean cancelled = state.endsWith("_CANCELLED");
        boolean pending = state.endsWith("_PENDING");
        return new BatchProgress(
                ended,
                !ended && pending ? open : 0,
                !ended && !pending ? open : 0,
                ok,
                failed,
                ended && expired ? open : 0,
                ended && cancelled ? open : 0);
    }

    @Override
    public Stream<BatchResult> results(String providerId) {
        JsonNode op = operation(providerId);
        String model = op.path("metadata").path("model").asText(null);
        JsonNode inlined = op.path("response").path("inlinedResponses").path("inlinedResponses");
        if (!inlined.isArray()) inlined = op.path("response").path("inlinedResponses");
        List<BatchResult> out = new ArrayList<>();
        if (inlined.isArray()) for (JsonNode entry : inlined) out.add(result(entry, model));
        return out.stream();
    }

    /** One inline answer: {@code metadata.key} and a {@code response} or an {@code error}. */
    BatchResult result(JsonNode entry, String model) {
        String id = entry.path("metadata").path("key").asText(null);
        if (id == null || id.isBlank()) {
            throw new ProviderException("google", "a batch answer had no key");
        }
        JsonNode error = entry.path("error");
        if (!error.isMissingNode() && !error.isNull()) {
            int code = error.path("code").asInt(0);
            String message = error.path("message").asText("the provider refused this item");
            return new BatchResult.Failed(
                    id,
                    new BatchError(
                            code > 0
                                    ? ErrorCategory.ofStatus(httpStatus(code))
                                    : ErrorCategory.OTHER,
                            message));
        }
        try {
            return new BatchResult.Succeeded(
                    id, codec.read(entry.path("response").toString(), model));
        } catch (IOException | LLMException e) {
            return new BatchResult.Failed(
                    id, new BatchError(ErrorCategory.of(e), String.valueOf(e.getMessage())));
        }
    }

    /** A google.rpc code that is already an HTTP status stays one; the small gRPC codes map. */
    private static int httpStatus(int code) {
        if (code >= 100) return code;
        switch (code) {
            case 3:
                return 400;
            case 5:
                return 404;
            case 7:
                return 403;
            case 8:
                return 429;
            case 16:
                return 401;
            default:
                return 500;
        }
    }

    @Override
    public void cancel(String providerId) {
        http.post(baseUrl + "/" + name(providerId) + ":cancel", "{}", headers.get());
    }

    private JsonNode operation(String providerId) {
        return parse(http.get(baseUrl + "/" + name(providerId), headers.get()));
    }

    /** A batch's name, {@code batches/<id>}, goes into a URL path: nothing else is accepted. */
    private static String name(String name) {
        if (name == null || !name.matches("batches/[A-Za-z0-9_\\-]{1,200}")) {
            throw new ProviderException("google", "unexpected batch name from the provider");
        }
        return name;
    }

    private static String model(String model) {
        String bare = model.startsWith("models/") ? model.substring("models/".length()) : model;
        if (!bare.matches("[A-Za-z0-9_.\\-]{1,100}")) {
            throw new InvalidRequestException("not a Gemini model name: " + model);
        }
        return bare;
    }

    private static JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new ProviderException("google", "could not read the provider's reply", e);
        }
    }
}
