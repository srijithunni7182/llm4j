package io.github.llm4j.loom.batch;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.execution.HarnessExecutor;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.loom.execution.ToolRegistry;
import io.github.llm4j.loom.execution.TraceEvent;
import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.parser.LoomParser;
import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Phase 38h (R22, R13): {@code batch for each}, its journal, its checks and its trace. */
class BatchForEachTest {

    static final String LEAD =
            """
            agent Lead {
                model: "test"
                system: "You are Lead."
                output_schema: { docs: list<{ id: string, text: string }> }
            }
            extractor Invoice {
                model: "test"
                instructions: "Read the invoice."
                fields { vendor: string }
            }
            """;

    static final String DOCS =
            "```json\n{\"docs\": [{\"id\": \"a\", \"text\": \"from Acme\"},"
                    + " {\"id\": \"b\", \"text\": \"from Bolt\"}, {\"id\": \"c\", \"text\": \"from Core\"}]}\n```";

    static String script(String loopHeader) {
        return LEAD
                + "workflow Main() {\n"
                + "    delegate \"List\" to Lead -> inbox\n"
                + "    "
                + loopHeader
                + " {\n"
                + "        extract Invoice from doc.text -> invoices[doc.id] on_failure {\n"
                + "            note \"Could not read {doc.id}: {_error}\"\n"
                + "        }\n"
                + "    }\n"
                + "}\n";
    }

    static final String NATIVE = script("batch for each doc in inbox.documents max 10 fallback concurrent");

    /** A provider that batches every model and answers each item from its text. */
    static final class FakeBatches implements BatchProvider {
        final List<List<BatchItem>> submitted = Collections.synchronizedList(new ArrayList<>());
        final List<String> tags = Collections.synchronizedList(new ArrayList<>());
        Lookup lookup = Lookup.UNKNOWN;
        String expire; // an item id (e0, e1, …) whose result expires
        boolean failResults;

        @Override
        public String providerName() {
            return "fake";
        }

        @Override
        public BatchCapability capability(BatchKind kind, String model) {
            return BatchCapability.of(100, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
        }

        @Override
        public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
            submitted.add(List.copyOf(part));
            tags.add(tag);
            return "fb-" + submitted.size();
        }

        @Override
        public BatchProgress progress(String providerId) {
            int n = part(providerId).size();
            return new BatchProgress(true, 0, 0, n, 0, 0, 0);
        }

        @Override
        public Stream<BatchResult> results(String providerId) {
            if (failResults) throw new IllegalStateException("the process stopped while reading");
            return part(providerId).stream()
                    .map(
                            item -> {
                                if (item.id().equals(expire))
                                    return (BatchResult) new BatchResult.Expired(item.id());
                                String text = ((ChatItem) item).request().getMessages().toString();
                                if (text.contains("You are a classifier"))
                                    return new BatchResult.Succeeded(
                                            item.id(),
                                            LLMResponse.builder()
                                                    .content("{\"answers\": {\"kind\": {\"label\": \"refund\"}}}")
                                                    .model("test")
                                                    .build());
                                String vendor =
                                        text.contains("Acme") ? "Acme" : text.contains("Bolt") ? "Bolt" : "Core";
                                return new BatchResult.Succeeded(
                                        item.id(),
                                        LLMResponse.builder()
                                                .content("{\"vendor\": \"" + vendor + "\"}")
                                                .model("test")
                                                .build());
                            });
        }

        private List<BatchItem> part(String providerId) {
            return submitted.get(Integer.parseInt(providerId.substring(3)) - 1);
        }

        @Override
        public void cancel(String providerId) {}

        @Override
        public Lookup find(String tag) {
            return lookup;
        }
    }

    /** The models: Lead lists the documents; the extractor answers ordinary calls too. */
    static final class Models implements LLMClientFactory {
        final FakeBatches batches;
        final boolean offline;
        final AtomicInteger ordinaryExtractCalls = new AtomicInteger();

        Models(FakeBatches batches, boolean offline) {
            this.batches = batches;
            this.offline = offline;
        }

        @Override
        public boolean offline() {
            return offline;
        }

