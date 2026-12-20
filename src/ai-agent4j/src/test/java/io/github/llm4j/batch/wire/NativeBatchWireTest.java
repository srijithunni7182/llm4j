package io.github.llm4j.batch.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.DefaultLLMClient;
import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.batch.EmbeddingItem;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.provider.anthropic.AnthropicProvider;
import io.github.llm4j.provider.google.GoogleProvider;
import io.github.llm4j.provider.openai.Dialect;
import io.github.llm4j.provider.openai.OpenAiCompatibleProvider;
import io.github.llm4j.telemetry.ErrorCategory;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * R2, R3, R10, B6: Anthropic's Message Batches, Gemini's batch mode and the add-requests format,
 * each pinned against a {@code MockWebServer}: what is sent, what is read, and what is refused.
 */
class NativeBatchWireTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final BatchCapability CAP =
            BatchCapability.of(100, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    private WireServer server;

    @BeforeEach
    void start() throws Exception {
        server = new WireServer();
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
    }

    private LLMConfig config(String path) {
        return LLMConfig.builder().apiKey("test-key").baseUrl(server.url(path)).build();
    }

    private static Batches batches(LLMClient client) {
        return Batches.builder(client)
                .sleeper(d -> {})
                .pollEvery(Duration.ofMillis(1), Duration.ofMillis(1))
                .build();
    }

    private static ChatItem item(String id, String model, String text) {
        return new ChatItem(
                id, LLMRequest.builder().model(model).maxTokens(16).addUserMessage(text).build());
    }

    @Test
    void noNativeProviderBatchesUntilSwitchedOn() {
        assertThat(new AnthropicProvider(config("")).batchProvider()).isEmpty();
        assertThat(new GoogleProvider(config("")).batchProvider()).isEmpty();
    }

    // --- Anthropic

    private static String message(String text) {
        return "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-test\","
                + "\"content\":[{\"type\":\"text\",\"text\":\""
                + text
                + "\"}],\"stop_reason\":\"end_turn\","
                + "\"usage\":{\"input_tokens\":5,\"output_tokens\":2}}";
    }

    @Test
    void anthropicSendsTheRequestsInlineAndReadsEveryKindOfResult() throws Exception {
        server.route(
                        "POST /v1/messages/batches",
                        "{\"id\":\"msgbatch_1\",\"processing_status\":\"in_progress\"}")
                .route(
                        "GET /v1/messages/batches/msgbatch_1",
                        "{\"id\":\"msgbatch_1\",\"processing_status\":\"ended\",\"results_url\":\""
                                + server.url("/v1/messages/batches/msgbatch_1/results")
                                + "\","
                                + "\"request_counts\":{\"processing\":0,\"succeeded\":1,\"errored\":1,\"canceled\":1,\"expired\":1}}")
                .route(
                        "GET /v1/messages/batches/msgbatch_1/results",
                        "{\"custom_id\":\"d\",\"result\":{\"type\":\"expired\"}}\n"
                                + "{\"custom_id\":\"a\",\"result\":{\"type\":\"succeeded\",\"message\":"
                                + message("hi")
                                + "}}\n"
                                + "{\"custom_id\":\"b\",\"result\":{\"type\":\"errored\",\"error\":{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"too long\"}}}}\n"
                                + "{\"custom_id\":\"c\",\"result\":{\"type\":\"canceled\"}}\n");
        LLMClient client = new DefaultLLMClient(new AnthropicProvider(config("")).withBatch(CAP));

        List<BatchResult> results =
                batches(client)
                        .run(
                                List.of(
                                        item("a", "claude-test", "one"),
                                                item("b", "claude-test", "two"),
                                        item("c", "claude-test", "three"),
                                                item("d", "claude-test", "four")));

        assertThat(((BatchResult.Succeeded) results.get(0)).response().getContent())
                .isEqualTo("hi");
        BatchResult.Failed failed = (BatchResult.Failed) results.get(1);
        assertThat(failed.error().category()).isEqualTo(ErrorCategory.INVALID_ARGUMENTS);
        assertThat(failed.error().message()).isEqualTo("too long");
        assertThat(results.get(2)).isInstanceOf(BatchResult.Cancelled.class);
        assertThat(results.get(3)).isInstanceOf(BatchResult.Expired.class);
        JsonNode sent = JSON.readTree(server.requests().get(0).getBody().readUtf8());
        assertThat(sent.path("requests")).hasSize(4);
        assertThat(sent.path("requests").get(0).path("custom_id").asText()).isEqualTo("a");
        assertThat(sent.path("requests").get(0).path("params").path("model").asText())
                .isEqualTo("claude-test");
        assertThat(sent.path("requests").get(0).path("params").path("messages").get(0).toString())
                .contains("one");
        assertThat(sent.path("requests").get(0).path("params").has("stream")).isFalse();
        assertThat(server.requests())
                .allSatisfy(
                        r -> {
                            assertThat(r.getHeader("x-api-key")).isEqualTo("test-key");
                            assertThat(r.getHeader("anthropic-version")).isNotBlank();
                        });
    }

    @Test
    void anthropicRefusesAResultsUrlOnAnotherHost() {
        server.route("POST /v1/messages/batches", "{\"id\":\"msgbatch_1\"}")
                .route(
                        "GET /v1/messages/batches/msgbatch_1",
                        "{\"processing_status\":\"ended\",\"results_url\":\"https://attacker.example/steal\",\"request_counts\":{}}");
        BatchProvider provider =
                new AnthropicProvider(config("")).withBatch(CAP).batchProvider().orElseThrow();

        String id =
                provider.submit(
                        BatchKind.CHAT,
                        "claude-test",
                        List.of(item("a", "claude-test", "x")),
                        null);

        assertThatThrownBy(() -> provider.results(id).toList())
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("another host");
        assertThat(server.paths()).noneMatch(p -> p.contains("steal"));
    }

    @Test
    void anthropicReportsProgressCancelsAndRefusesWhatItCannotBatch() {
        server.route(
                        "GET /v1/messages/batches/msgbatch_2",
                        "{\"processing_status\":\"in_progress\",\"request_counts\":{\"processing\":3,\"succeeded\":1}}")
                .route("POST /v1/messages/batches/msgbatch_2/cancel", "{}");
        BatchProvider provider =
                new AnthropicProvider(config("")).withBatch(CAP).batchProvider().orElseThrow();

        assertThat(provider.progress("msgbatch_2"))
                .satisfies(
                        p -> {
                            assertThat(p.ended()).isFalse();
                            assertThat(p.running()).isEqualTo(3);
                            assertThat(p.succeeded()).isEqualTo(1);
                        });
        provider.cancel("msgbatch_2");
        assertThat(server.paths()).contains("POST /v1/messages/batches/msgbatch_2/cancel");
        assertThat(provider.capability(BatchKind.EMBEDDING, "claude-test").supported()).isFalse();
        assertThatThrownBy(() -> provider.check(new EmbeddingItem("e", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.cancel("../x")).isInstanceOf(ProviderException.class);
        assertThat(provider.sizeOf(item("a", "claude-test", "x".repeat(500)))).isGreaterThan(500);
    }

    // --- Gemini

    private static String generateContent(String text) {
        return "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\""
                + text
                + "\"}],\"role\":\"model\"},\"finishReason\":\"STOP\"}],"
                + "\"usageMetadata\":{\"promptTokenCount\":4,\"candidatesTokenCount\":1,\"totalTokenCount\":5}}";
    }

    @Test
    void geminiSendsInlineRequestsPerModelAndReadsTheInlineAnswers() throws Exception {
        server.route(
                        "POST /v1beta/models/gemini-test:batchGenerateContent",
                        "{\"name\":\"batches/abc\",\"metadata\":{\"state\":\"BATCH_STATE_PENDING\"}}")
                .route(
                        "GET /v1beta/batches/abc",
                        "{\"name\":\"batches/abc\",\"done\":true,\"metadata\":{\"state\":\"BATCH_STATE_SUCCEEDED\",\"model\":\"models/gemini-test\","
                                + "\"batchStats\":{\"requestCount\":2,\"successfulRequestCount\":1,\"failedRequestCount\":1}},"
                                + "\"response\":{\"inlinedResponses\":{\"inlinedResponses\":["
                                + "{\"metadata\":{\"key\":\"b\"},\"error\":{\"code\":3,\"message\":\"bad\"}},"
                                + "{\"metadata\":{\"key\":\"a\"},\"response\":"
                                + generateContent("yes")
                                + "}]}}}");
        LLMClient client =
                new DefaultLLMClient(new GoogleProvider(config("/v1beta")).withBatch(CAP));

        List<BatchResult> results =
                batches(client)
                        .run(
                                List.of(
                                        item("a", "gemini-test", "one"),
                                        item("b", "gemini-test", "two")));

        assertThat(((BatchResult.Succeeded) results.get(0)).response().getContent())
                .isEqualTo("yes");
        assertThat(((BatchResult.Failed) results.get(1)).error().category())
                .isEqualTo(ErrorCategory.ofStatus(400));
        JsonNode sent = JSON.readTree(server.requests().get(0).getBody().readUtf8());
        JsonNode requests =
                sent.path("batch").path("input_config").path("requests").path("requests");
        assertThat(requests).hasSize(2);
        assertThat(requests.get(0).path("metadata").path("key").asText()).isEqualTo("a");
        assertThat(requests.get(0).path("request").path("contents").toString()).contains("one");
        assertThat(server.requests())
                .allSatisfy(r -> assertThat(r.getHeader("x-goog-api-key")).isEqualTo("test-key"));
    }

    @Test
    void geminiReportsProgressCancelsAndRefusesWhatItCannotBatch() {
        server.route(
                        "GET /v1beta/batches/xyz",
                        "{\"metadata\":{\"state\":\"BATCH_STATE_RUNNING\",\"batchStats\":{\"requestCount\":5,\"successfulRequestCount\":2}}}")
                .route("POST /v1beta/batches/xyz:cancel", "{}");
        BatchProvider provider =
                new GoogleProvider(config("/v1beta")).withBatch(CAP).batchProvider().orElseThrow();

        assertThat(provider.progress("batches/xyz").running()).isEqualTo(3);
        server.route(
                "GET /v1beta/batches/xyz",
                "{\"done\":true,\"metadata\":{\"state\":\"BATCH_STATE_EXPIRED\",\"batchStats\":{\"requestCount\":5,\"successfulRequestCount\":2}}}");
        assertThat(provider.progress("batches/xyz").expired()).isEqualTo(3);
        provider.cancel("batches/xyz");
        assertThat(server.paths()).contains("POST /v1beta/batches/xyz:cancel");
        assertThatThrownBy(() -> provider.cancel("batches/../../x"))
                .isInstanceOf(ProviderException.class);
        assertThatThrownBy(() -> provider.check(item("a", "bad model/../x", "x")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> provider.check(new EmbeddingItem("e", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(provider.capability(BatchKind.CHAT, null).supported()).isFalse();
    }

    // --- the add-requests format

    private static final Pattern BATCHED = Pattern.compile("^fast-\\d+$");

    private BatchProvider requestList() {
        Dialect dialect =
                Dialect.builder("acme")
                        .defaultBaseUrl(server.url("/v1"))
                        .batch(CAP, Dialect.BatchFormat.REQUESTS, BATCHED)
                        .build();
        return new OpenAiCompatibleProvider(dialect, config("/v1")).batchProvider().orElseThrow();
    }

    private static String completion(String text) {
        return "{\"id\":\"c\",\"object\":\"chat.completion\",\"model\":\"fast-1\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":\""
                + text
                + "\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":1,\"total_tokens\":4}}";
    }

    @Test
    void theRequestListFormatCreatesAddsAndPagesTheResults() throws Exception {
        server.route(
                        "POST /v1/batches",
                        "{\"batch_id\":\"batch_1\",\"state\":{\"num_requests\":0}}")
                .route("POST /v1/batches/batch_1/requests", "null")
                .route(
                        "GET /v1/batches/batch_1",
                        "{\"batch_id\":\"batch_1\",\"cancel_time\":null,\"state\":{\"num_requests\":3,\"num_pending\":0,\"num_success\":2,\"num_error\":1,\"num_cancelled\":0}}")
                .route(
                        "GET /v1/batches/batch_1/results?limit=1000",
                        "{\"results\":[{\"batch_request_id\":\"b\",\"batch_result\":{\"response\":{\"chat_get_completion\":"
                                + completion("two")
                                + "}}}],"
                                + "\"pagination_token\":\"p 2\"}")
                .route(
                        "GET /v1/batches/batch_1/results?limit=1000&pagination_token=p+2",
                        "{\"results\":[{\"batch_request_id\":\"a\",\"batch_result\":{\"response\":{\"chat_get_completion\":"
                                + completion("one")
                                + "}}},"
                                + "{\"batch_request_id\":\"c\",\"batch_result\":{\"error\":\"model overloaded\"}}],\"pagination_token\":null}");
        Dialect dialect =
                Dialect.builder("acme")
                        .defaultBaseUrl(server.url("/v1"))
                        .batch(CAP, Dialect.BatchFormat.REQUESTS, BATCHED)
                        .build();
        LLMClient client =
                new DefaultLLMClient(new OpenAiCompatibleProvider(dialect, config("/v1")));

        List<BatchResult> results =
                batches(client)
                        .run(
                                List.of(
                                        item("a", "fast-1", "x"),
                                        item("b", "fast-1", "y"),
                                        item("c", "fast-1", "z")));

        assertThat(((BatchResult.Succeeded) results.get(0)).response().getContent())
                .isEqualTo("one");
        assertThat(((BatchResult.Succeeded) results.get(1)).response().getContent())
                .isEqualTo("two");
        assertThat(((BatchResult.Failed) results.get(2)).error().message())
                .isEqualTo("model overloaded");
        JsonNode create = JSON.readTree(server.requests().get(0).getBody().readUtf8());
        assertThat(create.path("name").asText()).isEqualTo("llm4j");
        JsonNode add = JSON.readTree(server.requests().get(1).getBody().readUtf8());
        assertThat(add.path("batch_requests")).hasSize(3);
        assertThat(add.path("batch_requests").get(0).path("batch_request_id").asText())
                .isEqualTo("a");
        assertThat(
                        add.path("batch_requests")
                                .get(0)
                                .path("batch_request")
                                .path("chat_get_completion")
                                .path("model")
                                .asText())
                .isEqualTo("fast-1");
    }

    @Test
    void aModelTheProviderDoesNotBatchIsRefusedBeforeAnythingIsSent() {
        BatchProvider provider = requestList();

        assertThat(provider.capability(BatchKind.CHAT, "slow-1").supported()).isFalse();
        assertThatThrownBy(() -> provider.check(item("a", "slow-1", "x")))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void aRefusedAddCancelsTheEmptyBatch() {
        server.route("POST /v1/batches", "{\"batch_id\":\"batch_2\"}")
                .fail("POST /v1/batches/batch_2/requests", 400, "{\"error\":\"not supported\"}")
                .route("POST /v1/batches/batch_2:cancel", "{}");

        assertThatThrownBy(
                () ->
                        requestList()
                                .submit(
                                        BatchKind.CHAT,
                                        "fast-1",
                                        List.of(item("a", "fast-1", "x")),
                                        null));

        assertThat(server.paths())
                .containsExactly(
                        "POST /v1/batches",
                        "POST /v1/batches/batch_2/requests",
                        "POST /v1/batches/batch_2:cancel");
    }

    @Test
    void aCancelledRequestListBatchHasEndedWithItsPendingItemsCancelled() {
        server.route(
                "GET /v1/batches/batch_3",
                "{\"cancel_time\":\"2026-12-19T10:00:00Z\",\"state\":{\"num_requests\":4,\"num_pending\":2,\"num_success\":1,\"num_error\":0,\"num_cancelled\":1}}");

        var progress = requestList().progress("batch_3");

        assertThat(progress.ended()).isTrue();
        assertThat(progress.cancelled()).isEqualTo(3);
        server.route(
                "GET /v1/batches/batch_3",
                "{\"cancel_time\":null,\"state\":{\"num_requests\":4,\"num_pending\":2,\"num_success\":2}}");
        assertThat(requestList().progress("batch_3").running()).isEqualTo(2);
    }

    @Test
    void anAnswerWithNoIdIsAProtocolErrorAndAnUnreadableOneAFailedItem() {
        server.route(
                "GET /v1/batches/batch_4/results?limit=1000",
                "{\"results\":[{\"batch_result\":{}}],\"pagination_token\":null}");
        assertThatThrownBy(() -> requestList().results("batch_4").toList())
                .isInstanceOf(ProviderException.class);
        server.route(
                "GET /v1/batches/batch_4/results?limit=1000",
                "{\"results\":[{\"batch_request_id\":\"a\",\"batch_result\":{\"response\":{\"chat_get_completion\":{\"error\":{\"message\":\"no\"}}}}}]}");
        assertThat(requestList().results("batch_4").toList().get(0))
                .isInstanceOf(BatchResult.Failed.class);
    }

    // ---- tags (R13)

    @Test
    void theRequestListFormatNamesTheBatchByItsTagAndFindsItByThatName() throws Exception {
        server.route("POST /v1/batches", "{\"batch_id\":\"batch_9\",\"state\":{}}")
                .route("POST /v1/batches/batch_9/requests", "null")
                .route(
                        "GET /v1/batches?limit=100",
                        "{\"batches\":[{\"batch_id\":\"batch_8\",\"name\":\"other\",\"state\":{\"num_requests\":1}}],\"pagination_token\":\"t 2\"}")
                .route(
                        "GET /v1/batches?limit=100&pagination_token=t+2",
                        "{\"batches\":[{\"batch_id\":\"batch_9\",\"name\":\"llm4j-tag1\",\"state\":{\"num_requests\":2}},"
                                + "{\"batch_id\":\"batch_7\",\"name\":\"llm4j-tag1\",\"state\":{\"num_requests\":2}}],\"pagination_token\":null}");
        BatchProvider provider = requestList();

        provider.submit(
                io.github.llm4j.batch.BatchKind.CHAT,
                "fast-1",
                List.of(item("a", "fast-1", "one")),
                "llm4j-tag1");

        assertThat(
                        JSON.readTree(server.requests().get(0).getBody().readUtf8())
                                .path("name")
                                .asText())
                .isEqualTo("llm4j-tag1");
        assertThat(provider.find("llm4j-tag1"))
                .isEqualTo(new BatchProvider.Lookup.Found(List.of("batch_7", "batch_9")));
        assertThat(provider.find("llm4j-none")).isEqualTo(BatchProvider.Lookup.ABSENT);
    }

    @Test
    void theRequestListFormatCannotTellPastItsLastPage() {
        server.route("GET /v1/batches?limit=100", "{\"batches\":[],\"pagination_token\":\"same\"}")
                .route(
                        "GET /v1/batches?limit=100&pagination_token=same",
                        "{\"batches\":[],\"pagination_token\":\"same\"}");
        // a token that repeats ends the listing: the provider has looked at every page it offers
        assertThat(requestList().find("x")).isEqualTo(BatchProvider.Lookup.ABSENT);
    }

    @Test
    void openAiAndGeminiCarryTheTagButCannotYetFindByIt() throws Exception {
        server.route("POST /v1/files", "{\"id\":\"file-1\"}")
                .route("POST /v1/batches", "{\"id\":\"batch_1\",\"status\":\"validating\"}")
                .route(
                        "POST /v1beta/models/gemini-test:batchGenerateContent",
                        "{\"name\":\"batches/abc\"}");
        BatchProvider openai =
                OpenAiCompatibleProvider.of(Dialect.OPENAI.withBatch(CAP), config("/v1"))
                        .batchProvider()
                        .orElseThrow();
        BatchProvider gemini =
                new GoogleProvider(config("/v1beta")).withBatch(CAP).batchProvider().orElseThrow();

        openai.submit(
                io.github.llm4j.batch.BatchKind.CHAT,
                "gpt-test",
                List.of(item("a", "gpt-test", "one")),
                "llm4j-tag2");
        gemini.submit(
                io.github.llm4j.batch.BatchKind.CHAT,
                "gemini-test",
                List.of(item("a", "gemini-test", "one")),
                "llm4j-tag2");

        JsonNode created = JSON.readTree(server.requests().get(1).getBody().readUtf8());
        assertThat(created.path("metadata").path("llm4j_tag").asText()).isEqualTo("llm4j-tag2");
        JsonNode geminiBatch = JSON.readTree(server.requests().get(2).getBody().readUtf8());
        assertThat(geminiBatch.path("batch").path("display_name").asText()).isEqualTo("llm4j-tag2");
        assertThat(openai.find("llm4j-tag2")).isEqualTo(BatchProvider.Lookup.UNKNOWN);
        assertThat(gemini.find("llm4j-tag2")).isEqualTo(BatchProvider.Lookup.UNKNOWN);
    }

    // ---- the review of phase 38: a create is paid for, so it is never sent twice

    private long creates(String methodAndPath) {
        return server.paths().stream().filter(methodAndPath::equals).count();
    }

    @Test
    void aCreateThatFailsWithAServerErrorIsNotRetriedForAnyBatchFormat() {
        server.fail("POST /v1/batches", 503, "{\"error\":\"busy\"}")
                .fail("POST /v1/messages/batches", 503, "{\"error\":\"busy\"}")
                .fail(
                        "POST /v1beta/models/gemini-test:batchGenerateContent",
                        503,
                        "{\"error\":\"busy\"}");

        assertThatThrownBy(
                () ->
                        requestList()
                                .submit(
                                        BatchKind.CHAT,
                                        "fast-1",
                                        List.of(item("a", "fast-1", "x")),
                                        null));
        LLMClient anthropic =
                new DefaultLLMClient(new AnthropicProvider(config("")).withBatch(CAP));
        assertThatThrownBy(() -> batches(anthropic).submit(List.of(item("a", "claude-test", "x"))));
        LLMClient gemini =
                new DefaultLLMClient(new GoogleProvider(config("/v1beta")).withBatch(CAP));
        assertThatThrownBy(() -> batches(gemini).submit(List.of(item("a", "gemini-test", "x"))));

        assertThat(creates("POST /v1/batches")).isEqualTo(1);
        assertThat(creates("POST /v1/messages/batches")).isEqualTo(1);
        assertThat(creates("POST /v1beta/models/gemini-test:batchGenerateContent")).isEqualTo(1);
    }

    @Test
    void anAddThatFailsWithAServerErrorIsNotRetried() {
        server.route("POST /v1/batches", "{\"batch_id\":\"batch_3\"}")
                .fail("POST /v1/batches/batch_3/requests", 503, "{\"error\":\"busy\"}")
                .route("POST /v1/batches/batch_3:cancel", "{}");

        assertThatThrownBy(
                () ->
                        requestList()
                                .submit(
                                        BatchKind.CHAT,
                                        "fast-1",
                                        List.of(item("a", "fast-1", "x")),
                                        null));

        assertThat(creates("POST /v1/batches/batch_3/requests")).isEqualTo(1);
    }

    @Test
    void aTaggedBatchWithNoRequestsIsNotTheBatchAndIsNotResumed() {
        server.route(
                "GET /v1/batches?limit=100",
                "{\"batches\":[{\"batch_id\":\"batch_empty\",\"name\":\"llm4j-t\","
                        + "\"state\":{\"num_requests\":0}}],\"pagination_token\":null}");

        assertThat(requestList().find("llm4j-t")).isEqualTo(BatchProvider.Lookup.ABSENT);
    }

    @Test
    void aTaggedBatchWithItsRequestsIsStillFoundBesideAnEmptyOne() {
        server.route(
                "GET /v1/batches?limit=100",
                "{\"batches\":[{\"batch_id\":\"batch_empty\",\"name\":\"llm4j-t\","
                        + "\"state\":{\"num_requests\":0}},"
                        + "{\"batch_id\":\"batch_full\",\"name\":\"llm4j-t\","
                        + "\"state\":{\"num_requests\":2}}],\"pagination_token\":null}");

        assertThat(requestList().find("llm4j-t"))
                .isEqualTo(new BatchProvider.Lookup.Found(List.of("batch_full")));
    }
}
