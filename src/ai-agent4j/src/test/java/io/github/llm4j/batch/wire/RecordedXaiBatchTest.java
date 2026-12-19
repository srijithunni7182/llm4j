package io.github.llm4j.batch.wire;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchLimits;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.provider.fixtures.Fixtures;
import io.github.llm4j.provider.openai.Dialect;
import io.github.llm4j.provider.openai.OpenAiCompatibleProvider;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B6: xAI's batch API, replayed from a batch recorded on 2026-12-19 (three requests on {@code
 * grok-4.20-0309-non-reasoning}: two answered, one refused). It settles the shapes the add-requests
 * format was built from, and lets {@link Dialect#XAI} batch the Grok 4 models.
 */
class RecordedXaiBatchTest {

    private static final String ID = "batch_7aebcd45-5446-41d4-b9aa-c6e1bc7a77d6";

    private WireServer server;

    @BeforeEach
    void start() throws Exception {
        server = new WireServer();
        server.route("GET /v1/batches/" + ID, Fixtures.load("xai/batch-ended.fixture").body())
                .route(
                        "GET /v1/batches/" + ID + "/results?limit=1000",
                        Fixtures.load("xai/batch-results.fixture").body())
                .route("GET /v1/batches?limit=100", Fixtures.load("xai/batch-list.fixture").body());
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
    }

    private BatchProvider xai() {
        Dialect pointedHere =
                Dialect.builder("xai")
                        .defaultBaseUrl(server.url("/v1"))
                        .batch(
                                Dialect.XAI.batchCapability("grok-4.20-0309-non-reasoning"),
                                Dialect.XAI.batchFormat(),
                                null)
                        .build();
        return new OpenAiCompatibleProvider(
                        pointedHere,
                        LLMConfig.builder().apiKey("test-key").baseUrl(server.url("/v1")).build())
                .batchProvider()
                .orElseThrow();
    }

    @Test
    void theGrokFourModelsBatchOnTheAddRequestsFormat() {
        assertThat(Dialect.XAI.batchFormat()).isEqualTo(Dialect.BatchFormat.REQUESTS);
        assertThat(Dialect.XAI.batchCapability("grok-4.20-0309-non-reasoning"))
                .isEqualTo(BatchLimits.XAI);
        assertThat(Dialect.XAI.batchCapability("grok-4.20-0309-reasoning").supported()).isTrue();
        assertThat(Dialect.XAI.batchCapability("grok-3-mini").supported()).isFalse();
        assertThat(Dialect.XAI.batchCapability(null).supported()).isFalse();
    }

    @Test
    void anEndedBatchReadsItsCounts() {
        BatchProgress progress = xai().progress(ID);

        assertThat(progress.ended()).isTrue();
        assertThat(progress.succeeded()).isEqualTo(2);
        assertThat(progress.failed()).isEqualTo(1);
        assertThat(progress.cancelled()).isZero();
    }

    @Test
    void theAnswersAreReadPerItemAndARefusedItemCarriesTheProvidersReason() {
        List<BatchResult> results =
                xai().results(ID).sorted(Comparator.comparing(BatchResult::id)).toList();

        assertThat(results).extracting(BatchResult::id).containsExactly("odd-3", "ok-1", "ok-2");
        assertThat(((BatchResult.Failed) results.get(0)).error().message())
                .contains("Temperature must be less than 2");
        BatchResult.Succeeded one = (BatchResult.Succeeded) results.get(1);
        assertThat(one.response().getContent()).isEqualTo("one");
        assertThat(one.response().getModel()).isEqualTo("grok-4.20-0309-non-reasoning");
        assertThat(one.response().getTokenUsage().getPromptTokens()).isEqualTo(187);
        assertThat(((BatchResult.Succeeded) results.get(2)).response().getContent())
                .isEqualTo("two");
    }

    @Test
    void aBatchIsFoundByTheNameItWasCreatedWith() {
        BatchProvider xai = xai();

        assertThat(xai.find("llm4j-probe-38e"))
                .isEqualTo(new BatchProvider.Lookup.Found(List.of(ID)));
        assertThat(xai.find("llm4j-never-sent")).isEqualTo(BatchProvider.Lookup.ABSENT);
        assertThat(xai.capability(BatchKind.CHAT, "grok-4.20-0309-non-reasoning").supported())
                .isTrue();
    }
}