        @Override
        public LLMClient createClient(String name) {
            return new LLMClient() {
                @Override
                public LLMResponse chat(LLMRequest request) {
                    String text = request.getMessages().toString();
                    if (text.contains("You are Lead"))
                        return LLMResponse.builder().content(DOCS).model("test").build();
                    ordinaryExtractCalls.incrementAndGet();
                    return LLMResponse.builder().content("{\"vendor\": \"Live\"}").model("test").build();
                }

                @Override
                public Stream<LLMResponse> chatStream(LLMRequest request) {
                    return Stream.empty();
                }

                @Override
                public Optional<BatchProvider> batchProvider() {
                    return Optional.ofNullable(batches);
                }
            };
        }
    }

    record Run(HarnessExecutor executor, List<TraceEvent> events, Throwable error) {
        @SuppressWarnings("unchecked")
        Map<String, Object> invoices() {
            return (Map<String, Object>) executor.getContext().getVariable("invoices");
        }

        List<String> notes() {
            return events.stream().filter(e -> e.type().equals(TraceEvent.NOTE)).map(TraceEvent::text).toList();
        }

        List<String> types() {
            return events.stream().map(TraceEvent::type).toList();
        }
    }

    static Run run(String source, LLMClientFactory models, RunJournal journal) {
        LoomScript script = new LoomParser(new Lexer(source).tokenize()).parseScript();
        HarnessExecutor executor = new HarnessExecutor(script, new ToolRegistry(), models);
        executor.setSleeper(d -> {});
        if (journal != null) executor.setJournal(journal);
        List<TraceEvent> events = Collections.synchronizedList(new ArrayList<>());
        executor.addTraceListener(events::add);
        Throwable error = null;
        try {
            executor.initialize();
            executor.executeWorkflow("Main", Map.of());
        } catch (Throwable t) {
            error = t;
        }
        return new Run(executor, events, error);
    }

    static String fixed(String s) {
        return s.replace("inbox.documents", "inbox.docs");
    }

    @Test
    void sendsEveryItemAsOneBatchAndStoresEachAnswerUnderItsKey() {
        FakeBatches batches = new FakeBatches();
        Models models = new Models(batches, false);
        Run r = run(fixed(NATIVE), models, null);

        assertThat(r.error()).isNull();
        assertThat(batches.submitted).hasSize(1);
        assertThat(batches.submitted.get(0)).hasSize(3);
        assertThat(models.ordinaryExtractCalls).hasValue(0);
        assertThat(r.invoices()).containsOnlyKeys("a", "b", "c");
        assertThat(String.valueOf(r.invoices().get("b"))).contains("Bolt");
    }

    @Test
    void traceSaysTheBatchWasSentAndEndedWithCountsButNoItemText() {
        Run r = run(fixed(NATIVE), new Models(new FakeBatches(), false), null);

        assertThat(r.types()).contains(TraceEvent.BATCH_SUBMITTED, TraceEvent.BATCH_ENDED);
        TraceEvent ended =
                r.events().stream().filter(e -> e.type().equals(TraceEvent.BATCH_ENDED)).findFirst().orElseThrow();
        assertThat(ended.data()).containsEntry("succeeded", 3).containsEntry("mode", "native");
        assertThat(String.valueOf(ended.data())).doesNotContain("Acme");
    }

    @Test
    void eachBatchedStepIsMarkedInTheTraceSoReadersKeepItOutOfLatency() {
        Run nativeRun = run(fixed(NATIVE), new Models(new FakeBatches(), false), null);
        Run fallbackRun = run(fixed(NATIVE), new Models(null, false), null);

        assertThat(ends(nativeRun))
                .hasSize(3)
                .allSatisfy(d -> assertThat(d).containsEntry("batch_mode", "native").containsKey("batch_id"));
        assertThat(ends(fallbackRun))
                .hasSize(3)
                .allSatisfy(d -> assertThat(d).containsEntry("batch_mode", "concurrent"));
        Run unbatched =
                run(fixed(script("batch for each doc in inbox.documents max 10")), new Models(null, true), null);
        assertThat(ends(unbatched)).hasSize(3).allSatisfy(d -> assertThat(d).doesNotContainKey("batch_mode"));
    }

