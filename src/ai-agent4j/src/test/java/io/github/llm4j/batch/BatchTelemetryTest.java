package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.audit.AuditEvent;
import io.github.llm4j.audit.AuditLogger;
import io.github.llm4j.budget.Budget;
import io.github.llm4j.budget.BudgetedLLMClient;
import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.telemetry.ErrorCategory;
import io.github.llm4j.telemetry.ModelCallEvent;
import io.github.llm4j.telemetry.StatsAccumulator;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** R14 and R18: a batched item is a call event marked batched, and a batch is audited. */
class BatchTelemetryTest {

    private static final String CANARY = "CANARY-7f3e";
    private static final BatchCapability CAPABILITY =
            BatchCapability.of(10, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    private final TestTime time = new TestTime();
    private final List<ModelCallEvent> calls = new ArrayList<>();
    private final RecordingAudit audit = new RecordingAudit();

    private final BatchListener hearCalls =
            new BatchListener() {
                @Override
                public void call(ModelCallEvent event) {
                    calls.add(event);
                }
            };

    private static FakeBatchProvider provider() {
        return new FakeBatchProvider("fake")
                .supporting(CAPABILITY)
                .answering(
                        item ->
                                new BatchResult.Succeeded(
                                        item.id(),
                                        LLMResponse.builder()
                                                .content("answer " + CANARY)
                                                .model("m-2026")
                                                .tokenUsage(1000, 500, 1500)
                                                .finishReason(LLMResponse.FinishReason.STOP)
                                                .build()));
    }

    private static ChatItem secret(String id) {
        return new ChatItem(
                id, LLMRequest.builder().model("m").addUserMessage(CANARY + " " + id).build());
    }

    private Batches.Builder batches(io.github.llm4j.LLMClient client) {
        return Batches.builder(client).clock(time).sleeper(time).listener(hearCalls);
    }

    @Test
    void eachItemReadIsOneCallMarkedBatchedFromSubmitUntilRead() {
        Batches batches = batches(new FakeClient(provider())).build();
        BatchHandle handle = batches.submit(List.of(secret("a"), secret("b")));
        time.sleep(Duration.ofHours(3));

        batches.await(handle);

        assertThat(calls).hasSize(2);
        ModelCallEvent first = calls.get(0);
        assertThat(first.batched()).isTrue();
        assertThat(first.batch())
                .isEqualTo(
                        new ModelCallEvent.Batched(
                                BatchMode.NATIVE, "fake", String.join(",", handle.providerIds())));
        assertThat(new ModelCallEvent.Batched(BatchMode.NATIVE, "fake").id()).isNull();
        assertThat(first.startedAt()).isEqualTo(handle.submittedAt());
        assertThat(first.durationMillis()).isGreaterThanOrEqualTo(Duration.ofHours(3).toMillis());
        assertThat(first.model()).isEqualTo("m-2026");
        assertThat(first.promptTokens()).isEqualTo(1000);
        assertThat(first.completionTokens()).isEqualTo(500);
        assertThat(first.totalTokens()).isEqualTo(1500);
        assertThat(first.finishReason()).isEqualTo(LLMResponse.FinishReason.STOP);
        assertThat(first.failed()).isFalse();
        assertThat(first.toString()).doesNotContain(CANARY);
    }

    @Test
    void theEventCarriesTheChargeAtTheBatchPrice() {
        PriceTable prices =
                PriceTable.of(
                        Map.of(
                                "m",
                                new PriceTable.Price(new BigDecimal("10"), new BigDecimal("20")),
                                "m-2026",
                                new PriceTable.Price(new BigDecimal("10"), new BigDecimal("20")),
                                "m" + PriceTable.BATCH_SUFFIX,
                                new PriceTable.Price(new BigDecimal("5"), new BigDecimal("10")),
                                "m-2026" + PriceTable.BATCH_SUFFIX,
                                new PriceTable.Price(new BigDecimal("5"), new BigDecimal("10"))));
        BudgetedLLMClient budgeted =
                BudgetedLLMClient.builder(new FakeClient(provider()))
                        .budget(Budget.builder().name("run").cost("10").build())
                        .prices(prices)
                        .build();

        batches(budgeted).build().run(List.of(secret("a")));

        // 1000 prompt tokens at 5 and 500 completion tokens at 10 per million
        assertThat(calls.get(0).cost()).isEqualByComparingTo("0.01");
    }

    @Test
    void anItemThatFailedExpiredOrWasCancelledIsAFailedCall() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(CAPABILITY)
                        .resultsForPart(
                                1,
                                List.of(
                                        new BatchResult.Failed(
                                                "a",
                                                new BatchError(
                                                        ErrorCategory.CONTENT_BLOCKED, "no"))));
        Batches batches = batches(new FakeClient(provider)).build();

        batches.run(List.of(secret("a"), secret("b")));

        assertThat(calls).extracting(ModelCallEvent::failed).containsExactly(true, true);
        assertThat(calls)
                .extracting(ModelCallEvent::category)
                .containsExactly(ErrorCategory.CONTENT_BLOCKED, ErrorCategory.TIMEOUT);
        assertThat(calls)
                .extracting(ModelCallEvent::errorType)
                .containsExactly("BatchError", "BatchExpired");
        assertThat(calls).allMatch(ModelCallEvent::batched);
    }

