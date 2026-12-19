package io.github.llm4j.spring;

import static io.github.llm4j.spring.ClientsTest.rootConfigurationProblem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.batch.BatchHandle;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchMode;
import io.github.llm4j.batch.BatchNotSupportedException;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.Message;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 38j, R16 and R18: the opt-in {@code Batches} bean, on the same client chain as a call. */
class BatchesTest {

    @TempDir Path dir;

    private static String[] ollama(Fixtures.Provider p, String... more) {
        List<String> all =
                new ArrayList<>(
                        List.of(
                                "llm4j.clients.default.provider=ollama",
                                "llm4j.clients.default.model=m",
                                "llm4j.clients.default.base-url=" + p.url(),
                                "llm4j.clients.default.retry.enabled=false"));
        all.addAll(List.of(more));
        return all.toArray(new String[0]);
    }

    private static List<BatchItem> items(String... texts) {
        List<BatchItem> out = new ArrayList<>();
        for (int i = 0; i < texts.length; i++)
            out.add(
                    new ChatItem(
                            "i" + i,
                            LLMRequest.builder().addMessage(Message.user(texts[i])).build()));
        return out;
    }

    @Test
    void noBeanUnlessAskedFor() throws Exception {
        try (var p = new Fixtures.Provider("ollama")) {
            Fixtures.runner()
                    .withPropertyValues(ollama(p))
                    .run(ctx -> assertThat(ctx).doesNotHaveBean(Batches.class));
            Fixtures.runner()
                    .withPropertyValues(ollama(p, "llm4j.batch.enabled=false"))
                    .run(ctx -> assertThat(ctx).doesNotHaveBean(Batches.class));
        }
    }

    @Test
    void aClientThatCannotBatchIsRefusedByDefaultAndNothingIsSent() throws Exception {
        try (var p = new Fixtures.Provider("ollama")) {
            Fixtures.runner()
                    .withPropertyValues(ollama(p, "llm4j.batch.enabled=true"))
                    .run(
                            ctx -> {
                                Batches batches = ctx.getBean(Batches.class);
                                assertThatThrownBy(() -> batches.submit(items("hello")))
                                        .isInstanceOf(BatchNotSupportedException.class);
                                assertThat(p.seen).isEmpty();
                            });
        }
    }

    @Test
    void theConcurrentFallbackGoesThroughTheSameChain_soMaskingAppliesToEveryItem()
            throws Exception {
        try (var p = new Fixtures.Provider("ollama")) {
            Fixtures.runner()
                    .withPropertyValues(
                            ollama(
                                    p,
                                    "llm4j.batch.enabled=true",
                                    "llm4j.batch.fallback=concurrent",
                                    "llm4j.batch.concurrency=2",
                                    "llm4j.privacy.mask-pii=true"))
                    .run(
                            ctx -> {
                                Batches batches = ctx.getBean(Batches.class);
                                BatchHandle handle =
                                        batches.submit(items("write to jane.doe@example.com"));
                                List<BatchResult> results = batches.await(handle);

                                assertThat(handle.mode()).isEqualTo(BatchMode.CONCURRENT);
                                assertThat(results).hasSize(1);
                                assertThat(results.get(0))
                                        .isInstanceOf(BatchResult.Succeeded.class);
                                assertThat(p.lastBody())
                                        .doesNotContain("jane.doe@example.com")
                                        .contains("[EMAIL]");
                            });
        }
    }

    @Test
    void theAuditLogRecordsTheBatchWithCountsAndNeverTheText() throws Exception {
        Path log = dir.resolve("audit.log");
        try (var p = new Fixtures.Provider("ollama")) {
            Fixtures.runner()
                    .withPropertyValues(
                            ollama(
                                    p,
                                    "llm4j.batch.enabled=true",
                                    "llm4j.batch.fallback=concurrent",
                                    "llm4j.audit.file=" + log))
                    .run(
                            ctx -> {
                                Batches batches = ctx.getBean(Batches.class);
                                batches.await(batches.submit(items("a secret recipe")));
                            });
        }
        String written = Files.readString(log);
        assertThat(written).contains("BATCH_SUBMITTED").contains("BATCH_ENDED");
        assertThat(written).doesNotContain("a secret recipe");
    }

    @Test
    void wrongSettingsStopTheApplicationWithWhatToDo() throws Exception {
        try (var p = new Fixtures.Provider("ollama")) {
            for (String bad :
                    List.of(
                            "llm4j.batch.fallback=sometimes",
                            "llm4j.batch.concurrency=0",
                            "llm4j.batch.poll-first=10m")) {
                Fixtures.runner()
                        .withPropertyValues(ollama(p, "llm4j.batch.enabled=true", bad))
                        .run(
                                ctx -> {
                                    if (bad.contains("poll-first")) {
                                        // a first wait longer than the default longest one is kept
                                        assertThat(ctx).hasNotFailed().hasSingleBean(Batches.class);
                                        return;
                                    }
                                    assertThat(ctx).hasFailed();
                                    assertThat(rootConfigurationProblem(ctx.getStartupFailure()))
                                            .as(bad)
                                            .isNotNull();
                                });
            }
            Fixtures.runner()
                    .withPropertyValues(
                            ollama(
                                    p,
                                    "llm4j.batch.enabled=true",
                                    "llm4j.batch.poll-first=5m",
                                    "llm4j.batch.poll-max=1m"))
                    .run(
                            ctx ->
                                    assertThat(
                                                    rootConfigurationProblem(
                                                                    ctx.getStartupFailure())
                                                            .getMessage())
                                            .contains("poll"));
        }
    }

    @Test
    void yourOwnBatchesBeanWins() throws Exception {
        try (var p = new Fixtures.Provider("ollama")) {
            Fixtures.runner()
                    .withPropertyValues(ollama(p, "llm4j.batch.enabled=true"))
                    .withBean(
                            "mine",
                            Batches.class,
                            () ->
                                    Batches.builder(
                                                    new io.github.llm4j.LLMClient() {
                                                        @Override
                                                        public io.github.llm4j.model.LLMResponse chat(
                                                                LLMRequest request) {
                                                            throw new UnsupportedOperationException();
                                                        }

                                                        @Override
                                                        public java.util.stream.Stream<
                                                                        io.github.llm4j.model
                                                                                .LLMResponse>
                                                                chatStream(LLMRequest request) {
                                                            return java.util.stream.Stream.empty();
                                                        }
                                                    })
                                            .build())
                    .run(ctx -> assertThat(ctx).hasSingleBean(Batches.class).hasBean("mine"));
        }
    }
}