    private static List<Map<String, Object>> ends(Run r) {
        return r.events().stream()
                .filter(e -> e.type().equals(TraceEvent.EXTRACT_END))
                .map(TraceEvent::data)
                .toList();
    }

    @Test
    void aFinishedBatchStepReplaysFromTheJournalAndSendsNothing() {
        RunJournal journal = RunJournal.inMemory();
        FakeBatches first = new FakeBatches();
        run(fixed(NATIVE), new Models(first, false), journal);
        FakeBatches second = new FakeBatches();
        Run again = run(fixed(NATIVE), new Models(second, false), journal);

        assertThat(again.error()).isNull();
        assertThat(second.submitted).isEmpty();
        assertThat(again.invoices()).containsOnlyKeys("a", "b", "c");
    }

    @Test
    void aRunThatStoppedWhileWaitingResumesItsBatchInsteadOfPayingAgain() {
        RunJournal journal = RunJournal.inMemory();
        FakeBatches batches = new FakeBatches();
        batches.failResults = true;
        Run crashed = run(fixed(NATIVE), new Models(batches, false), journal);
        assertThat(crashed.error()).isNotNull();

        batches.failResults = false;
        Run resumed = run(fixed(NATIVE), new Models(batches, false), journal);

        assertThat(resumed.error()).isNull();
        assertThat(batches.submitted).hasSize(1);
        assertThat(resumed.invoices()).containsOnlyKeys("a", "b", "c");
        assertThat(journal.all().values())
                .anySatisfy(e -> assertThat(e.kind()).isEqualTo("batch"));
    }

    @Test
    void anIntentWithNoSavedIdIsRefusedUntilTheHostRestartsTheBatch() {
        RunJournal journal = RunJournal.inMemory();
        FakeBatches batches = new FakeBatches();
        Run first = run(fixed(NATIVE), new Models(batches, false), journal);
        assertThat(first.error()).isNull();
        // a crash between the submit and the second write: the intent is there, the id is not
        String stepKey =
                journal.all().keySet().stream().filter(k -> k.endsWith("/batch")).findFirst().orElseThrow();
        String step = stepKey.substring(0, stepKey.length() - "/batch".length());
        RunJournal fresh = RunJournal.inMemory();
        fresh.put(
                stepKey,
                new RunJournal.Entry(
                        "batch",
                        Map.of("tag", "llm4j-t1", "key", "k", "itemIds", List.of("e0", "e1", "e2"))));
        Run refused = run(fixed(NATIVE), new Models(batches, false), fresh);

        assertThat(refused.error()).hasMessageContaining("batch_state_unknown");
        assertThat(refused.error()).hasMessageContaining("restartBatch(\"" + step + "\")");
        assertThat(batches.submitted).hasSize(1);

        fresh.restartBatch(step);
        Run restarted = run(fixed(NATIVE), new Models(batches, false), fresh);
        assertThat(restarted.error()).isNull();
        assertThat(batches.submitted).hasSize(2);
        assertThat(restarted.invoices()).containsOnlyKeys("a", "b", "c");
    }

    @Test
    void theRecordIsClearedOnceEveryItemReadItsAnswer() {
        RunJournal journal = RunJournal.inMemory();
        FakeBatches batches = new FakeBatches();
        run(fixed(NATIVE), new Models(batches, false), journal);
        String stepKey =
                journal.all().keySet().stream().filter(k -> k.endsWith("/batch")).findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> recorded = (Map<String, Object>) journal.get(stepKey).orElseThrow().value();
        assertThat(recorded).isEmpty();
        assertThat(batches.tags.get(0)).startsWith("llm4j-");
    }

