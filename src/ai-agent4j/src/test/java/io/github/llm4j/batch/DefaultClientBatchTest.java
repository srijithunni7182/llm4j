package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.DefaultLLMClient;
import io.github.llm4j.LLMClient;
import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.grounding.Grounding;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.model.Media;
import io.github.llm4j.model.MediaKind;
import io.github.llm4j.model.MediaPolicy;
import io.github.llm4j.model.Message;
import io.github.llm4j.model.TinyMedia;
import io.github.llm4j.model.ToolSpec;
import io.github.llm4j.provider.LLMProvider;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The default client exposes its provider's batch API and applies the checks it applies to a call.
 */
class DefaultClientBatchTest {

    private static final BatchCapability DAY =
            BatchCapability.of(10, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));

    /** A provider with no tool calling, whose batch API is the given fake. */
    private static LLMProvider provider(BatchProvider batches) {
        return new LLMProvider() {
            @Override
            public LLMResponse chat(LLMRequest request) {
                return LLMResponse.builder().content("x").build();
            }

            @Override
            public String getProviderName() {
                return "plain";
            }

            @Override
            public void validate() {}

            @Override
            public Optional<BatchProvider> batchProvider() {
                return Optional.ofNullable(batches);
            }
        };
    }

    @Test
    void anOrdinaryClientOffersNoBatchApi() {
        LLMClient plain =
                new LLMClient() {
                    @Override
                    public LLMResponse chat(LLMRequest request) {
                        return null;
                    }

                    @Override
                    public Stream<LLMResponse> chatStream(LLMRequest request) {
                        return Stream.empty();
                    }
                };
        assertThat(plain.batchProvider()).isEmpty();
        assertThat(new DefaultLLMClient(provider(null)).batchProvider()).isEmpty();
        LLMProvider bare =
                new LLMProvider() {
                    @Override
                    public LLMResponse chat(LLMRequest request) {
                        return null;
                    }

                    @Override
                    public String getProviderName() {
                        return "bare";
                    }

                    @Override
                    public void validate() {}
                };
        assertThat(bare.batchProvider()).isEmpty();
    }

    @Test
    void exposesTheProvidersBatchApi() {
        FakeBatchProvider fake = new FakeBatchProvider("fake").supporting(DAY);
        TestTime time = new TestTime();
        List<BatchResult> results =
                Batches.builder(new DefaultLLMClient(provider(fake)))
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .run(List.of(FakeClient.item("a", "m")));
        assertThat(fake.submitted()).hasSize(1);
        assertThat(results)
                .containsExactly(
                        new BatchResult.Succeeded(
                                "a", LLMResponse.builder().content("answer a").build()));
    }

    @Test
    void passesTheProvidersOwnChecksSizesAndCancelsThrough() {
        FakeBatchProvider fake =
                new FakeBatchProvider("fake")
                        .supporting(
                                BatchCapability.of(
                                        10, 250, Duration.ofHours(24), LocalDate.of(2026, 12, 19)))
                        .neverEnding();
        BatchProvider own =
                new BatchProvider() {
                    @Override
                    public String providerName() {
                        return fake.providerName();
                    }

                    @Override
                    public BatchCapability capability(BatchKind kind, String model) {
                        return fake.capability(kind, model);
                    }

                    @Override
                    public void check(BatchItem item) {
                        if (item.id().equals("bad"))
                            throw new InvalidRequestException("the provider refuses 'bad'");
                    }

                    @Override
                    public long sizeOf(BatchItem item) {
                        return 100;
                    }

                    @Override
                    public String submit(
                            BatchKind kind, String model, List<BatchItem> part, String tag) {
                        return fake.submit(kind, model, part, tag);
                    }

                    @Override
                    public BatchProgress progress(String providerId) {
                        return fake.progress(providerId);
                    }

                    @Override
                    public Stream<BatchResult> results(String providerId) {
                        return fake.results(providerId);
                    }

                    @Override
                    public void cancel(String providerId) {
                        fake.cancel(providerId);
                    }
                };
        Batches batches = Batches.builder(new DefaultLLMClient(provider(own))).build();

        assertThatThrownBy(() -> batches.submit(List.of(FakeClient.item("bad", "m"))))
                .hasMessageContaining("the provider refuses 'bad'");
        BatchHandle handle =
                batches.submit(
                        List.of(
                                FakeClient.item("a", "m"),
                                FakeClient.item("b", "m"),
                                FakeClient.item("c", "m")));
        assertThat(handle.providerIds()).hasSize(2); // 100 bytes each, 250 per part
        batches.cancel(handle);
        assertThat(fake.cancelled()).containsExactly("part-1", "part-2");
    }

    @Test
    void refusesToolsTheProviderCannotCallBeforeAnythingIsSent() {
        FakeBatchProvider fake = new FakeBatchProvider("fake").supporting(DAY);
        Batches batches = Batches.builder(new DefaultLLMClient(provider(fake))).build();
        ChatItem withTool =
                new ChatItem(
                        "a",
                        LLMRequest.builder()
                                .model("m")
                                .addUserMessage("hi")
                                .tools(
                                        List.of(
                                                new ToolSpec(
                                                        "lookup",
                                                        "Looks up",
                                                        Map.of("type", "object"))))
                                .build());
        assertThatThrownBy(() -> batches.submit(List.of(FakeClient.item("ok", "m"), withTool)))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("tool calling");
        assertThat(fake.submitted()).isEmpty();
    }

    @Test
    void refusesAGroundedRequestBecauseGroundingIsNotBatched() {
        FakeBatchProvider fake = new FakeBatchProvider("fake").supporting(DAY);
        Batches batches = Batches.builder(new DefaultLLMClient(provider(fake))).build();
        ChatItem grounded =
                new ChatItem(
                        "a",
                        LLMRequest.builder()
                                .model("m")
                                .addUserMessage("news?")
                                .grounding(Grounding.webSearch())
                                .build());
        assertThatThrownBy(() -> batches.submit(List.of(grounded)))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("'a'")
                .hasMessageContaining("grounding");
        assertThat(fake.submitted()).isEmpty();
    }

    @Test
    void refusesMediaTheModelCannotTakeBeforeAnythingIsSent() {
        FakeBatchProvider fake = new FakeBatchProvider("fake").supporting(DAY);
        Batches batches = Batches.builder(new DefaultLLMClient(provider(fake))).build();
        Media image = Media.of(MediaKind.IMAGE, TinyMedia.png(), "a.png", MediaPolicy.defaults());
        ChatItem withImage =
                new ChatItem(
                        "a",
                        LLMRequest.builder()
                                .model("m")
                                .addMessage(Message.user("look", List.of(image)))
                                .build());
        assertThatThrownBy(() -> batches.submit(List.of(FakeClient.item("ok", "m"), withImage)))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(fake.submitted()).isEmpty();
    }
}
