package io.github.llm4j.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.Media;
import io.github.llm4j.model.MediaKind;
import io.github.llm4j.model.MediaPolicy;
import io.github.llm4j.model.Message;
import io.github.llm4j.model.TinyMedia;
import io.github.llm4j.privacy.MaskingLLMClient;
import io.github.llm4j.privacy.PIIType;
import io.github.llm4j.privacy.RegexPIIDetector;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** R8: a batch through the masking client is masked exactly as its calls would be. */
class MaskedBatchTest {

    private static final BatchCapability TWO_PER_PART =
            BatchCapability.of(2, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
    private static final String EMAIL = "alice.secret@example.com";
    private static final String PHONE = "+1 415 555 0199";

    private final TestTime time = new TestTime();

    private static ChatItem item(String id, String system, String user) {
        return new ChatItem(
                id,
                LLMRequest.builder()
                        .model("m")
                        .addSystemMessage(system)
                        .addUserMessage(user)
                        .build());
    }

    private static List<String> textsReaching(FakeBatchProvider provider) {
        List<String> texts = new ArrayList<>();
        for (FakeBatchProvider.Part part : provider.submitted()) {
            for (BatchItem sent : provider.itemsOf(part.providerId())) {
                for (Message m : ((ChatItem) sent).request().getMessages())
                    texts.add(m.getContent());
            }
        }
        return texts;
    }

    @Test
    void noPersonalDataInAnyItemReachesTheProvider() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(TWO_PER_PART);
        MaskingLLMClient masking = new MaskingLLMClient(new FakeClient(provider));

        List<BatchResult> results =
                Batches.builder(masking)
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .run(
                                List.of(
                                        item("a", "Reply to " + EMAIL, "hello"),
                                        item("b", "be brief", "Call me on " + PHONE),
                                        item(
                                                "c",
                                                "be brief",
                                                "Write to " + EMAIL + " or " + PHONE)));

        List<String> sent = textsReaching(provider);
        assertThat(sent).hasSize(6).noneMatch(t -> t.contains(EMAIL) || t.contains("555 0199"));
        assertThat(String.join("\n", sent)).contains("[EMAIL]").contains("[PHONE]");
        assertThat(provider.submitted()).hasSize(2);
        assertThat(results).extracting(BatchResult::id).containsExactly("a", "b", "c");
    }

    @Test
    void answersComeBackAsTheProviderGaveThemAsACallsDo() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(TWO_PER_PART);
        List<BatchResult> results =
                Batches.builder(new MaskingLLMClient(new FakeClient(provider)))
                        .clock(time)
                        .sleeper(time)
                        .build()
                        .run(List.of(item("a", "s", "u")));

        assertThat(((BatchResult.Succeeded) results.get(0)).response().getContent())
                .isEqualTo("answer a");
    }

    @Test
    void eachItemIsCountedOnceForTheMaskingReport() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(TWO_PER_PART);
        List<Map<PIIType, Integer>> reports = new ArrayList<>();
        MaskingLLMClient masking =
                new MaskingLLMClient(
                        new FakeClient(provider),
                        new RegexPIIDetector(),
                        MaskingLLMClient.PERSONAL,
                        reports::add);

        Batches.builder(masking)
                .clock(time)
                .sleeper(time)
                .build()
                .submit(
                        List.of(
                                item("a", "s", EMAIL),
                                item("b", "s", "nothing personal"),
                                item("c", "s", EMAIL)));

        assertThat(reports).containsExactly(Map.of(PIIType.EMAIL, 1), Map.of(PIIType.EMAIL, 1));
    }

    @Test
    void anItemWithMediaIsRefusedBeforeAnythingIsSentUnlessAllowed() {
        FakeBatchProvider provider = new FakeBatchProvider("fake").supporting(TWO_PER_PART);
        Media image = Media.of(MediaKind.IMAGE, TinyMedia.png(), "a.png", MediaPolicy.defaults());
        ChatItem withImage =
                new ChatItem(
                        "img",
                        LLMRequest.builder()
                                .model("m")
                                .addMessage(Message.user("look", List.of(image)))
                                .build());
        List<BatchItem> items = List.of(item("a", "s", "u"), withImage);

        assertThatThrownBy(
                        () ->
                                Batches.builder(new MaskingLLMClient(new FakeClient(provider)))
                                        .build()
                                        .submit(items))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("cannot see inside");
        assertThat(provider.submitted()).isEmpty();

        Batches.builder(new MaskingLLMClient(new FakeClient(provider)).allowUnscannedMedia())
                .build()
                .submit(items);
        assertThat(provider.submitted()).hasSize(1);
    }

    @Test
    void theProvidersOwnChecksSeeTheMaskedItem() {
        FakeBatchProvider fake = new FakeBatchProvider("fake").supporting(TWO_PER_PART);
        List<String> checked = new ArrayList<>();
        BatchProvider recording =
                new Delegating(fake) {
                    @Override
                    public void check(BatchItem item) {
                        checked.add(((ChatItem) item).request().getMessages().get(1).getContent());
                    }

                    @Override
                    public long sizeOf(BatchItem item) {
                        checked.add(
                                "size "
                                        + ((ChatItem) item)
                                                .request()
                                                .getMessages()
                                                .get(1)
                                                .getContent());
                        return 1;
                    }
                };
        Batches.builder(new MaskingLLMClient(new FakeClient(recording)))
                .build()
                .submit(List.of(item("a", "s", EMAIL)));

        assertThat(checked).containsExactly("[EMAIL]", "size [EMAIL]");
    }

    @Test
    void aClientWhoseDelegateHasNoBatchApiHasNone() {
        assertThat(new MaskingLLMClient(new FakeClient(null)).batchProvider()).isEmpty();
    }

    /** Passes everything to another provider; tests override what they watch. */
    static class Delegating implements BatchProvider {
        final BatchProvider inner;

        Delegating(BatchProvider inner) {
            this.inner = inner;
        }

        @Override
        public String providerName() {
            return inner.providerName();
        }

        @Override
        public BatchCapability capability(BatchKind kind, String model) {
            return inner.capability(kind, model);
        }

        @Override
        public void check(BatchItem item) {
            inner.check(item);
        }

        @Override
        public Prepared prepare(BatchKind kind, List<BatchItem> items) {
            return inner.prepare(kind, items);
        }

        @Override
        public long sizeOf(BatchItem item) {
            return inner.sizeOf(item);
        }

        @Override
        public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
            return inner.submit(kind, model, part, tag);
        }

        @Override
        public BatchProgress progress(String providerId) {
            return inner.progress(providerId);
        }

        @Override
        public java.util.stream.Stream<BatchResult> results(String providerId) {
            return inner.results(providerId);
        }

        @Override
        public void cancel(String providerId) {
            inner.cancel(providerId);
        }
    }
}