    @Test
    void aChangedExtractorSchemaIsNeverResumedAsTheOldBatch() {
        RunJournal journal = RunJournal.inMemory();
        FakeBatches batches = new FakeBatches();
        batches.failResults = true;
        run(fixed(NATIVE), new Models(batches, false), journal);
        batches.failResults = false;

        String changed = fixed(NATIVE).replace("fields { vendor: string }", "fields { vendor: string, total: number }");
        Run redeployed = run(changed, new Models(batches, false), journal);

        assertThat(redeployed.error()).hasMessageContaining("batch_state_unknown");
        assertThat(batches.submitted).hasSize(1);
    }

    @Test
    void aProviderThatFindsTheTaggedBatchResumesItWithoutSendingAgain() {
        RunJournal journal = RunJournal.inMemory();
        FakeBatches batches = new FakeBatches();
        batches.failResults = true;
        run(fixed(NATIVE), new Models(batches, false), journal);
        String stepKey =
                journal.all().keySet().stream().filter(k -> k.endsWith("/batch")).findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> recorded = (Map<String, Object>) journal.get(stepKey).orElseThrow().value();
        // the id was never saved: only the intent survives
        Map<String, Object> intent = new java.util.LinkedHashMap<>(recorded);
        intent.remove("token");
        journal.put(stepKey, new RunJournal.Entry("batch", intent));
        batches.failResults = false;
        batches.lookup = new BatchProvider.Lookup.Found(List.of("fb-1"));

        Run resumed = run(fixed(NATIVE), new Models(batches, false), journal);

        assertThat(resumed.error()).isNull();
        assertThat(batches.submitted).hasSize(1);
        assertThat(resumed.invoices()).containsOnlyKeys("a", "b", "c");
    }

    @Test
    void aChatClassifierStepIsBatchedToo() {
        String source =
                LEAD
                        + """
                intentclassifier Kind {
                    model: "test"
                    choose kind: refund | other
                }
                workflow Main() {
                    delegate "List" to Lead -> inbox
                    batch for each doc in inbox.docs max 10 fallback concurrent {
                        intentclassify Kind on doc.text -> kinds[doc.id]
                    }
                }
                """;
        FakeBatches batches = new FakeBatches();
        Models models = new Models(batches, false);
        Run r = run(source, models, null);

        assertThat(r.error()).isNull();
        assertThat(batches.submitted).hasSize(1);
        assertThat(models.ordinaryExtractCalls).hasValue(0);
        assertThat(String.valueOf(r.executor().getContext().getVariable("kinds")))
                .contains("a", "b", "c")
                .contains("refund");
    }

    @Test
    void aBatchedClassifierAsksOneSample() {
        String source =
                LEAD
                        + """
                intentclassifier Kind {
                    model: "test"
                    samples: 3
                    choose kind: refund | other
                }
                workflow Main() {
                    delegate "List" to Lead -> inbox
                    batch for each doc in inbox.docs max 10 fallback concurrent {
                        intentclassify Kind on doc.text -> kinds[doc.id]
                    }
                }
                """;
        assertThat(load(source)).hasMessageContaining("asks one sample per item");
    }

    @Test
    void anExpiredItemGoesToItsOnFailureAndIsNotPaidForAsAnOrdinaryCall() {
        FakeBatches batches = new FakeBatches();
        batches.expire = "e1";
        Models models = new Models(batches, false);
        Run r = run(fixed(NATIVE), models, null);

        assertThat(r.error()).isNull();
        assertThat(r.notes()).contains("Could not read b: expired");
        assertThat(r.invoices()).containsOnlyKeys("a", "c");
        assertThat(models.ordinaryExtractCalls).hasValue(0);
    }

    @Test
    void aModelWithNoBatchApiIsRefusedWithoutFallbackConcurrent() {
        String source = fixed(script("batch for each doc in inbox.documents max 10"));
        Run r = run(source, new Models(null, false), null);

        assertThat(r.error()).hasMessageContaining("fallback concurrent");
    }

    @Test
    void fallbackConcurrentRunsTheItemsAsOrdinaryCalls() {
        Models models = new Models(null, false);
        Run r = run(fixed(NATIVE), models, null);

        assertThat(r.error()).isNull();
        assertThat(models.ordinaryExtractCalls).hasValue(3);
        assertThat(r.invoices()).containsOnlyKeys("a", "b", "c");
    }

