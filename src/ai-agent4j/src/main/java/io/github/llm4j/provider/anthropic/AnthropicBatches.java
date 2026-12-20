package io.github.llm4j.provider.anthropic;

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
import io.github.llm4j.http.StreamingBody;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.telemetry.ErrorCategory;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Stream;
import okhttp3.Headers;

/**
 * Anthropic's Message Batches: the requests go inline in one JSON body ({@code custom_id} and the
 * Messages {@code params}), progress is read from the batch, and the results are JSONL from the
 * batch's {@code results_url}, accepted only on the provider's own host.
 */
final class AnthropicBatches implements BatchProvider {

    /** The longest result line read, in characters. */
    static final int MAX_LINE_CHARS = 16 * 1024 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();

    /** How one item's request body is written and its answer read: the provider's own code. */
    interface Codec {
        String body(LLMRequest request) throws IOException;

        io.github.llm4j.model.LLMResponse read(JsonNode message, String model);
    }

    private final String baseUrl;
    private final BatchCapability capability;
    private final Codec codec;
    private final HttpClientWrapper http;
    private final Supplier<Headers> headers;

    AnthropicBatches(
            String baseUrl,
            BatchCapability capability,
            Codec codec,
            HttpClientWrapper http,
            Supplier<Headers> headers) {
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
        this.capability = Objects.requireNonNull(capability, "capability");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.http = Objects.requireNonNull(http, "http");
        this.headers = Objects.requireNonNull(headers, "headers");
    }

    @Override
    public String providerName() {
        return "anthropic";
    }

    @Override
    public BatchCapability capability(BatchKind kind, String model) {
        return kind == BatchKind.CHAT ? capability : BatchCapability.NONE;
    }

    @Override
    public void check(BatchItem item) {
        if (!(item instanceof ChatItem chat)) {
            throw new IllegalArgumentException("Anthropic batches chat items only");
        }
        if (chat.request().getGrounding() != null) {
            throw new InvalidRequestException("a grounded request cannot be batched");
        }
    }

    @Override
    public long sizeOf(BatchItem item) {
        return request(item).toString().getBytes(StandardCharsets.UTF_8).length + 1L;
    }

    @Override
    public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
        ObjectNode body = JSON.createObjectNode();
        ArrayNode requests = body.putArray("requests");
        for (BatchItem item : part) requests.add(request(item));
        return id(
                parse(http.withoutRetries().post(batches(), body.toString(), headers.get()))
                        .path("id")
                        .asText(null));
    }

    private ObjectNode request(BatchItem item) {
        check(item);
        ObjectNode request = JSON.createObjectNode();
        request.put("custom_id", item.id());
        try {
            request.set("params", JSON.readTree(codec.body(((ChatItem) item).request())));
        } catch (IOException e) {
            throw new InvalidRequestException("could not write the request: " + e.getMessage());
        }
        return request;
    }

    @Override
    public BatchProgress progress(String providerId) {
        JsonNode batch = batch(providerId);
        JsonNode c = batch.path("request_counts");
        boolean ended = "ended".equals(batch.path("processing_status").asText());
        int processing = c.path("processing").asInt(0);
        return new BatchProgress(
                ended,
                0,
                ended ? 0 : processing,
                c.path("succeeded").asInt(0),
                c.path("errored").asInt(0),
                c.path("expired").asInt(0),
                c.path("canceled").asInt(0));
    }

    @Override
    public Stream<BatchResult> results(String providerId) {
        String url = batch(providerId).path("results_url").asText(null);
        if (url == null || url.isBlank()) return Stream.empty();
        StreamingBody body = http.getStream(ownHost(url), headers.get());
        return body.lines(MAX_LINE_CHARS).map(this::result).onClose(body::close);
    }

    @Override
    public void cancel(String providerId) {
        http.post(batches() + "/" + id(providerId) + "/cancel", "{}", headers.get());
    }

    /** One result line: {@code custom_id} and a {@code result} of type succeeded, errored, … */
    BatchResult result(String text) {
        JsonNode line = parse(text);
        String id = line.path("custom_id").asText(null);
        if (id == null || id.isBlank()) {
            throw new ProviderException("anthropic", "a batch result line had no custom_id");
        }
        JsonNode result = line.path("result");
        switch (result.path("type").asText("")) {
            case "succeeded":
                try {
                    JsonNode message = result.path("message");
                    return new BatchResult.Succeeded(
                            id, codec.read(message, message.path("model").asText(null)));
                } catch (LLMException e) {
                    return new BatchResult.Failed(
                            id,
                            new BatchError(ErrorCategory.of(e), String.valueOf(e.getMessage())));
                }
            case "expired":
                return new BatchResult.Expired(id);
            case "canceled":
                return new BatchResult.Cancelled(id);
            default:
                JsonNode error = result.path("error").path("error");
                String type = error.path("type").asText("");
                String message = error.path("message").asText("the provider refused this item");
                return new BatchResult.Failed(id, new BatchError(category(type), message));
        }
    }

    private static ErrorCategory category(String type) {
        switch (type) {
            case "invalid_request_error":
                return ErrorCategory.INVALID_ARGUMENTS;
            case "authentication_error":
                return ErrorCategory.AUTHENTICATION;
            case "permission_error":
                return ErrorCategory.PERMISSION_DENIED;
            case "not_found_error":
                return ErrorCategory.NOT_FOUND;
            case "rate_limit_error":
                return ErrorCategory.RATE_LIMITED;
            case "api_error":
            case "overloaded_error":
                return ErrorCategory.SERVER_ERROR;
            default:
                return ErrorCategory.OTHER;
        }
    }

    /** A results URL from the provider is followed only on the provider's own host and scheme. */
    String ownHost(String url) {
        URI base = URI.create(baseUrl);
        URI given;
        try {
            given = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new ProviderException("anthropic", "the results URL is not a URL");
        }
        if (!Objects.equals(base.getScheme(), given.getScheme())
                || !Objects.equals(base.getHost(), given.getHost())
                || base.getPort() != given.getPort()) {
            throw new ProviderException(
                    "anthropic", "refused a results URL on another host: " + given.getHost());
        }
        return url;
    }

    private String batches() {
        return baseUrl + "/v1/messages/batches";
    }

    private JsonNode batch(String providerId) {
        return parse(http.get(batches() + "/" + id(providerId), headers.get()));
    }

    private static String id(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_\\-]{1,200}")) {
            throw new ProviderException("anthropic", "unexpected id from the provider");
        }
        return id;
    }

    private static JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new ProviderException("anthropic", "could not read the provider's reply", e);
        }
    }
}