    @Test
    void aCancelledItemIsReportedAsCancelled() {
        FakeBatchProvider provider = provider().neverEnding();
        Batches batches = batches(new FakeClient(provider)).deadline(Duration.ofHours(1)).build();

        batches.run(List.of(secret("a")));

        assertThat(calls)
                .singleElement()
                .satisfies(
                        e -> {
                            assertThat(e.failed()).isTrue();
                            assertThat(e.errorType()).isEqualTo("BatchCancelled");
                        });
    }

    @Test
    void resultsReadAgainAreNotReportedAgain() {
        Batches batches = batches(new FakeClient(provider())).auditLogger(audit).build();
        BatchHandle handle = batches.submit(List.of(secret("a")));
        batches.await(handle);

        batches.results(handle);

        assertThat(calls).hasSize(1);
        assertThat(audit.types()).containsExactly(Batches.SUBMITTED, Batches.ENDED);
    }

    @Test
    void anEmbeddingBatchReportsNoCalls() {
        FakeBatchProvider provider = new FakeBatchProvider("fake-embed").supporting(CAPABILITY);
        io.github.llm4j.agent.rag.embedding.EmbeddingProvider embedder =
                new io.github.llm4j.agent.rag.embedding.EmbeddingProvider() {
                    @Override
                    public float[] embed(String text) {
                        return new float[] {1f};
                    }

                    @Override
                    public List<float[]> embedBatch(List<String> texts) {
                        return texts.stream().map(this::embed).toList();
                    }

                    @Override
                    public int getDimensions() {
                        return 1;
                    }

                    @Override
                    public java.util.Optional<BatchProvider> batchProvider() {
                        return java.util.Optional.of(provider);
                    }
                };

        Batches.builder(embedder)
                .clock(time)
                .sleeper(time)
                .listener(hearCalls)
                .build()
                .run(List.of(new EmbeddingItem("a", "text")));

        assertThat(calls).isEmpty();
    }

    @Test
    void statisticsLeaveBatchedCallsOutOfLatencyAndCountThem() {
        StatsAccumulator stats = new StatsAccumulator();
        stats.onModelCall(call(40).build());
        stats.onModelCall(
                call(Duration.ofHours(20).toMillis()).batch(BatchMode.NATIVE, "x").build());

        var model = stats.snapshot().models().get("m");
        assertThat(model.calls()).isEqualTo(2);
        assertThat(model.batched()).isEqualTo(1);
        assertThat(model.latency().count()).isEqualTo(1);
        assertThat(model.latency().max()).isEqualTo(40);
    }

