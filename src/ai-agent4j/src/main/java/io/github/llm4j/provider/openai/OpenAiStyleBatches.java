package io.github.llm4j.provider.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchError;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.exception.LLMException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.http.HttpClientWrapper;
import io.github.llm4j.http.StreamingBody;
import io.github.llm4j.telemetry.ErrorCategory;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.Spliterators;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import okhttp3.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OpenAI's batch API, which OpenAI-compatible servers may also offer: the items are written as one
 * JSONL file, uploaded to {@code <base>/files} with purpose {@code batch}, and run by {@code POST
 * <base>/batches}; the answers come back as an output file and an error file, one line per item,
 * keyed by {@code custom_id}.
 *
 * <p>Every request resolves the key afresh through the headers supplier, so a batch holds no key
 * between calls. Every URL is built from the configured base URL, never taken from a reply. Results
 * are streamed line by line with a limit per line ({@link #MAX_LINE_CHARS}). After the results have
 * been read to the end, the input, output and error files are deleted at the provider, unless the
 * caller asked to keep them; a failed delete is logged, never thrown over good results.
 *
 * <p>What is sent and read for one item is the {@link LineCodec}'s business: chat completions, the
 * Responses API and embeddings each have one.
 */
public final class OpenAiStyleBatches implements BatchProvider {

    /** The longest result line read, in characters (an answer or an embedding vector). */
    public static final int MAX_LINE_CHARS = 16 * 1024 * 1024;

    /**
     * What OpenAI's documentation said on 2026-12-19: up to 50,000 requests and 200 MB in one input
     * file, answered within 24 hours, at half the price. Not yet confirmed by a recorded batch
     * (decision B6), so no provider uses it by default; declare it to switch batches on.
     */
    public static final BatchCapability OPENAI_DOCUMENTED =
            BatchCapability.of(
                    50_000, 200L * 1024 * 1024, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    private static final Logger logger = LoggerFactory.getLogger(OpenAiStyleBatches.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> ENDED = Set.of("completed", "failed", "expired", "cancelled");

    /** What one item looks like on the wire, and how its answer is read. */
    public interface LineCodec {
        /** The kind of item this codec writes; others are refused. */
        BatchKind kind();

        /**
         * The JSON request body for one item, exactly as an ordinary call would send it.
         *
         * @throws IllegalArgumentException or {@link InvalidRequestException} when the item cannot
         *     be sent this way
         */
        String body(BatchItem item, String model);

        /** One item's answer from a successful (200) response body. */
        BatchResult read(String id, JsonNode body, String model);
    }

    private final String providerName;
    private final String baseUrl;
    private final String endpoint;
    private final LineCodec codec;
    private final Function<String, BatchCapability> capability;
    private final HttpClientWrapper http;
    private final Supplier<Headers> headers;
    private final boolean keepFiles;

    /**
     * @param providerName the provider's name, for errors
     * @param baseUrl the provider's base URL, such as {@code https://api.openai.com/v1}
     * @param path the call's path under the base URL, such as {@code /chat/completions}
     * @param codec how an item is written and read
     * @param capability what the provider supports per model; {@link BatchCapability#NONE} for
     *     models it does not batch
     * @param http the HTTP layer, shared with the provider's ordinary calls
     * @param headers the request headers, with the key resolved for this host on every call
     * @param keepFiles true to leave the input and result files at the provider
     */
    public OpenAiStyleBatches(
            String providerName,
            String baseUrl,
            String path,
            LineCodec codec,
            Function<String, BatchCapability> capability,
            HttpClientWrapper http,
            Supplier<Headers> headers,
            boolean keepFiles) {
        this.providerName = Objects.requireNonNull(providerName, "providerName");
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl").replaceAll("/+$", "");
        this.endpoint = endpointPath(this.baseUrl, Objects.requireNonNull(path, "path"));
        this.codec = Objects.requireNonNull(codec, "codec");
        this.capability = Objects.requireNonNull(capability, "capability");
        this.http = Objects.requireNonNull(http, "http");
        this.headers = Objects.requireNonNull(headers, "headers");
        this.keepFiles = keepFiles;
    }

    /** The path the batch names for each line: the base URL's path followed by the call's. */
    static String endpointPath(String baseUrl, String path) {
        String basePath = URI.create(baseUrl).getPath();
        return (basePath == null ? "" : basePath.replaceAll("/+$", "")) + path;
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public BatchCapability capability(BatchKind kind, String model) {
        if (kind != codec.kind()) return BatchCapability.NONE;
        BatchCapability c = capability.apply(model);
        return c == null ? BatchCapability.NONE : c;
    }

    @Override
    public void check(BatchItem item) {
        BatchKind kind = item.kind();
        if (kind != codec.kind()) {
            throw new IllegalArgumentException(
                    providerName + " batches " + codec.kind() + " items here, not " + kind);
        }
    }

    @Override
    public long sizeOf(BatchItem item) {
        return line(item, "model").getBytes(StandardCharsets.UTF_8).length + 1L;
    }

    @Override
    public String submit(BatchKind kind, String model, List<BatchItem> part) {
        StringBuilder file = new StringBuilder();
        for (BatchItem item : part) file.append(line(item, model)).append('\n');
        String fileId =
                id(
                        http.postFile(
                                baseUrl + "/files",
                                Map.of("purpose", "batch"),
                                "file",
                                "llm4j-batch.jsonl",
                                file.toString().getBytes(StandardCharsets.UTF_8),
                                "application/jsonl",
                                headers.get()),
                        "file upload");
        ObjectNode create = JSON.createObjectNode();
        create.put("input_file_id", fileId);
        create.put("endpoint", endpoint);
        create.put("completion_window", "24h");
        try {
            return id(http.post(baseUrl + "/batches", create.toString(), headers.get()), "batch");
        } catch (RuntimeException refused) {
            deleteFile(fileId);
            throw refused;
        }
    }

    private String line(BatchItem item, String model) {
        check(item);
        ObjectNode line = JSON.createObjectNode();
        line.put("custom_id", item.id());
        line.put("method", "POST");
        line.put("url", endpoint);
        line.set("body", parse(codec.body(item, model)));
        return line.toString();
    }

    @Override
    public BatchProgress progress(String providerId) {
        JsonNode batch = batch(providerId);
        String status = batch.path("status").asText("");
        JsonNode counts = batch.path("request_counts");
        int total = counts.path("total").asInt(0);
        int completed = counts.path("completed").asInt(0);
        int failed = counts.path("failed").asInt(0);
        int open = Math.max(0, total - completed - failed);
        boolean ended = ENDED.contains(status);
        int expired = ended && status.equals("expired") ? open : 0;
        int cancelled = ended && status.equals("cancelled") ? open : 0;
        int queued = !ended && status.equals("validating") ? open : 0;
        int running = !ended && !status.equals("validating") ? open : 0;
        return new BatchProgress(ended, queued, running, completed, failed, expired, cancelled);
    }

    @Override
    public Stream<BatchResult> results(String providerId) {
        JsonNode batch = batch(providerId);
        List<String> files = new ArrayList<>();
        for (String field : List.of("output_file_id", "error_file_id")) {
            String id = batch.path(field).asText(null);
            if (id != null && !id.isBlank()) files.add(id);
        }
        List<String> toDelete = new ArrayList<>(files);
        String input = batch.path("input_file_id").asText(null);
        if (input != null && !input.isBlank()) toDelete.add(input);
        Iterator<BatchResult> lines = new FileLines(files);
        Iterator<BatchResult> deletingAtEnd =
                new Iterator<>() {
                    private boolean deleted;

                    @Override
                    public boolean hasNext() {
                        boolean more = lines.hasNext();
                        if (!more && !deleted) {
                            deleted = true;
                            if (!keepFiles) toDelete.forEach(OpenAiStyleBatches.this::deleteFile);
                        }
                        return more;
                    }

                    @Override
                    public BatchResult next() {
                        if (!hasNext()) throw new NoSuchElementException();
                        return lines.next();
                    }
                };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(deletingAtEnd, 0), false)
                .onClose(((FileLines) lines)::close);
    }

    @Override
    public void cancel(String providerId) {
        http.post(baseUrl + "/batches/" + safeId(providerId) + "/cancel", "{}", headers.get());
    }

    /** One result line: {@code custom_id}, and a {@code response} or an {@code error}. */
    BatchResult result(String text, String model) {
        JsonNode line = parse(text);
        String id = line.path("custom_id").asText(null);
        if (id == null || id.isBlank()) {
            throw new ProviderException(providerName, "a batch result line had no custom_id");
        }
        JsonNode response = line.path("response");
        int status = response.path("status_code").asInt(0);
        JsonNode error = line.path("error");
        boolean noError = error.isMissingNode() || error.isNull();
        if (status == 200 && noError) {
            try {
                return codec.read(id, response.path("body"), model);
            } catch (LLMException e) {
                return new BatchResult.Failed(id, new BatchError(ErrorCategory.of(e), message(e)));
            }
        }
        if (noError) error = response.path("body").path("error");
        String message = error.path("message").asText("");
        if (message.isBlank())
            message = error.path("code").asText("the provider refused this item");
        ErrorCategory category = status > 0 ? ErrorCategory.ofStatus(status) : ErrorCategory.OTHER;
        return new BatchResult.Failed(id, new BatchError(category, message));
    }

    private static String message(LLMException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private JsonNode batch(String providerId) {
        return parse(http.get(baseUrl + "/batches/" + safeId(providerId), headers.get()));
    }

    private void deleteFile(String fileId) {
        try {
            http.delete(baseUrl + "/files/" + safeId(fileId), headers.get());
        } catch (RuntimeException e) {
            logger.warn(
                    "could not delete file {} at {}; delete it there by hand: {}",
                    fileId,
                    providerName,
                    e.getMessage());
        }
    }

    /** An id from the provider goes into a URL path: only the characters ids are made of. */
    private String safeId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_\\-]{1,200}")) {
            throw new ProviderException(providerName, "unexpected id from the provider");
        }
        return id;
    }

    private String id(String reply, String what) {
        String id = parse(reply).path("id").asText(null);
        if (id == null || id.isBlank()) {
            throw new ProviderException(providerName, "the " + what + " reply had no id");
        }
        return safeId(id);
    }

    private JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new ProviderException(providerName, "could not read the provider's reply", e);
        }
    }

    /** The result files' lines, one file after the other, each streamed. */
    private final class FileLines implements Iterator<BatchResult>, AutoCloseable {
        private final Iterator<String> fileIds;
        private StreamingBody body;
        private Iterator<String> lines = java.util.Collections.emptyIterator();

        FileLines(List<String> fileIds) {
            this.fileIds = fileIds.iterator();
        }

        @Override
        public boolean hasNext() {
            while (!lines.hasNext()) {
                if (body != null) {
                    body.close();
                    body = null;
                }
                if (!fileIds.hasNext()) return false;
                body =
                        http.getStream(
                                baseUrl + "/files/" + safeId(fileIds.next()) + "/content",
                                headers.get());
                lines = body.lines(MAX_LINE_CHARS).iterator();
            }
            return true;
        }

        @Override
        public BatchResult next() {
            if (!hasNext()) throw new NoSuchElementException();
            return result(lines.next(), null);
        }

        @Override
        public void close() {
            if (body != null) body.close();
        }
    }
}
