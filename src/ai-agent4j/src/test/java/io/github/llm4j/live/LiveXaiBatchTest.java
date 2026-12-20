package io.github.llm4j.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.llm4j.DefaultLLMClient;
import io.github.llm4j.batch.BatchCheckpoint;
import io.github.llm4j.batch.BatchHandle;
import io.github.llm4j.batch.BatchMode;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.provider.openai.OpenAiCompatibleProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * xAI's batch API through the library, against the real service: a batch of two tiny requests is
 * created with its tag, its requests added, its progress read, found again by its tag, and
 * cancelled. It does not wait for answers (they may take hours); {@code RecordedXaiBatchTest}
 * replays a recorded finished batch. Needs {@code XAI_API_KEY}; tagged {@code live}, so it never
 * runs in a default build. It spends at most a few tokens.
 */
@Tag("live")
class LiveXaiBatchTest {

    private static final String MODEL = "grok-4.20-0309-non-reasoning";

    @Test
    void aBatchIsSentFoundByItsTagAndCancelled() throws Exception {
        String key = LiveTargets.env("XAI_API_KEY");
        assumeTrue(key != null, "XAI_API_KEY not set");
        OpenAiCompatibleProvider xai =
                OpenAiCompatibleProvider.xai(LiveTargets.config(key, null, MODEL));
        Batches batches = Batches.builder(new DefaultLLMClient(xai)).build();
        Path dir = Files.createTempDirectory("xai-batch");
        BatchCheckpoint checkpoint = BatchCheckpoint.file(dir.resolve("batch.json"));
        List<ChatItem> items =
                List.of(
                        new ChatItem("a", request("Reply with the word one.")),
                        new ChatItem("b", request("Reply with the word two.")));

        BatchHandle handle = batches.submitOnce(items, checkpoint, "live-xai");
        try {
            assertThat(handle.mode()).isEqualTo(BatchMode.NATIVE);
            assertThat(handle.provider()).isEqualTo("xai");
            BatchCheckpoint.Entry recorded = checkpoint.load().orElseThrow();
            assertThat(recorded.submitted()).isTrue();

            BatchProvider provider = xai.batchProvider().orElseThrow();
            assertThat(provider.find(recorded.tag()))
                    .isEqualTo(new BatchProvider.Lookup.Found(handle.providerIds()));
            BatchProgress progress = batches.progress(handle);
            assertThat(progress.total()).isEqualTo(2);
        } finally {
            batches.cancel(handle);
            checkpoint.clear();
        }
        assertThat(batches.progress(handle).ended()).isTrue();
    }

    private static LLMRequest request(String text) {
        return LLMRequest.builder().model(MODEL).addUserMessage(text).maxTokens(5).build();
    }
}