    @Test
    void standInModelsRunTheStepLikeTheUnbatchedLoop() {
        String source = fixed(script("batch for each doc in inbox.documents max 10"));
        Models models = new Models(null, true);
        Run r = run(source, models, null);

        assertThat(r.error()).isNull();
        assertThat(models.ordinaryExtractCalls).hasValue(3);
        assertThat(r.types()).doesNotContain(TraceEvent.BATCH_SUBMITTED);
    }

    @Test
    void moreItemsThanTheBoundSendsNoBatch() {
        FakeBatches batches = new FakeBatches();
        String source = fixed(script("batch for each doc in inbox.documents max 2 fallback concurrent"));
        Run r = run(source, new Models(batches, false), null);

        assertThat(r.error()).isNotNull();
        assertThat(batches.submitted).isEmpty();
    }

    // ---- the language and its checks

    static Throwable load(String source) {
        try {
            LoomScript script = new LoomParser(new Lexer(source).tokenize()).parseScript();
            HarnessExecutor executor =
                    new HarnessExecutor(script, new ToolRegistry(), new Models(null, false));
            executor.initialize();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    @Test
    void theBoundIsRequired() {
        assertThat(load(script("batch for each doc in inbox.docs fallback concurrent")))
                .hasMessageContaining("batch for each needs a bound");
    }

    @Test
    void onlyConcurrentIsAFallback() {
        assertThat(load(script("batch for each doc in inbox.docs max 5 fallback serial")))
                .hasMessageContaining("fallback concurrent");
    }

    @Test
    void timeoutAndFallbackAreReadInEitherOrder() {
        LoomScript script =
                new LoomParser(
                                new Lexer(script("batch for each doc in inbox.docs max 5 fallback concurrent timeout 2h"))
                                        .tokenize())
                        .parseScript();
        var loop =
                (io.github.llm4j.loom.ast.ForEachStmt)
                        script.getWorkflows().get(0).getStatements().get(1);
        assertThat(loop.isBatch()).isTrue();
        assertThat(loop.isFallbackConcurrent()).isTrue();
        assertThat(loop.getTimeoutMillis()).isEqualTo(7_200_000L);
        assertThat(loop.getMax()).isEqualTo(5);
    }

    @Test
    void theBodyIsExactlyOneStatelessStep() {
        String two =
                LEAD
                        + """
                workflow Main() {
                    delegate "List" to Lead -> inbox
                    batch for each doc in inbox.docs max 5 fallback concurrent {
                        extract Invoice from doc.text -> invoices[doc.id]
                        delegate "and this" to Lead -> more
                    }
                }
                """;
        assertThat(load(two)).hasMessageContaining("takes exactly one step");
    }

    @Test
    void theStepStoresIntoTheMapForm() {
        String plain =
                LEAD
                        + """
                workflow Main() {
                    delegate "List" to Lead -> inbox
                    batch for each doc in inbox.docs max 5 fallback concurrent {
                        extract Invoice from doc.text -> invoice
                    }
                }
                """;
        assertThat(load(plain)).hasMessageContaining("map form");
    }

    @Test
    void aModelWhoseProviderCannotBatchNeedsFallbackConcurrentAtLoad() {
        String openai =
                script("batch for each doc in inbox.docs max 5")
                        .replace("extractor Invoice {\n    model: \"test\"", "extractor Invoice {\n    model: \"openai/gpt-4o-mini\"");
        assertThat(openai).contains("openai/gpt-4o-mini");
        assertThat(load(openai)).hasMessageContaining("has no batch API llm4j sends to natively");
        assertThat(load(openai.replace("max 5", "max 5 fallback concurrent"))).isNull();
    }

    @Test
    void theGraphLabelsTheLoopBatch() {
        LoomScript script =
                new LoomParser(new Lexer(fixed(NATIVE)).tokenize()).parseScript();
        var graph =
                new io.github.llm4j.loom.graph.GraphBuilder()
                        .build(script.getWorkflows().get(0), "test.loom");
        assertThat(graph.toString()).contains("batch for each doc");
    }
}
