package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R13: a crash never pays for the same batch twice. */
class SubmitOnceTest {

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
        return BatchCheckpoint.file(dir.resolve("batches/run.json"));
    }

    /** A checkpoint that dies like the process would, when the token is about to be saved. */
    private BatchCheckpoint crashingOnToken() {
        BatchCheckpoint real = checkpoint();
        return new BatchCheckpoint() {
            @Override
            public Optional<Entry> load() {
                return real.load();
            }

            @Override
            public void save(Entry entry) {
                if (entry.submitted()) throw new IllegalStateException("the process died");
                real.save(entry);
            }

            @Override
            public void clear() {
                real.clear();
            }
        };
    }

    @Test
    void theIntentIsSavedBeforeSendingAndTheTokenAfter() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);

        BatchHandle handle = batches(provider).submitOnce(items, checkpoint(), "dataset-1");

        BatchCheckpoint.Entry saved = checkpoint().load().orElseThrow();
        assertThat(saved.token()).isEqualTo(handle.token());
        assertThat(saved.key()).isEqualTo("dataset-1");
        assertThat(saved.itemIds()).containsExactly("a", "b");
        assertThat(provider.tags()).containsExactly(saved.tag());
        assertThat(saved.tag()).startsWith("llm4j-");
    }

    @Test
    void aSavedTokenIsResumedAndNothingIsSentAgain() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);
        BatchHandle first = batches(provider).submitOnce(items, checkpoint(), "k");

        BatchHandle again = batches(provider).submitOnce(items, checkpoint(), "k");

        assertThat(provider.submitted()).hasSize(1);
        assertThat(again.providerIds()).isEqualTo(first.providerIds());
        assertThat(batches(provider).await(again)).hasSize(2);
    }

    @Test
    void aCrashBeforeTheTokenIsFoundByItsTagAndResumed() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(ONE_PER_PART).findingByTag();
        assertThatThrownBy(() -> batches(provider).submitOnce(items, crashingOnToken(), "k"))
                .hasMessageContaining("died");

        BatchHandle resumed = batches(provider).submitOnce(items, checkpoint(), "k");

        assertThat(provider.submitted()).hasSize(2); // the two parts of the first try, only
        assertThat(resumed.providerIds()).containsExactly("part-1", "part-2");
        assertThat(checkpoint().load().orElseThrow().token()).isEqualTo(resumed.token());
        assertThat(batches(provider).await(resumed))
                .allMatch(r -> r instanceof BatchResult.Succeeded);
    }

    @Test
    void aProviderThatIsSureThereIsNoBatchLetsItBeSent() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY).findingByTag();
        String tag = "llm4j-crashedbeforesending";
        checkpoint().save(new BatchCheckpoint.Entry(tag, "k", List.of("a", "b"), null));

        batches(provider).submitOnce(items, checkpoint(), "k");

        assertThat(provider.submitted()).hasSize(1);
        assertThat(provider.tags()).containsExactly(tag);
    }

    @Test
    void aProviderThatCannotTellIsNotSentAnything() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);
        assertThatThrownBy(() -> batches(provider).submitOnce(items, crashingOnToken(), "k"))
                .hasMessageContaining("died");

        assertThatThrownBy(() -> batches(provider).submitOnce(items, checkpoint(), "k"))
                .isInstanceOf(BatchStateUnknownException.class)
                .hasMessageContaining("may already have been submitted")
                .hasMessageContaining("cannot look a batch up by its tag")
                .hasMessageContaining("restart");
        assertThat(provider.submitted()).hasSize(1);
    }

    @Test
    void someButNotAllPartsFoundIsRefused() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake").supporting(ONE_PER_PART).findingByTag();
        // the first part was accepted, then the process died while sending the second
        BatchCheckpoint crashed = checkpoint();
        crashed.save(new BatchCheckpoint.Entry("llm4j-half", "k", List.of("a", "b"), null));
        provider.submit(BatchKind.CHAT, "m", List.of(items.get(0)), "llm4j-half");

        assertThatThrownBy(() -> batches(provider).submitOnce(items, crashed, "k"))
                .isInstanceOf(BatchStateUnknownException.class)
                .hasMessageContaining("found 1 batch(es)")
                .hasMessageContaining("2 were to be sent");
    }

    @Test
    void aRecordForOtherWorkIsNeitherResumedNorReplaced() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);
        batches(provider).submitOnce(items, checkpoint(), "dataset-1");

        assertThatThrownBy(() -> batches(provider).submitOnce(items, checkpoint(), "dataset-2"))
                .isInstanceOf(BatchStateUnknownException.class)
                .hasMessageContaining("other work")
                .hasMessageContaining("dataset-1");
        assertThatThrownBy(
                        () ->
                                batches(provider)
                                        .submitOnce(
                                                List.of(item("a", "m")), checkpoint(), "dataset-1"))
                .isInstanceOf(BatchStateUnknownException.class);
        assertThat(provider.submitted()).hasSize(1);
        assertThat(checkpoint().load().orElseThrow().key()).isEqualTo("dataset-1");
    }

    @Test
    void restartCancelsTheRecordedBatchAndForgetsIt() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY).neverEnding();
        BatchHandle first = batches(provider).submitOnce(items, checkpoint(), "k");

        batches(provider).restart(checkpoint());

        assertThat(provider.cancelled()).containsExactlyElementsOf(first.providerIds());
        assertThat(checkpoint().load()).isEmpty();
        batches(provider).submitOnce(items, checkpoint(), "k");
        assertThat(provider.submitted()).hasSize(2);
    }

    @Test
    void restartOfAnIntentOnlyRecordJustForgetsIt() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);
        checkpoint().save(new BatchCheckpoint.Entry("llm4j-x", "k", List.of("a"), null));

        batches(provider).restart(checkpoint());

        assertThat(provider.cancelled()).isEmpty();
        assertThat(checkpoint().load()).isEmpty();
    }

    @Test
    void theFallbackIsNotJournaled() {
        Batches local =
                Batches.builder(new FakeClient(null))
                        .fallback(Batches.Fallback.CONCURRENT)
                        .clock(time)
                        .sleeper(time)
                        .build();

        local.await(local.submitOnce(items, checkpoint(), "k"));

        assertThat(checkpoint().load()).isEmpty();
    }

    @Test
    void theCheckpointHoldsNoRequestText() throws Exception {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);
        batches(provider).submitOnce(items, checkpoint(), "k");

        assertThat(Files.readString(dir.resolve("batches/run.json"))).doesNotContain("text a");
    }

    @Test
    void anUnreadableCheckpointIsReportedNotIgnored() throws Exception {
        Files.createDirectories(dir.resolve("batches"));
        Files.writeString(dir.resolve("batches/run.json"), "{not json");
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(ROOMY);

        assertThatThrownBy(() -> batches(provider).submitOnce(items, checkpoint(), "k"))
                .hasMessageContaining("cannot be read")
                .hasMessageContaining("console");
        assertThat(provider.submitted()).isEmpty();
    }

    @Test
    void aTagIsCheckedForItsShape() {
        assertThatThrownBy(() -> new BatchCheckpoint.Entry("bad tag!", "k", List.of("a"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BatchCheckpoint.Entry("t", "k", List.of(), null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
