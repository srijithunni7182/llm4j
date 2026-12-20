package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A wrapper holds what the whole batch needs once, before the first part is sent (R9, B3). */
class BatchPrepareTest {

    private static final BatchCapability TWO_PER_PART =
            BatchCapability.of(2, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    private final TestTime time = new TestTime();

    private Batches batchesOn(BatchProvider provider) {
        return Batches.builder(new FakeClient(provider)).clock(time).sleeper(time).build();
    }

    @Test
    void theProviderIsPreparedOnceWithEveryItemBeforeAnyPartIsSent() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(TWO_PER_PART);
        batchesOn(provider).submit(List.of(item("a", "m"), item("b", "m"), item("c", "m")));

        assertThat(provider.prepared()).containsExactly(List.of("a", "b", "c"));
        assertThat(provider.submitted()).hasSize(2);
        assertThat(provider.abandoned()).isZero();
    }

    @Test
    void aRefusedPreparationRefusesTheWholeBatchAndSendsNothing() {
        RuntimeException refusal = new IllegalStateException("over budget");
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(TWO_PER_PART).refusingPreparation(refusal);

        assertThatThrownBy(
                        () -> batchesOn(provider).submit(List.of(item("a", "m"), item("b", "m"))))
                .isSameAs(refusal);
        assertThat(provider.submitted()).isEmpty();
    }

    @Test
    void aPartRefusedAfterPreparationAbandonsWhatWasPrepared() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(TWO_PER_PART).refusingSubmission(2);

        assertThatThrownBy(
                        () ->
                                batchesOn(provider)
                                        .submit(
                                                List.of(
                                                        item("a", "m"),
                                                        item("b", "m"),
                                                        item("c", "m"))))
                .isInstanceOf(BatchSubmissionException.class);
        assertThat(provider.abandoned()).isEqualTo(1);
    }

    @Test
    void anItemThatFailsItsCheckIsRefusedBeforeAnythingIsPrepared() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(TWO_PER_PART);
        assertThatThrownBy(
                        () -> batchesOn(provider).submit(List.of(item("a", "m"), item("a", "m"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(provider.prepared()).isEmpty();
    }

    @Test
    void theDefaultPreparationHoldsNothing() {
        BatchProvider.Prepared nothing = BatchProvider.Prepared.NOTHING;
        nothing.abandon();
        assertThat(nothing).isNotNull();
    }
}
