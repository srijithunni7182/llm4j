package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.exception.LLMException;
import io.github.llm4j.exception.ServiceUnavailableException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the review of phase 38 found, each pinned by a test that fails without its fix. */
class BatchReviewFixesTest {

    private static final BatchCapability ONE_PER_PART =
            BatchCapability.of(1, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
    private static final BatchCapability ROOMY =
            BatchCapability.of(10, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    @TempDir Path dir;
    private final TestTime time = new TestTime();
    private final List<BatchItem> items = List.of(item("a", "m"), item("b", "m"));

    private Batches batches(FakeBatchProvider provider) {
        return Batches.builder(new FakeClient(provider)).clock(time).sleeper(time).build();
    }

    private BatchCheckpoint checkpoint() {
        return BatchCheckpoint.file(dir.resolve("run.json"));
    }

    // ---- a clean refusal leaves nothing to settle; an unclear one keeps the intent

    @Test
    void aCleanRefusalClearsTheIntentSoTheNextTryIsNotRefusedAsUnknown() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(ONE_PER_PART).refusingSubmission(2);
        assertThatThrownBy(() -> batches(provider).submitOnce(items, checkpoint(), "k"))
                .isInstanceOf(BatchSubmissionException.class)
                .satisfies(
                        e -> assertThat(((BatchSubmissionException) e).outcomeUnknown()).isFalse());

        assertThat(checkpoint().load()).isEmpty();
        FakeBatchProvider healthy = new FakeBatchProvider("fake").supporting(ROOMY);
        assertThat(batches(healthy).submitOnce(items, checkpoint(), "k").providerIds()).hasSize(1);
    }

    @Test
    void aRefusalBeforeAnythingWasSentAlsoClearsTheIntent() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .refusingPreparation(new IllegalStateException("budget"));

        assertThatThrownBy(() -> batches(provider).submitOnce(items, checkpoint(), "k"))
                .hasMessageContaining("budget");

        assertThat(checkpoint().load()).isEmpty();
    }

    @Test
    void aLostReplyKeepsTheIntentBecauseTheBatchMayExist() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .findingByTag()
                        .failingSubmission(
                                1,
                                new LLMException(
                                        "HTTP request failed: reset",
                                        new java.io.IOException("reset")));

        assertThatThrownBy(() -> batches(provider).submitOnce(items, checkpoint(), "k"))
                .isInstanceOf(BatchSubmissionException.class)
                .satisfies(
                        e -> {
                            assertThat(((BatchSubmissionException) e).outcomeUnknown()).isTrue();
                            assertThat(e.getMessage()).contains("may have been created");
                        });

        assertThat(checkpoint().load()).isPresent();
        assertThat(checkpoint().load().orElseThrow().token()).isNull();
    }

    @Test
    void aServerErrorOnSubmitIsAlsoUnclear() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .failingSubmission(
                                1, new ServiceUnavailableException("fake", "overloaded", 503, ""));

        assertThatThrownBy(() -> batches(provider).submitOnce(items, checkpoint(), "k"))
                .satisfies(
                        e -> assertThat(((BatchSubmissionException) e).outcomeUnknown()).isTrue());
        assertThat(checkpoint().load()).isPresent();
    }

    // ---- cancelling at the deadline

    @Test
    void cancellingSkipsAPartThatHasEnded() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ONE_PER_PART)
                        .neverEnding()
                        .withEndedPart("part-1")
                        .rejectingCancelOfEndedParts();
        Batches batches = batches(provider);
        BatchHandle handle = batches.submit(items);

        batches.cancel(handle);

        assertThat(provider.cancelled()).containsExactly("part-2");
    }

    @Test
    void aPartThatRefusesToBeCancelledDoesNotLoseTheOthersCancel() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ONE_PER_PART)
                        .neverEnding()
                        .rejectingCancelOf("part-1");
        Batches batches = batches(provider);
        BatchHandle handle = batches.submit(items);

        batches.cancel(handle);

        assertThat(provider.cancelled()).containsExactly("part-2");
    }

    // ---- a resumed handle knows what was cancelled

    @Test
    void anUnansweredItemOfABatchTheProviderSaysWasCancelledIsCancelledNotExpired() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .resultsForPart(1, List.of())
                        .reportingProgress(p -> new BatchProgress(true, 0, 0, 0, 0, 0, 2));
        BatchHandle handle = batches(provider).submit(items);

        List<BatchResult> results = batches(provider).results(handle);

        assertThat(results).allMatch(r -> r instanceof BatchResult.Cancelled);
    }

    @Test
    void anUnansweredItemOfABatchThatWasNotCancelledIsStillExpired() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(ROOMY)
                        .resultsForPart(1, List.of())
                        .reportingProgress(p -> new BatchProgress(true, 0, 0, 0, 0, 2, 0));
        BatchHandle handle = batches(provider).submit(items);

        assertThat(batches(provider).results(handle))
                .allMatch(r -> r instanceof BatchResult.Expired);
    }
}
