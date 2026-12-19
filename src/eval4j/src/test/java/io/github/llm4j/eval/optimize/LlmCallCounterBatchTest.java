package io.github.llm4j.eval.optimize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** R7: the optimizer's call counter counts one call per batch item, before the item is sent. */
class LlmCallCounterBatchTest {

    /** Answers at once; refuses every submit when told to. */
    private static final class Answering implements BatchProvider {
        final Map<String, List<BatchItem>> parts = new HashMap<>();
        boolean refuse;

        @Override
        public String providerName() {
            return "fake";
        }

        @Override
        public BatchCapability capability(BatchKind kind, String model) {
            return BatchCapability.of(
                    2, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
        }

        @Override
        public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
            if (refuse) throw new IllegalStateException("queue full");
            String id = "part-" + (parts.size() + 1);
            parts.put(id, List.copyOf(part));
            return id;
        }

        @Override
        public BatchProgress progress(String id) {
            return new BatchProgress(true, 0, 0, 0, 0, 0, 0);
        }

        @Override
        public Stream<BatchResult> results(String id) {
            return parts.get(id).stream()
                    .map(
                            i ->
                                    new BatchResult.Succeeded(
                                            i.id(), LLMResponse.builder().content("ok").build()));
        }

        @Override
        public void cancel(String id) {}
    }

    private static LLMClient clientWith(BatchProvider batches) {
        return new LLMClient() {
            @Override
            public LLMResponse chat(LLMRequest request) {
                return LLMResponse.builder().content("ok").build();
            }

            @Override
            public Stream<LLMResponse> chatStream(LLMRequest request) {
                return Stream.of(chat(request));
            }

            @Override
            public Optional<BatchProvider> batchProvider() {
                return Optional.ofNullable(batches);
            }
        };
    }

    private static List<BatchItem> items(int n) {
        List<BatchItem> items = new ArrayList<>();
        for (int i = 0; i < n; i++)
            items.add(
                    new ChatItem(
                            "i" + i, LLMRequest.builder().model("m").addUserMessage("x").build()));
        return items;
    }

    @Test
    void eachBatchItemCountsAsOneCall() {
        LlmCallCounter counter = LlmCallCounter.wrap(clientWith(new Answering()));
        Batches.builder(counter).build().run(items(3));
        assertThat(counter.count()).isEqualTo(3);
    }

    @Test
    void itemsAreCountedBeforeTheyAreSentSoARefusedSubmitStillCounts() {
        Answering provider = new Answering();
        provider.refuse = true;
        LlmCallCounter counter = LlmCallCounter.wrap(clientWith(provider));
        assertThatThrownBy(() -> Batches.builder(counter).build().submit(items(1)));
        assertThat(counter.count()).isEqualTo(1);
    }

    @Test
    void aCounterWhoseClientHasNoBatchApiHasNone() {
        assertThat(LlmCallCounter.wrap(clientWith(null)).batchProvider()).isEmpty();
    }
}
