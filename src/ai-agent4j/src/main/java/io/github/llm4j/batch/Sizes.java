package io.github.llm4j.batch;

import io.github.llm4j.model.Message;
import java.nio.charset.StandardCharsets;

/** The default size estimate of an item, for providers that do not count it themselves. */
final class Sizes {

    /** Room for the JSON around a request: ids, field names, settings, media references. */
    static final int REQUEST_OVERHEAD_BYTES = 512;

    private Sizes() {}

    static long estimate(BatchItem item) {
        long bytes = REQUEST_OVERHEAD_BYTES;
        if (item instanceof EmbeddingItem embedding) return bytes + utf8(embedding.text());
        for (Message message : ((ChatItem) item).request().getMessages()) {
            bytes += utf8(message.getContent());
        }
        return bytes;
    }

    private static long utf8(String text) {
        // Message content and embedding text are never null: both types refuse it.
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
