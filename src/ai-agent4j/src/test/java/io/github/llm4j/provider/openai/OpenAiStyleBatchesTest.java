package io.github.llm4j.provider.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.DefaultLLMClient;
import io.github.llm4j.agent.rag.embedding.OpenAiEmbeddingProvider;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchHandle;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.batch.EmbeddingItem;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.ProviderException;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.telemetry.ErrorCategory;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * R2, R3, R10, R21, B6, B7, B9: OpenAI's batch format, pinned against a {@code MockWebServer}:
 * every request it sends, the results it reads and the files it deletes.
 */
class OpenAiStyleBatchesTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final BatchCapability DECLARED =
            BatchCapability.of(100, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    private MockWebServer server;
    private final List<RecordedRequest> requests = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Function<RecordedRequest, MockResponse>> routes =
            new ConcurrentHashMap<>();

    @BeforeEach
    void start() throws Exception {
        server = new MockWebServer();
        server.setDispatcher(
                new Dispatcher() {
                    @Override
                    public MockResponse dispatch(RecordedRequest request) {
                        requests.add(request);
                        String key = request.getMethod() + " " + request.getPath();
                        Function<RecordedRequest, MockResponse> route = routes.get(key);
                        return route != null
                                ? route.apply(request)
                                : new MockResponse().setResponseCode(404).setBody("{}");
                    }
                });
        server.start();
    }

    @AfterEach
    void stop() throws Exception {
        server.shutdown();
    }

    private void route(String methodAndPath, String body) {
        routes.put(methodAndPath, r -> json(body));
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }

    private LLMConfig config() {
        return LLMConfig.builder()
                .apiKey("sk-test-000")
                .baseUrl(server.url("/v1").toString())
                .build();
    }

    private static Batches batches(io.github.llm4j.LLMClient client) {
        return Batches.builder(client)
                .sleeper(d -> {})
                .pollEvery(Duration.ofMillis(1), Duration.ofMillis(1))
                .build();
    }

    private static ChatItem item(String id, String text) {
        return new ChatItem(
                id, LLMRequest.builder().model("gpt-test").addUserMessage(text).build());
    }

    private static String chatBody(String text) {
        return "{\"id\":\"c\",\"model\":\"gpt-test\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\""
                + text
                + "\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":2,\"total_tokens\":7}}";
    }

    private void aCompletedBatch() {
        route("POST /v1/files", "{\"id\":\"file-in\",\"object\":\"file\",\"purpose\":\"batch\"}");
        route("POST /v1/batches", "{\"id\":\"batch_1\",\"status\":\"validating\"}");
        route(
                "GET /v1/batches/batch_1",
                "{\"id\":\"batch_1\",\"status\":\"completed\",\"input_file_id\":\"file-in\","
                        + "\"output_file_id\":\"file-out\",\"error_file_id\":\"file-err\","
                        + "\"request_counts\":{\"total\":3,\"completed\":2,\"failed\":1}}");
        route(
                "GET /v1/files/file-out/content",
                "{\"id\":\"r1\",\"custom_id\":\"b\",\"response\":{\"status_code\":200,\"body\":"
                        + chatBody("two")
                        + "},\"error\":null}\n"
                        + "{\"id\":\"r2\",\"custom_id\":\"a\",\"response\":{\"status_code\":200,\"body\":"
                        + chatBody("one")
                        + "},\"error\":null}\n");
        route(
                "GET /v1/files/file-err/content",
                "{\"id\":\"r3\",\"custom_id\":\"c\",\"response\":{\"status_code\":400,\"body\":{\"error\":{\"message\":\"bad request\",\"code\":\"invalid\"}}},\"error\":null}\n");
        for (String f : List.of("file-in", "file-out", "file-err"))
            route("DELETE /v1/files/" + f, "{\"deleted\":true}");
    }

    private DefaultLLMClient declaredClient() {
        return new DefaultLLMClient(
                new OpenAiCompatibleProvider(Dialect.OPENAI.withBatch(DECLARED), config()));
    }

    private List<String> paths() {
        return requests.stream().map(r -> r.getMethod() + " " + r.getPath()).toList();
    }

    @Test
    void noBuiltInDialectBatchesUntilARealBatchHasBeenRecorded() {
        // xAI is the one switched on, after a batch recorded on 2026-12-19 (B6, phase 38e)
        assertThat(new OpenAiCompatibleProvider(Dialect.XAI, config()).batchProvider()).isPresent();
        for (Dialect d : List.of(Dialect.OPENAI, Dialect.KIMI, Dialect.QWEN)) {
            assertThat(new OpenAiCompatibleProvider(d, config()).batchProvider())
                    .as(d.name())
                    .isEmpty();
        }
        assertThat(new OpenAiResponsesProvider(ResponsesDialect.OPENAI, config()).batchProvider())
                .isEmpty();
        assertThat(OpenAiEmbeddingProvider.builder(config()).build().batchProvider()).isEmpty();
    }

    @Test
    void aDeclaredServerGetsOneJsonlFileAndOneBatchAndEveryResultBackInOrder() throws Exception {
        aCompletedBatch();

        List<BatchResult> results =
                batches(declaredClient())
                        .run(List.of(item("a", "first"), item("b", "second"), item("c", "third")));

        assertThat(results).extracting(BatchResult::id).containsExactly("a", "b", "c");
        assertThat(((BatchResult.Succeeded) results.get(0)).response().getContent())
                .isEqualTo("one");
        assertThat(((BatchResult.Succeeded) results.get(1)).response().getContent())
                .isEqualTo("two");
        BatchResult.Failed failed = (BatchResult.Failed) results.get(2);
        assertThat(failed.error().category()).isEqualTo(ErrorCategory.ofStatus(400));
        assertThat(failed.error().message()).isEqualTo("bad request");

        RecordedRequest upload = requests.get(0);
        String multipart = upload.getBody().readUtf8();
        assertThat(upload.getPath()).isEqualTo("/v1/files");
        assertThat(multipart)
                .contains("name=\"purpose\"")
                .contains("batch")
                .contains("filename=\"llm4j-batch.jsonl\"");
        List<JsonNode> lines = new ArrayList<>();
        for (String l : multipart.split("\n"))
            if (l.startsWith("{\"custom_id\"")) lines.add(JSON.readTree(l));
        assertThat(lines).hasSize(3);
        assertThat(lines.get(0).path("custom_id").asText()).isEqualTo("a");
        assertThat(lines.get(0).path("method").asText()).isEqualTo("POST");
        assertThat(lines.get(0).path("url").asText()).isEqualTo("/v1/chat/completions");
        assertThat(lines.get(0).path("body").path("model").asText()).isEqualTo("gpt-test");
        assertThat(lines.get(0).path("body").path("messages").get(0).path("content").asText())
                .isEqualTo("first");
        assertThat(lines.get(0).path("body").has("stream")).isFalse();

        JsonNode create = JSON.readTree(requests.get(1).getBody().readUtf8());
        assertThat(create.path("input_file_id").asText()).isEqualTo("file-in");
        assertThat(create.path("endpoint").asText()).isEqualTo("/v1/chat/completions");
        assertThat(create.path("completion_window").asText()).isEqualTo("24h");

        assertThat(paths())
                .contains(
                        "DELETE /v1/files/file-in",
                        "DELETE /v1/files/file-out",
                        "DELETE /v1/files/file-err");
        assertThat(requests)
                .allSatisfy(
                        r ->
                                assertThat(r.getHeader("Authorization"))
                                        .isEqualTo("Bearer sk-test-000"));
    }

    @Test
    void aRefusedBatchDeletesTheFileItUploaded() {
        route("POST /v1/files", "{\"id\":\"file-in\"}");
        routes.put(
                "POST /v1/batches",
                r ->
                        new MockResponse()
                                .setResponseCode(400)
                                .setBody("{\"error\":{\"message\":\"no\"}}"));
        route("DELETE /v1/files/file-in", "{\"deleted\":true}");

        assertThatThrownBy(() -> batches(declaredClient()).submit(List.of(item("a", "x"))));

        assertThat(paths()).contains("DELETE /v1/files/file-in");
    }

    @Test
    void anIdFromTheProviderThatIsNotAnIdIsRefusedBeforeItReachesAUrl() {
        route("POST /v1/files", "{\"id\":\"../../admin\"}");

        assertThatThrownBy(() -> batches(declaredClient()).submit(List.of(item("a", "x"))))
                .hasRootCauseInstanceOf(ProviderException.class);
        assertThat(paths()).containsExactly("POST /v1/files");
    }

    @Test
    void anExpiredBatchReportsItsUnansweredItemsExpired() {
        route("POST /v1/files", "{\"id\":\"file-in\"}");
        route("POST /v1/batches", "{\"id\":\"batch_1\"}");
        route(
                "GET /v1/batches/batch_1",
                "{\"id\":\"batch_1\",\"status\":\"expired\",\"input_file_id\":\"file-in\",\"output_file_id\":\"file-out\","
                        + "\"request_counts\":{\"total\":2,\"completed\":1,\"failed\":0}}");
        route(
                "GET /v1/files/file-out/content",
                "{\"custom_id\":\"a\",\"response\":{\"status_code\":200,\"body\":"
                        + chatBody("one")
                        + "}}\n");
        route("DELETE /v1/files/file-in", "{}");
        route("DELETE /v1/files/file-out", "{}");
        Batches batches = batches(declaredClient());

        BatchHandle handle = batches.submit(List.of(item("a", "x"), item("b", "y")));
        assertThat(batches.progress(handle).expired()).isEqualTo(1);
        List<BatchResult> results = batches.results(handle);

        assertThat(results.get(0)).isInstanceOf(BatchResult.Succeeded.class);
        assertThat(results.get(1)).isInstanceOf(BatchResult.Expired.class);
    }

    @Test
    void progressCountsQueuedRunningAndCancelledItems() {
        aCompletedBatch();
        OpenAiStyleBatches provider =
                (OpenAiStyleBatches)
                        new OpenAiCompatibleProvider(Dialect.OPENAI.withBatch(DECLARED), config())
                                .batchProvider()
                                .orElseThrow();

        route(
                "GET /v1/batches/b2",
                "{\"status\":\"validating\",\"request_counts\":{\"total\":4,\"completed\":0,\"failed\":0}}");
        assertThat(provider.progress("b2").queued()).isEqualTo(4);
        route(
                "GET /v1/batches/b2",
                "{\"status\":\"in_progress\",\"request_counts\":{\"total\":4,\"completed\":1,\"failed\":1}}");
        assertThat(provider.progress("b2"))
                .satisfies(
                        p -> {
                            assertThat(p.ended()).isFalse();
                            assertThat(p.running()).isEqualTo(2);
                            assertThat(p.succeeded()).isEqualTo(1);
                            assertThat(p.failed()).isEqualTo(1);
                        });
        route(
                "GET /v1/batches/b2",
                "{\"status\":\"cancelled\",\"request_counts\":{\"total\":4,\"completed\":1,\"failed\":0}}");
        assertThat(provider.progress("b2").cancelled()).isEqualTo(3);
    }

    @Test
    void cancelPostsToTheBatchsCancelPath() {
        route("POST /v1/batches/batch_9/cancel", "{\"status\":\"cancelling\"}");
        new OpenAiCompatibleProvider(Dialect.OPENAI.withBatch(DECLARED), config())
                .batchProvider()
                .orElseThrow()
                .cancel("batch_9");
        assertThat(paths()).containsExactly("POST /v1/batches/batch_9/cancel");
    }

    @Test
    void aResultLineWithAnErrorButNoResponseIsAFailedItem() {
        OpenAiStyleBatches provider =
                (OpenAiStyleBatches)
                        new OpenAiCompatibleProvider(Dialect.OPENAI.withBatch(DECLARED), config())
                                .batchProvider()
                                .orElseThrow();

        BatchResult r =
                provider.result(
                        "{\"custom_id\":\"x\",\"response\":null,\"error\":{\"code\":\"batch_expired\",\"message\":\"\"}}",
                        null);

        assertThat(r).isInstanceOf(BatchResult.Failed.class);
        assertThat(((BatchResult.Failed) r).error().message()).isEqualTo("batch_expired");
        assertThatThrownBy(() -> provider.result("{\"response\":{}}", null))
                .isInstanceOf(ProviderException.class);
    }

    @Test
    void anAnswerThatFailsToReadIsAFailedItemNotAFailedBatch() {
        OpenAiStyleBatches provider =
                (OpenAiStyleBatches)
                        new OpenAiCompatibleProvider(Dialect.OPENAI.withBatch(DECLARED), config())
                                .batchProvider()
                                .orElseThrow();

        BatchResult r =
                provider.result(
                        "{\"custom_id\":\"x\",\"response\":{\"status_code\":200,\"body\":{\"error\":{\"message\":\"server said no\"}}}}",
                        null);

        assertThat(r).isInstanceOf(BatchResult.Failed.class);
    }

    @Test
    void aSizeIsTheBytesOfTheItemsJsonlLine() {
        var provider =
                new OpenAiCompatibleProvider(Dialect.OPENAI.withBatch(DECLARED), config())
                        .batchProvider()
                        .orElseThrow();
        assertThat(provider.sizeOf(item("a", "x".repeat(1000))))
                .isGreaterThan(1000)
                .isLessThan(1300);
        assertThat(
                        provider.capability(io.github.llm4j.batch.BatchKind.EMBEDDING, "gpt-test")
                                .supported())
                .isFalse();
        assertThatThrownBy(() -> provider.check(new EmbeddingItem("e", "x")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theResponsesApiBatchesOnItsOwnPath() throws Exception {
        route("POST /v1/files", "{\"id\":\"file-in\"}");
        route("POST /v1/batches", "{\"id\":\"batch_1\"}");
        var provider =
                new OpenAiResponsesProvider(ResponsesDialect.OPENAI.withBatch(DECLARED), config())
                        .batchProvider()
                        .orElseThrow();

        provider.submit(
                io.github.llm4j.batch.BatchKind.CHAT, "gpt-test", List.of(item("a", "x")), null);

        assertThat(requests.get(0).getBody().readUtf8()).contains("\"url\":\"/v1/responses\"");
        assertThat(JSON.readTree(requests.get(1).getBody().readUtf8()).path("endpoint").asText())
                .isEqualTo("/v1/responses");
        assertThatThrownBy(() -> provider.check(new EmbeddingItem("e", "x")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void embeddingsGoAsOneArrayCallAndComeBackInIndexOrder() throws Exception {
        route(
                "POST /v1/embeddings",
                "{\"data\":[{\"index\":1,\"embedding\":[0.5,0.5,0.5]},{\"index\":0,\"embedding\":[1,2,3]}]}");
        OpenAiEmbeddingProvider embeddings =
                OpenAiEmbeddingProvider.builder(config()).model("tiny").dimensions(3).build();

        List<float[]> vectors = embeddings.embedBatch(List.of("x", "y"));

        assertThat(vectors.get(0)).containsExactly(1f, 2f, 3f);
        assertThat(vectors.get(1)).containsExactly(0.5f, 0.5f, 0.5f);
        JsonNode sent = JSON.readTree(requests.get(0).getBody().readUtf8());
        assertThat(sent.path("model").asText()).isEqualTo("tiny");
        assertThat(sent.path("input")).hasSize(2);
        assertThat(sent.path("dimensions").asInt()).isEqualTo(3);
        assertThat(embeddings.getDimensions()).isEqualTo(3);
        assertThat(embeddings.embedBatch(List.of())).isEmpty();
    }

    @Test
    void embeddingsOfTheWrongSizeOrCountAreRefused() {
        OpenAiEmbeddingProvider embeddings = OpenAiEmbeddingProvider.builder(config()).build();
        route("POST /v1/embeddings", "{\"data\":[{\"index\":0,\"embedding\":[1,2,3]}]}");
        assertThatThrownBy(() -> embeddings.embed("x")).isInstanceOf(ProviderException.class);
        assertThatThrownBy(() -> embeddings.embedBatch(List.of("x", "y")))
                .isInstanceOf(ProviderException.class);
        assertThat(embeddings.getDimensions()).isEqualTo(1536);
        assertThatThrownBy(
                        () ->
                                OpenAiEmbeddingProvider.builder(config())
                                        .model("unknown-model")
                                        .build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anEmbeddingBatchGoesToTheEmbeddingsPathAndComesBackAsVectors() throws Exception {
        route("POST /v1/files", "{\"id\":\"file-in\"}");
        route("POST /v1/batches", "{\"id\":\"batch_1\"}");
        route(
                "GET /v1/batches/batch_1",
                "{\"status\":\"completed\",\"input_file_id\":\"file-in\",\"output_file_id\":\"file-out\","
                        + "\"request_counts\":{\"total\":2,\"completed\":2,\"failed\":0}}");
        route(
                "GET /v1/files/file-out/content",
                "{\"custom_id\":\"e1\",\"response\":{\"status_code\":200,\"body\":{\"data\":[{\"index\":0,\"embedding\":[1,2]}]}}}\n"
                        + "{\"custom_id\":\"e2\",\"response\":{\"status_code\":200,\"body\":{\"data\":[{\"index\":0,\"embedding\":[3]}]}}}\n");
        route("DELETE /v1/files/file-in", "{}");
        route("DELETE /v1/files/file-out", "{}");
        OpenAiEmbeddingProvider embeddings =
                OpenAiEmbeddingProvider.builder(config())
                        .model("tiny")
                        .dimensions(2)
                        .batch(DECLARED)
                        .build();

        List<BatchResult> results =
                Batches.builder(embeddings)
                        .sleeper(d -> {})
                        .pollEvery(Duration.ofMillis(1), Duration.ofMillis(1))
                        .build()
                        .run(List.of(new EmbeddingItem("e1", "x"), new EmbeddingItem("e2", "y")));

        assertThat(((BatchResult.Embedded) results.get(0)).vector()).containsExactly(1f, 2f);
        assertThat(results.get(1)).isInstanceOf(BatchResult.Failed.class); // one number, not two
        assertThat(requests.get(0).getBody().readUtf8()).contains("\"url\":\"/v1/embeddings\"");
    }

    @Test
    void aBatchCreatedWithAServerErrorIsNotCreatedAgain() {
        route("POST /v1/files", "{\"id\":\"file-in\",\"object\":\"file\",\"purpose\":\"batch\"}");
        routes.put(
                "POST /v1/batches",
                r -> new MockResponse().setResponseCode(500).setBody("{\"error\":\"boom\"}"));
        route("DELETE /v1/files/file-in", "{\"deleted\":true}");

        assertThatThrownBy(() -> batches(declaredClient()).submit(List.of(item("a", "x"))));

        assertThat(paths().stream().filter("POST /v1/batches"::equals).count()).isEqualTo(1);
    }
}
