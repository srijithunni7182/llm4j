package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.model.LLMRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * R6: a native batch outlives the process that submitted it, through a token that holds no secret.
 */
class BatchHandleTest {

    private static final BatchCapability DAY =
            BatchCapability.of(1, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    @Test
    void aTokenRoundTripsEverythingButTheItemIds() {
        BatchHandle handle =
                new BatchHandle(
                        "acme|odd.name",
                        BatchKind.EMBEDDING,
                        BatchMode.NATIVE,
                        List.of("batch_1", "batch.2~x"),
                        Instant.parse("2026-12-19T10:00:00.123Z"),
                        3,
                        List.of("a", "b", "c"));
        BatchHandle parsed = BatchHandle.parse(handle.token());
        assertThat(parsed.provider()).isEqualTo("acme|odd.name");
        assertThat(parsed.kind()).isEqualTo(BatchKind.EMBEDDING);
        assertThat(parsed.mode()).isEqualTo(BatchMode.NATIVE);
        assertThat(parsed.providerIds()).containsExactly("batch_1", "batch.2~x");
        assertThat(parsed.submittedAt()).isEqualTo(handle.submittedAt());
        assertThat(parsed.itemCount()).isEqualTo(3);
        assertThat(parsed.itemIds()).isEmpty();
        assertThat(parsed.withItemIds(List.of("a", "b", "c"))).isEqualTo(handle);
    }

    @Test
    void theTokenHoldsNoRequestTextAndNoItemId() {
        TestTime time = new TestTime();
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(DAY);
        Batches batches =
                Batches.builder(new FakeClient(provider)).clock(time).sleeper(time).build();
        ChatItem secretive =
                new ChatItem(
                        "case-42",
                        LLMRequest.builder()
                                .model("m")
                                .addUserMessage("canary-7f3a my account number")
                                .build());
        String token = batches.submit(List.of(secretive)).token();
        assertThat(token)
                .doesNotContain("canary")
                .doesNotContain("case-42")
                .startsWith("llm4j-batch.1.");
        assertThat(token.length()).isLessThan(200);
    }

    @Test
    void aResumedHandleReadsProgressAndResultsInANewProcess() {
        TestTime time = new TestTime();
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(DAY);
        String token =
                Batches.builder(new FakeClient(provider))
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .submit(List.of(item("a", "m"), item("b", "m")))
                        .token();

        Batches restarted =
                Batches.builder(new FakeClient(provider)).clock(time).sleeper(time).build();
        BatchHandle resumed = BatchHandle.parse(token).withItemIds(List.of("a", "b"));

        assertThat(restarted.progress(resumed).ended()).isTrue();
        assertThat(restarted.results(resumed))
                .extracting(BatchResult::id)
                .containsExactly("a", "b");
        assertThat(restarted.await(resumed)).hasSize(2);
    }

    @Test
    void aResumedHandleWithoutItsItemIdsCannotGiveOneResultPerItem() {
        TestTime time = new TestTime();
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(DAY);
        Batches batches =
                Batches.builder(new FakeClient(provider)).clock(time).sleeper(time).build();
        BatchHandle parsed = BatchHandle.parse(batches.submit(List.of(item("a", "m"))).token());
        assertThatThrownBy(() -> batches.results(parsed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("withItemIds");
    }

    @Test
    void aHandleForAnotherProviderIsRefused() {
        TestTime time = new TestTime();
        Batches batches =
                Batches.builder(new FakeClient(new FakeBatchProvider("fake").supporting(DAY)))
                        .clock(time)
                        .sleeper(time)
                        .build();
        BatchHandle other =
                new BatchHandle(
                        "other",
                        BatchKind.CHAT,
                        BatchMode.NATIVE,
                        List.of("x"),
                        TestTime.START,
                        1,
                        List.of("a"));
        assertThatThrownBy(() -> batches.progress(other))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("other")
                .hasMessageContaining("fake");
    }

    @Test
    void withItemIdsChecksTheCount() {
        BatchHandle handle =
                new BatchHandle(
                        "p",
                        BatchKind.CHAT,
                        BatchMode.NATIVE,
                        List.of("x"),
                        TestTime.START,
                        2,
                        List.of());
        assertThatThrownBy(() -> handle.withItemIds(List.of("a")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2");
    }

    @Test
    void aHandleChecksItsOwnShape() {
        assertThatThrownBy(
                        () ->
                                new BatchHandle(
                                        "p",
                                        BatchKind.CHAT,
                                        BatchMode.NATIVE,
                                        List.of(),
                                        TestTime.START,
                                        1,
                                        List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new BatchHandle(
                                        "p",
                                        BatchKind.CHAT,
                                        BatchMode.NATIVE,
                                        List.of("x"),
                                        TestTime.START,
                                        0,
                                        List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new BatchHandle(
                                        "p",
                                        BatchKind.CHAT,
                                        BatchMode.NATIVE,
                                        List.of("x"),
                                        TestTime.START,
                                        2,
                                        List.of("a")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new BatchHandle(
                                        "p",
                                        BatchKind.CHAT,
                                        BatchMode.NATIVE,
                                        List.of("x", " "),
                                        TestTime.START,
                                        1,
                                        List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-blank provider id");
        assertThatThrownBy(
                        () ->
                                new BatchHandle(
                                        " ",
                                        BatchKind.CHAT,
                                        BatchMode.NATIVE,
                                        List.of("x"),
                                        TestTime.START,
                                        1,
                                        List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aHandlePrintsNoItemIds() {
        BatchHandle handle =
                new BatchHandle(
                        "p",
                        BatchKind.CHAT,
                        BatchMode.NATIVE,
                        List.of("x"),
                        TestTime.START,
                        1,
                        List.of("case-9"));
        assertThat(handle.toString()).contains("p").contains("x").doesNotContain("case-9");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "nonsense",
                "llm4j-batch.2.a.b.c.d.e.f",
                "llm4j-batch.1.cA.CHAT.NATIVE.x.1.YQ",
                "llm4j-batch.1.cA.CHAT.NATIVE.1.1",
                "llm4j-batch.1.cA.SOUP.NATIVE.1.1.YQ",
                "llm4j-batch.1.!!.CHAT.NATIVE.1.1.YQ"
            })
    void refusesATokenThatIsNotOne(String token) {
        assertThatThrownBy(() -> BatchHandle.parse(token))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a batch handle token");
    }
}
