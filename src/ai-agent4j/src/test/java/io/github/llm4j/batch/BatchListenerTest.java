package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** R12: what a listener hears, in order, and that it never hears an item's text. */
class BatchListenerTest {

    @Test
    void hearsSubmittedProgressAndEndedInOrder() {
        TestTime time = new TestTime();
        List<String> heard = new ArrayList<>();
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(
                                BatchCapability.of(
                                        10,
                                        10_000,
                                        Duration.ofHours(1),
                                        LocalDate.of(2026, 12, 19)))
                        .endingAfterPolls(1);
        Batches batches =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(time)
                        .listener(
                                new BatchListener() {
                                    @Override
                                    public void submitted(BatchHandle handle) {
                                        heard.add("submitted " + handle.itemCount());
                                    }

                                    @Override
                                    public void progress(
                                            BatchHandle handle, BatchProgress progress) {
                                        heard.add("progress " + progress.ended());
                                    }

                                    @Override
                                    public void ended(BatchHandle handle, BatchProgress counts) {
                                        heard.add(
                                                "ended "
                                                        + counts.succeeded()
                                                        + "/"
                                                        + counts.expired());
                                    }
                                })
                        .build();

        batches.run(List.of(item("a", "m"), item("b", "m")));

        assertThat(heard)
                .containsExactly("submitted 2", "progress false", "progress true", "ended 2/0");
    }

    @Test
    void theEndCountsEveryKindOfResult() {
        TestTime time = new TestTime();
        List<BatchProgress> ends = new ArrayList<>();
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(
                                BatchCapability.of(
                                        10,
                                        10_000,
                                        Duration.ofHours(1),
                                        LocalDate.of(2026, 12, 19)))
                        .resultsForPart(
                                1,
                                List.of(
                                        new BatchResult.Succeeded(
                                                "a",
                                                io.github.llm4j.model.LLMResponse.builder()
                                                        .content("x")
                                                        .build()),
                                        new BatchResult.Failed(
                                                "b",
                                                new BatchError(
                                                        io.github.llm4j.telemetry.ErrorCategory
                                                                .OTHER,
                                                        "no"))));
        Batches batches =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(time)
                        .listener(
                                new BatchListener() {
                                    @Override
                                    public void ended(BatchHandle handle, BatchProgress counts) {
                                        ends.add(counts);
                                    }
                                })
                        .build();
        batches.run(List.of(item("a", "m"), item("b", "m"), item("c", "m")));
        assertThat(ends).containsExactly(new BatchProgress(true, 0, 0, 1, 1, 1, 0));
    }

    @Test
    void aListenerThatThrowsDoesNotLoseTheResults() {
        TestTime time = new TestTime();
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(
                                BatchCapability.of(
                                        10,
                                        10_000,
                                        Duration.ofHours(1),
                                        LocalDate.of(2026, 12, 19)));
        Batches batches =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(time)
                        .listener(
                                new BatchListener() {
                                    @Override
                                    public void ended(BatchHandle handle, BatchProgress counts) {
                                        throw new IllegalStateException("listener bug");
                                    }
                                })
                        .build();
        assertThat(batches.run(List.of(item("a", "m")))).hasSize(1);
    }

    @Test
    void theDefaultListenerHearsNothingAndDoesNothing() {
        BatchListener none = BatchListener.NONE;
        BatchHandle handle =
                new BatchHandle(
                        "p",
                        BatchKind.CHAT,
                        BatchMode.NATIVE,
                        List.of("x"),
                        TestTime.START,
                        1,
                        List.of());
        none.submitted(handle);
        none.progress(handle, new BatchProgress(false, 1, 0, 0, 0, 0, 0));
        none.ended(handle, new BatchProgress(true, 0, 0, 1, 0, 0, 0));
        none.fallback("reason");
        assertThat(none).isNotNull();
    }
}
