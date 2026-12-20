package io.github.llm4j.provider.openai;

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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Spliterators;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import okhttp3.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The batch format where a batch is created empty and its requests are added to it ({@link
 * Dialect.BatchFormat#REQUESTS}): {@code POST <base>/batches} with a name, then {@code POST
 * <base>/batches/{id}/requests} with each chat completion request and its id; progress from the
 * batch's {@code state} counters; the answers paged from {@code GET <base>/batches/{id}/results};
 * {@code POST <base>/batches/{id}:cancel} to stop it.
 *
 * <p>A part's requests go in one call, so the capability's byte limit must not exceed what one call
 * may carry. If adding them fails, the empty batch is cancelled before the error is thrown.
 */
final class RequestListBatches implements BatchProvider {

    /** How many pages of the batch list {@link #find} reads before it gives up. */
    static final int MAX_LOOKUP_PAGES = 20;

    /** Answers asked for per page of results (the vendor's largest). */
    static final int PAGE = 1000;

    private static final Logger logger = LoggerFactory.getLogger(RequestListBatches.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** One chat request's body, exactly as a call sends it, and one answer read as a call's. */
    interface Codec {
        String body(LLMRequest request) throws IOException;

        LLMResponse read(String body, String model);
    }

    private final String providerName;
    private final String baseUrl;
    private final Function<String, BatchCapability> capability;
    private final Codec codec;
    private final HttpClientWrapper http;
    private final Supplier<Headers> headers;

    RequestListBatches(
            String providerName,
            String baseUrl,
            Function<String, BatchCapability> capability,
            Codec codec,
            HttpClientWrapper http,
            Supplier<Headers> headers) {
        this.providerName = Objects.requireNonNull(providerName, "providerName");
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
        this.capability = Objects.requireNonNull(capability, "capability");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.http = Objects.requireNonNull(http, "http");
        this.headers = Objects.requireNonNull(headers, "headers");
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public BatchCapability capability(BatchKind kind, String model) {
        if (kind != BatchKind.CHAT || model == null) return BatchCapability.NONE;
        BatchCapability c = capability.apply(model);
        return c == null ? BatchCapability.NONE : c;
    }

    /**
     * Refuses an item the provider would refuse with the whole call: not a chat item, grounded, or
     * on a model that does not take batches.
     */
    @Override
    public void check(BatchItem item) {
        if (!(item instanceof ChatItem chat)) {
            throw new IllegalArgumentException(providerName + " batches chat items only");
        }
        if (chat.request().getGrounding() != null) {
            throw new InvalidRequestException("a grounded request cannot be batched");
        }
        String model = chat.request().getModel();
        if (!capability(BatchKind.CHAT, model).supported()) {
            throw new InvalidRequestException(
                    providerName + " does not batch model " + model + "; run it as ordinary calls");
        }
    }

    @Override
    public long sizeOf(BatchItem item) {
        return entry(item).toString().getBytes(StandardCharsets.UTF_8).length + 1L;
    }

    @Override
    public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
        ObjectNode create = JSON.createObjectNode().put("name", tag != null ? tag : "llm4j");
        String id =
                safeId(
                        parse(
                                        http.withoutRetries()
                                                .post(
                                                        baseUrl + "/batches",
                                                        create.toString(),
                                                        headers.get()))
                                .path("batch_id")
                                .asText(null));
        ObjectNode add = JSON.createObjectNode();
        ArrayNode requests = add.putArray("batch_requests");
        for (BatchItem item : part) requests.add(entry(item));
        try {
            http.withoutRetries()
                    .post(baseUrl + "/batches/" + id + "/requests", add.toString(), headers.get());
        } catch (RuntimeException refused) {
            try {
                cancel(id);
            } catch (RuntimeException cancelFailed) {
                refused.addSuppressed(cancelFailed);
                logger.warn("could not cancel the empty batch {} at {}", id, providerName);
            }
            throw refused;
        }
        return id;
    }

    private ObjectNode entry(BatchItem item) {
        check(item);
        ObjectNode entry = JSON.createObjectNode();
        entry.put("batch_request_id", item.id());
        try {
            entry.putObject("batch_request")
                    .set(
                            "chat_get_completion",
                            JSON.readTree(codec.body(((ChatItem) item).request())));
        } catch (IOException e) {
            throw new InvalidRequestException("could not write the request: " + e.getMessage());
        }
        return entry;
    }

    @Override
    public BatchProgress progress(String providerId) {
        JsonNode batch = batch(providerId);
        JsonNode s = batch.path("state");
        int total = s.path("num_requests").asInt(0);
        int pending = s.path("num_pending").asInt(0);
        int ok = s.path("num_success").asInt(0);
        int failed = s.path("num_error").asInt(0);
        int cancelled = s.path("num_cancelled").asInt(0);
        boolean stopped =
                !batch.path("cancel_time").isMissingNode() && !batch.path("cancel_time").isNull();
        boolean ended = (total > 0 && pending == 0) || stopped;
        return new BatchProgress(
                ended, 0, ended ? 0 : pending, ok, failed, 0, cancelled + (ended ? pending : 0));
    }

    @Override
    public Stream<BatchResult> results(String providerId) {
        String id = safeId(providerId);
        Iterator<BatchResult> pages =
                new Iterator<>() {
                    private final Deque<JsonNode> page = new ArrayDeque<>();
                    private String token;
                    private boolean last;

                    @Override
                    public boolean hasNext() {
                        while (page.isEmpty() && !last) {
                            String url =
                                    baseUrl
                                            + "/batches/"
                                            + id
                                            + "/results?limit="
                                            + PAGE
                                            + (token == null
                                                    ? ""
                                                    : "&pagination_token=" + encode(token));
                            JsonNode reply = parse(http.get(url, headers.get()));
                            reply.path("results").forEach(page::add);
                            JsonNode next = reply.path("pagination_token");
                            String nextToken = next.isNull() ? null : next.asText(null);
                            if (nextToken == null || nextToken.isBlank() || nextToken.equals(token))
                                last = true;
                            token = nextToken;
                        }
                        return !page.isEmpty();
                    }

                    @Override
                    public BatchResult next() {
                        if (!hasNext()) throw new NoSuchElementException();
                        return result(page.poll());
                    }
                };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(pages, 0), false);
    }

    /**
     * One answer: {@code batch_request_id} and a {@code batch_result} with a response or an error.
     */
    BatchResult result(JsonNode entry) {
        String id = entry.path("batch_request_id").asText(null);
        if (id == null || id.isBlank()) {
            throw new ProviderException(providerName, "a batch answer had no batch_request_id");
        }
        JsonNode result = entry.path("batch_result");
        JsonNode response = result.path("response").path("chat_get_completion");
        if (response.isObject()) {
            try {
                return new BatchResult.Succeeded(
                        id, codec.read(response.toString(), response.path("model").asText(null)));
            } catch (LLMException e) {
                return new BatchResult.Failed(
                        id, new BatchError(ErrorCategory.of(e), String.valueOf(e.getMessage())));
            }
        }
        String error = result.path("error").asText("");
        if (error.isBlank())
            error = entry.path("error_message").asText("the provider gave no answer for this item");
        return new BatchResult.Failed(id, new BatchError(ErrorCategory.OTHER, error));
    }

    @Override
    public void cancel(String providerId) {
        http.post(baseUrl + "/batches/" + safeId(providerId) + ":cancel", "{}", headers.get());
    }

    /**
     * Lists the account's batches page by page and returns those named {@code tag}. Verified
     * against the live API on 2026-12-19: a batch's {@code name} is listed as it was given. Past
     * {@value #MAX_LOOKUP_PAGES} pages it cannot be sure, and says so.
     */
    @Override
    public Lookup find(String tag) {
        Objects.requireNonNull(tag, "tag");
        List<String> found = new ArrayList<>();
        String token = null;
        for (int page = 0; page < MAX_LOOKUP_PAGES; page++) {
            JsonNode reply =
                    parse(
                            http.get(
                                    baseUrl
                                            + "/batches?limit=100"
                                            + (token == null
                                                    ? ""
                                                    : "&pagination_token=" + encode(token)),
                                    headers.get()));
            for (JsonNode batch : reply.path("batches")) {
                // a tagged batch with no requests is one whose add never arrived (the process
                // stopped between the two calls): nothing runs in it, so it is not the batch
                if (tag.equals(batch.path("name").asText(null))
                        && batch.path("state").path("num_requests").asInt(0) > 0)
                    found.add(safeId(batch.path("batch_id").asText(null)));
            }
            JsonNode next = reply.path("pagination_token");
            String nextToken = next.isTextual() && !next.asText().isBlank() ? next.asText() : null;
            if (nextToken == null || nextToken.equals(token)) {
                return found.isEmpty() ? Lookup.ABSENT : new Lookup.Found(reverse(found));
            }
            token = nextToken;
        }
        return found.isEmpty() ? Lookup.UNKNOWN : new Lookup.Found(reverse(found));
    }

    /** The list newest first, as the API lists it, turned oldest first. */
    private static List<String> reverse(List<String> newestFirst) {
        List<String> oldestFirst = new ArrayList<>(newestFirst);
        java.util.Collections.reverse(oldestFirst);
        return oldestFirst;
    }

    private JsonNode batch(String providerId) {
        return parse(http.get(baseUrl + "/batches/" + safeId(providerId), headers.get()));
    }

    private static String encode(String token) {
        return java.net.URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private String safeId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_\\-]{1,200}")) {
            throw new ProviderException(providerName, "unexpected id from the provider");
        }
        return id;
    }

    private JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new ProviderException(providerName, "could not read the provider's reply", e);
        }
    }
}
