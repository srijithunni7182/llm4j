package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.agent.rag.embedding.EmbeddingProvider;
import io.github.llm4j.telemetry.ErrorCategory;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Embedding items through the same entry point: native where offered, the fallback otherwise. */
class BatchesEmbeddingTest {

    private final TestTime time = new TestTime();

    /** An embedding provider that returns [length, 0] for each text and records its batches. */
    private static class Embedder implements EmbeddingProvider {
        final List<List<String>> batches = new ArrayList<>();
        final BatchProvider nativeApi;
        final int dimensions;

        Embedder(BatchProvider nativeBatches, int dimensions) {
            this.nativeApi = nativeBatches;
            this.dimensions = dimensions;
        }

        @Override
        public float[] embed(String text) {
            return new float[] {text.length(), 0f};
        }

        @Override
        public synchronized List<float[]> embedBatch(List<String> texts) {
            batches.add(List.copyOf(texts));
            if (texts.contains("boom")) throw new IllegalStateException("embedding service down");
            return texts.stream().map(this::embed).toList();
        }

        @Override
        public int getDimensions() {
            return dimensions;
        }

        @Override
        public Optional<BatchProvider> batchProvider() {
            return Optional.ofNullable(nativeApi);
        }
    }

    private static List<BatchItem> texts(int n) {
        return IntStream.range(0, n)
                .mapToObj(i -> (BatchItem) new EmbeddingItem("d" + i, "x".repeat(i + 1)))
                .toList();
    }

    @Test
    void theFallbackEmbedsInBoundedChunksAndReturnsOneVectorPerItem() {
        Embedder embedder = new Embedder(null, 2);
        List<BatchResult> results =
                Batches.builder(embedder)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(texts(40));
        assertThat(results).hasSize(40).allMatch(r -> r instanceof BatchResult.Embedded);
        assertThat(((BatchResult.Embedded) results.get(2)).vector()).containsExactly(3f, 0f);
        assertThat(embedder.batches).allMatch(b -> b.size() <= Batches.EMBEDDING_CHUNK);
        assertThat(embedder.batches.stream().mapToInt(List::size).sum()).isEqualTo(40);
    }

    @Test
    void exactlyOneChunkOfTextsIsSentInOneCall() {
        Embedder embedder = new Embedder(null, 2);
        Batches.builder(embedder)
                .fallback(Batches.Fallback.CONCURRENT)
                .build()
                .run(texts(Batches.EMBEDDING_CHUNK));
        assertThat(embedder.batches)
                .singleElement()
                .satisfies(b -> assertThat(b).hasSize(Batches.EMBEDDING_CHUNK));
    }

    @Test
    void aChunkThatFailsFailsOnlyItsItems() {
        Embedder embedder = new Embedder(null, 2);
        List<BatchItem> items =
                List.of(new EmbeddingItem("a", "fine"), new EmbeddingItem("b", "boom"));
        List<BatchResult> results =
                Batches.builder(embedder)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .concurrency(1)
                        .build()
                        .run(items);
        assertThat(results).allMatch(r -> r instanceof BatchResult.Failed);
        assertThat(((BatchResult.Failed) results.get(1)).error().message())
                .contains("embedding service down");
    }

    @Test
    void aVectorOfTheWrongSizeIsAFailedItemNotAResult() {
        Embedder embedder = new Embedder(null, 3);
        List<BatchResult> results =
                Batches.builder(embedder)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(List.of(new EmbeddingItem("a", "text")));
        assertThat(results.get(0))
                .isInstanceOfSatisfying(
                        BatchResult.Failed.class,
                        f -> {
                            assertThat(f.error().category()).isEqualTo(ErrorCategory.SERVER_ERROR);
                            assertThat(f.error().message()).contains("2 dimensions").contains("3");
                        });
    }

    @Test
    void aProviderReturningTheWrongNumberOfVectorsFailsTheChunk() {
        EmbeddingProvider oneVectorOnly =
                new Embedder(null, 2) {
                    @Override
                    public List<float[]> embedBatch(List<String> texts) {
                        return List.of(new float[] {1f, 1f});
                    }
                };
        List<BatchResult> results =
                Batches.builder(oneVectorOnly)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(List.of(new EmbeddingItem("a", "x"), new EmbeddingItem("b", "y")));
        assertThat(results).allMatch(r -> r instanceof BatchResult.Failed);
        assertThat(((BatchResult.Failed) results.get(0)).error().message())
                .contains("1 vectors for 2 texts");
    }

    @Test
    void anEmbeddingProviderWithANativeBatchApiUsesIt() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake-embed")
                        .supporting(
                                BatchCapability.of(
                                        100,
                                        10_000_000,
                                        Duration.ofHours(24),
                                        LocalDate.of(2026, 12, 19)));
        Embedder embedder = new Embedder(provider, 2);
        List<BatchResult> results =
                Batches.builder(embedder).clock(time).sleeper(time).build().run(texts(3));
        assertThat(provider.submitted())
                .singleElement()
                .satisfies(
                        p -> {
                            assertThat(p.kind()).isEqualTo(BatchKind.EMBEDDING);
                            assertThat(p.model()).isNull();
                        });
        assertThat(embedder.batches).isEmpty();
        assertThat(results).allMatch(r -> r instanceof BatchResult.Embedded);
    }

    @Test
    void anEmbeddingBatchRefusesChatItems() {
        Batches batches =
                Batches.builder(new Embedder(null, 2))
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build();
        assertThatThrownBy(() -> batches.submit(List.of(FakeClient.item("a", "m"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("chat item 'a'");
    }

    @Test
    void byDefaultALocalEmbeddingProviderIsRefused() {
        Batches batches = Batches.builder(new Embedder(null, 2)).build();
        assertThatThrownBy(() -> batches.submit(texts(1)))
                .isInstanceOf(BatchNotSupportedException.class)
                .hasMessageContaining("no native batch API");
    }

    @Test
    void anEmbeddingProviderOffersNoBatchApiUnlessItSaysSo() {
        EmbeddingProvider plain =
                new EmbeddingProvider() {
                    @Override
                    public float[] embed(String text) {
                        return new float[0];
                    }

                    @Override
                    public List<float[]> embedBatch(List<String> texts) {
                        return List.of();
                    }

                    @Override
                    public int getDimensions() {
                        return 0;
                    }
                };
        assertThat(plain.batchProvider()).isEmpty();
    }
}
