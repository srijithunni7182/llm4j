package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.LLMClient;
import io.github.llm4j.agent.rag.embedding.EmbeddingProvider;
import io.github.llm4j.model.LLMRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The code samples in wiki/Batch-Requests.md, compiled and run against stand-in providers. Change a
 * sample here and the page together (a test fails if they drift).
 */
class BatchDocsExamplesTest {

    private static final BatchCapability DAY =
            BatchCapability.of(1_000, 100_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    /** A client whose provider has a batch API that answers at once. */
    private final LLMClient client = new FakeClient(new FakeBatchProvider("fake").supporting(DAY));

    /** A client with no batch API, such as a local model. */
    private final LLMClient localClient = new FakeClient(null);

    private final EmbeddingProvider embeddingProvider = new EmbeddingProvider() {
        @Override public float[] embed(String text) { return new float[] {text.length(), 1f}; }
        @Override public List<float[]> embedBatch(List<String> texts) { return texts.stream().map(this::embed).toList(); }
        @Override public int getDimensions() { return 2; }
    };

    private static List<BatchItem> items() {
        // --- sample: items
        List<BatchItem> items = List.of(
                new ChatItem("review-1", LLMRequest.builder().model("my-model")
                        .addUserMessage("Summarise this review in one line: ...").build()),
                new ChatItem("review-2", LLMRequest.builder().model("my-model")
                        .addUserMessage("Summarise this review in one line: ...").build()));
        // --- end sample
        return items;
    }

    @Test
    void runAndRead() {
        List<BatchItem> items = items();
        // --- sample: run
        Batches batches = Batches.builder(client).build();
        List<BatchResult> results = batches.run(items); // one result per item, in the order given
        // --- end sample
        // --- sample: read
        for (BatchResult result : results) {
            if (result instanceof BatchResult.Succeeded ok) {
                System.out.println(ok.id() + ": " + ok.response().getContent());
            } else if (result instanceof BatchResult.Failed failed) {
                System.out.println(failed.id() + " failed: " + failed.error().category());
            } else {
                System.out.println(result.id() + " was not answered"); // Expired or Cancelled
            }
        }
        // --- end sample
        assertThat(results).allMatch(r -> r instanceof BatchResult.Succeeded);
    }

    @Test
    void submitAndComeBackLater() {
        Batches batches = Batches.builder(client).build();
        List<BatchItem> items = items();
        // --- sample: submit
        BatchHandle handle = batches.submit(items);
        String token = handle.token(); // keep it with your job: no item text, no key
        // --- end sample
        // --- sample: resume
        BatchHandle again = BatchHandle.parse(token).withItemIds(List.of("review-1", "review-2"));
        if (batches.progress(again).ended()) {
            List<BatchResult> results = batches.results(again);
        }
        // --- end sample
        assertThat(batches.results(again)).hasSize(2);
    }

    @Test
    void refusedByDefault() {
        List<BatchItem> items = items();
        assertThatThrownBy(() -> {
            // --- sample: refuse
            Batches strict = Batches.builder(localClient).build();
            strict.submit(items); // BatchNotSupportedException: names the model and how to opt in
            // --- end sample
        }).isInstanceOf(BatchNotSupportedException.class);
    }

    @Test
    void ordinaryCallsWhenAskedFor() {
        List<BatchItem> items = items();
        // --- sample: fallback
        Batches anyway = Batches.builder(localClient)
                .fallback(Batches.Fallback.CONCURRENT) // full price, ordinary calls, at most 4 at a time
                .concurrency(4)
                .build();
        List<BatchResult> answers = anyway.run(items);
        // --- end sample
        assertThat(answers).hasSize(2);
    }

    @Test
    void embeddings() {
        // --- sample: embed
        Batches vectors = Batches.builder(embeddingProvider).fallback(Batches.Fallback.CONCURRENT).build();
        List<BatchResult> embedded = vectors.run(List.of(
                new EmbeddingItem("doc-1", "The first text"),
                new EmbeddingItem("doc-2", "The second text")));
        float[] first = ((BatchResult.Embedded) embedded.get(0)).vector();
        // --- end sample
        assertThat(first).hasSize(2);
    }

    @Test
    void settings() {
        // --- sample: settings
        Batches watched = Batches.builder(client)
                .pollEvery(Duration.ofMinutes(1), Duration.ofMinutes(10)) // first wait, longest wait
                .deadline(Duration.ofHours(6)) // past it the batch is cancelled; default: the provider's window
                .listener(new BatchListener() {
                    @Override
                    public void progress(BatchHandle handle, BatchProgress progress) {
                        System.out.println((progress.succeeded() + progress.failed()) + " of " + progress.total());
                    }
                })
                .build();
        // --- end sample
        assertThat(watched.run(items())).hasSize(2);
    }

    @Test
    void declareAProvidersBatchApi() {
        io.github.llm4j.config.LLMConfig config =
                io.github.llm4j.config.LLMConfig.builder().apiKey("test-key").build();
        // --- sample: providers
        LLMClient openai = new io.github.llm4j.DefaultLLMClient(
                io.github.llm4j.provider.openai.OpenAiCompatibleProvider.of(
                        io.github.llm4j.provider.openai.Dialect.OPENAI.withBatch(BatchLimits.OPENAI), config));
        LLMClient claude = new io.github.llm4j.DefaultLLMClient(
                new io.github.llm4j.provider.anthropic.AnthropicProvider(config).withBatch(BatchLimits.ANTHROPIC));
        LLMClient gemini = new io.github.llm4j.DefaultLLMClient(
                new io.github.llm4j.provider.google.GoogleProvider(config).withBatch(BatchLimits.GEMINI));
        // --- end sample
        assertThat(openai.batchProvider()).isPresent();
        assertThat(claude.batchProvider()).isPresent();
        assertThat(gemini.batchProvider()).isPresent();
    }

    @Test
    void telemetryAndAudit() throws Exception {
        Path dir = Files.createTempDirectory("batch-audit");
        io.github.llm4j.telemetry.StatsAccumulator stats = new io.github.llm4j.telemetry.StatsAccumulator();
        // --- sample: telemetry
        Batches audited = Batches.builder(client)
                .listener(new BatchListener() {
                    @Override
                    public void call(io.github.llm4j.telemetry.ModelCallEvent event) {
                        stats.onModelCall(event); // counted as batched, never as latency
                    }
                })
                .auditLogger(new io.github.llm4j.audit.FileAuditLogger(dir.resolve("audit.log")))
                .build();
        // --- end sample
        audited.run(items());
        assertThat(stats.snapshot().models().values()).allMatch(m -> m.batched() == 2);
        assertThat(Files.readString(dir.resolve("audit.log"))).contains("BATCH_SUBMITTED", "BATCH_ENDED");
    }

    @Test
    void submitOnce() throws Exception {
        Path work = Files.createTempDirectory("batch-once");
        List<BatchItem> items = items();
        Batches batches = Batches.builder(client).build();
        java.nio.file.Path base = work;
        // --- sample: once
        BatchCheckpoint checkpoint = BatchCheckpoint.file(Path.of("work/batch.json"));
        // --- end sample
        checkpoint = BatchCheckpoint.file(base.resolve("work/batch.json"));
        // --- sample: once-run
        BatchHandle handle = batches.submitOnce(items, checkpoint, "dataset-v3");
        List<BatchResult> results = batches.await(handle);
        checkpoint.clear(); // once the results are safely used
        // --- end sample
        assertThat(results).hasSize(2);
        assertThat(checkpoint.load()).isEmpty();
    }

    @Test
    void thePageShowsEverySampleVerbatim() throws Exception {
        String source = Files.readString(Path.of("src/test/java/io/github/llm4j/batch/BatchDocsExamplesTest.java"));
        String page = Files.readString(Path.of("wiki/Batch-Requests.md"));
        Matcher m = Pattern.compile("// --- sample: ([^\\n]+)\\n(.*?)\\n\\s*// --- end sample", Pattern.DOTALL).matcher(source);
        int n = 0;
        while (m.find()) {
            n++;
            assertThat(page).as("the page shows the '" + m.group(1) + "' sample").contains(m.group(2).stripIndent().strip());
        }
        assertThat(n).isEqualTo(13);
    }
}
