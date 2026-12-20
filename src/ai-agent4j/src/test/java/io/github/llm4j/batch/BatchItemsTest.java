package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.telemetry.ErrorCategory;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** R1: what an item and a result may be, checked when they are made. */
class BatchItemsTest {

    private static final LLMRequest REQUEST =
            LLMRequest.builder().model("m").addUserMessage("a private sentence").build();

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "has space",
                "has/slash",
                "ünicode",
                "0123456789012345678901234567890123456789012345678901234567890123x"
            })
    void refusesAnIdOutsideThePattern(String id) {
        assertThatThrownBy(() -> new ChatItem(id, REQUEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("[A-Za-z0-9_-]{1,64}");
        assertThatThrownBy(() -> new EmbeddingItem(id, "text"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsTheLongestAllowedId() {
        String id = "a".repeat(64);
        assertThat(new ChatItem(id, REQUEST).id()).isEqualTo(id);
    }

    @Test
    void refusesNulls() {
        assertThatThrownBy(() -> new ChatItem(null, REQUEST))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ChatItem("a", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EmbeddingItem("a", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void anItemNeverPrintsItsText() {
        assertThat(new ChatItem("case-1", REQUEST).toString())
                .contains("case-1")
                .doesNotContain("private sentence");
        assertThat(new EmbeddingItem("doc-1", "a private sentence").toString())
                .contains("doc-1")
                .doesNotContain("private sentence");
    }

    @Test
    void anEmbeddedVectorIsCopiedInAndOut() {
        float[] vector = {1f, 2f, 3f};
        BatchResult.Embedded embedded = new BatchResult.Embedded("d", vector);
        vector[0] = 99f;
        assertThat(embedded.vector()[0]).isEqualTo(1f);
        embedded.vector()[1] = 99f;
        assertThat(embedded.vector()[1]).isEqualTo(2f);
    }

    @Test
    void embeddedResultsCompareByContentAndPrintTheirSizeOnly() {
        BatchResult.Embedded a = new BatchResult.Embedded("d", new float[] {1f, 2f});
        BatchResult.Embedded b = new BatchResult.Embedded("d", new float[] {1f, 2f});
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(new BatchResult.Embedded("d", new float[] {1f, 3f}));
        assertThat(a).isNotEqualTo(new BatchResult.Embedded("e", new float[] {1f, 2f}));
        assertThat(a.toString()).contains("d").contains("2 dimensions").doesNotContain("1.0");
        assertThat((Object) a).isNotEqualTo(new BatchResult.Expired("d"));
        assertThat(a.hashCode())
                .isNotEqualTo(new BatchResult.Embedded("d", new float[] {1f, 3f}).hashCode())
                .isNotEqualTo(new BatchResult.Embedded("e", new float[] {1f, 2f}).hashCode());
    }

    @Test
    void everyResultCarriesItsId() {
        List<BatchResult> results =
                List.of(
                        new BatchResult.Succeeded(
                                "a",
                                io.github.llm4j.model.LLMResponse.builder().content("x").build()),
                        new BatchResult.Embedded("b", new float[] {1f}),
                        new BatchResult.Failed(
                                "c", new BatchError(ErrorCategory.SERVER_ERROR, "boom")),
                        new BatchResult.Expired("d"),
                        new BatchResult.Cancelled("e"));
        assertThat(results).extracting(BatchResult::id).containsExactly("a", "b", "c", "d", "e");
    }

    @Test
    void aResultNeedsAnIdAndItsPayload() {
        assertThatThrownBy(() -> new BatchResult.Succeeded("a", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BatchResult.Embedded("a", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BatchResult.Failed("a", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BatchResult.Expired(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BatchError(null, "m"))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void aCapabilityHoldsItsLimits() {
        assertThat(BatchCapability.NONE.supported()).isFalse();
        BatchCapability cap =
                BatchCapability.of(
                        100,
                        1_000,
                        java.time.Duration.ofHours(24),
                        java.time.LocalDate.of(2026, 12, 19));
        assertThat(cap.supported()).isTrue();
        assertThat(cap.maxItems()).isEqualTo(100);
        assertThatThrownBy(
                        () ->
                                BatchCapability.of(
                                        0,
                                        1,
                                        java.time.Duration.ofHours(1),
                                        java.time.LocalDate.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                BatchCapability.of(
                                        1,
                                        0,
                                        java.time.Duration.ofHours(1),
                                        java.time.LocalDate.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                BatchCapability.of(
                                        1, 1, java.time.Duration.ZERO, java.time.LocalDate.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                BatchCapability.of(
                                        1,
                                        1,
                                        java.time.Duration.ofHours(-1),
                                        java.time.LocalDate.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BatchCapability.of(1, 1, java.time.Duration.ofHours(1), null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void progressAddsUpAcrossParts() {
        BatchProgress a = new BatchProgress(true, 1, 2, 3, 4, 5, 6);
        BatchProgress b = new BatchProgress(false, 10, 20, 30, 40, 50, 60);
        BatchProgress sum = a.plus(b);
        assertThat(sum).isEqualTo(new BatchProgress(false, 11, 22, 33, 44, 55, 66));
        assertThat(sum.total()).isEqualTo(231);
        assertThat(a.plus(new BatchProgress(true, 0, 0, 1, 0, 0, 0)).ended()).isTrue();
        assertThatThrownBy(() -> new BatchProgress(false, -1, 0, 0, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5})
    void everyProgressCountMustBeNonNegative(int negativeAt) {
        int[] counts = new int[6];
        counts[negativeAt] = -1;
        assertThatThrownBy(
                        () ->
                                new BatchProgress(
                                        false, counts[0], counts[1], counts[2], counts[3],
                                        counts[4], counts[5]))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");
    }

    @Test
    void aProviderThatDoesNotCountSizesUsesTheEstimate() {
        BatchProvider provider = new FakeBatchProvider("fake");
        ChatItem item =
                new ChatItem("a", LLMRequest.builder().model("m").addUserMessage("hello").build());
        assertThat(provider.sizeOf(item)).isEqualTo(Sizes.estimate(item)).isPositive();
    }

    @Test
    void theSizeEstimateCountsTheTextInUtf8BytesOverAFixedOverhead() {
        LLMRequest text =
                LLMRequest.builder().model("m").addSystemMessage("ab").addUserMessage("é").build();
        assertThat(Sizes.estimate(new ChatItem("a", text)))
                .isEqualTo(Sizes.REQUEST_OVERHEAD_BYTES + 4);
        assertThat(Sizes.estimate(new EmbeddingItem("e", "abc")))
                .isEqualTo(Sizes.REQUEST_OVERHEAD_BYTES + 3);
    }
}