    @Test
    void theOldConstructorsMakeAnUnbatchedCall() {
        ModelCallEvent eighteen =
                new ModelCallEvent(
                        0,
                        "m",
                        "m",
                        Instant.EPOCH,
                        1,
                        0,
                        1,
                        List.of(),
                        1,
                        1,
                        2,
                        false,
                        null,
                        null,
                        0,
                        null,
                        null,
                        null);
        ModelCallEvent twenty =
                new ModelCallEvent(
                        0,
                        "m",
                        "m",
                        Instant.EPOCH,
                        1,
                        0,
                        1,
                        List.of(),
                        1,
                        1,
                        2,
                        false,
                        null,
                        null,
                        0,
                        null,
                        null,
                        null,
                        null,
                        0);
        assertThat(eighteen.batch()).isNull();
        assertThat(twenty.batched()).isFalse();
    }

    @Test
    void submitCancelAndEndAreAuditedWithNumbersAndNoText() {
        Batches batches =
                batches(new FakeClient(provider().neverEnding())).auditLogger(audit).build();
        BatchHandle handle = batches.submit(List.of(secret("a"), secret("b")));
        batches.cancel(handle);

        assertThat(audit.types()).containsExactly(Batches.SUBMITTED, Batches.CANCELLED);
        Map<String, Object> submitted = audit.metadata.get(0);
        assertThat(submitted)
                .containsEntry("provider", "fake")
                .containsEntry("mode", "NATIVE")
                .containsEntry("kind", "CHAT")
                .containsEntry("items", 2)
                .containsEntry("provider_ids", handle.providerIds());
        assertThat(audit.sessions).containsOnly(handle.providerIds().get(0));
        assertThat(audit.everything()).doesNotContain(CANARY);
    }

    @Test
    void theEndRecordCountsEachKindOfResult() {
        Batches batches = batches(new FakeClient(provider())).auditLogger(audit).build();

        batches.run(List.of(secret("a")));

        assertThat(audit.metadata.get(1))
                .containsEntry("succeeded", 1)
                .containsEntry("failed", 0)
                .containsEntry("expired", 0)
                .containsEntry("cancelled", 0);
        assertThat(audit.everything()).doesNotContain(CANARY);
    }

    @Test
    void aFailingAuditLoggerDoesNotStopTheBatch() {
        AuditLogger broken =
                new RecordingAudit() {
                    @Override
                    public void logConversationEvent(
                            String sessionId,
                            String userId,
                            String eventType,
                            Map<String, Object> metadata) {
                        throw new IllegalStateException("disk full");
                    }
                };
        List<BatchResult> results =
                batches(new FakeClient(provider()))
                        .auditLogger(broken)
                        .build()
                        .run(List.of(secret("a")));
        assertThat(results).singleElement().isInstanceOf(BatchResult.Succeeded.class);
    }

    private static ModelCallEvent.Builder call(long millis) {
        return ModelCallEvent.builder().model("m").startedAt(Instant.EPOCH).durationMillis(millis);
    }

    /** Records what a batch writes to the audit log. */
    private static class RecordingAudit implements AuditLogger {
        final List<String> sessions = new ArrayList<>();
        final List<String> types = new ArrayList<>();
        final List<Map<String, Object>> metadata = new ArrayList<>();

        List<String> types() {
            return types;
        }

        String everything() {
            return sessions + " " + types + " " + metadata;
        }

        @Override
        public void logAgentDecision(AuditEvent event) {
            throw new AssertionError("a batch writes conversation events only");
        }

        @Override
        public void logToolExecution(
                String sessionId, String toolName, String input, String output, Instant at) {
            throw new AssertionError("a batch writes conversation events only");
        }

        @Override
        public void logPromptUsage(String sessionId, String promptId, String version, Instant at) {
            throw new AssertionError("a batch writes conversation events only");
        }

        @Override
        public void logConversationEvent(
                String sessionId, String userId, String eventType, Map<String, Object> data) {
            assertThat(userId).isNull();
            sessions.add(sessionId);
            types.add(eventType);
            metadata.add(data);
        }
    }
}
