package io.github.llm4j.loom.inspect.sim;

import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.model.LLMResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * A provider's batch API for the simulator (phase 38, R15): it takes a batch, ends it at once and
 * answers each item with the scenario's reply, except every third item, which expires, as items of
 * a real batch do when the provider does not reach them in its window. No network, no key.
 */
final class SimBatches implements BatchProvider {

    /** Every this-many-th item expires. */
    private static final int EXPIRE_EVERY = 3;

    private static final int MAX_ITEMS = 1000;
    private static final long MAX_BYTES = 10_000_000L;
    private static final int PROMPT_TOKENS = 200;
    private static final int COMPLETION_TOKENS = 40;

    private final String model;
    private final String reply;
    private final Map<String, List<BatchItem>> batches = new ConcurrentHashMap<>();

    SimBatches(String model, String reply) {
        this.model = model;
        this.reply = reply;
    }

    @Override
    public String providerName() {
        return "sim";
    }

    @Override
    public BatchCapability capability(BatchKind kind, String requested) {
        return BatchCapability.of(
                MAX_ITEMS, MAX_BYTES, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
    }

    @Override
    public String submit(BatchKind kind, String requested, List<BatchItem> part, String tag) {
        String id = "sim-batch-" + (batches.size() + 1);
        batches.put(id, List.copyOf(part));
        return id;
    }

    @Override
    public BatchProgress progress(String providerId) {
        List<BatchItem> items = batches.getOrDefault(providerId, List.of());
        int expired = items.size() / EXPIRE_EVERY;
        return new BatchProgress(true, 0, 0, items.size() - expired, 0, expired, 0);
    }

    @Override
    public Stream<BatchResult> results(String providerId) {
        List<BatchItem> items = batches.getOrDefault(providerId, List.of());
        List<BatchResult> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            String id = items.get(i).id();
            if (i % EXPIRE_EVERY == EXPIRE_EVERY - 1) out.add(new BatchResult.Expired(id));
            else
                out.add(
                        new BatchResult.Succeeded(
                                id,
                                LLMResponse.builder()
                                        .content(reply)
                                        .model(model)
                                        .tokenUsage(
                                                PROMPT_TOKENS,
                                                COMPLETION_TOKENS,
                                                PROMPT_TOKENS + COMPLETION_TOKENS)
                                        .build()));
        }
        return out.stream();
    }

    @Override
    public void cancel(String providerId) {
        batches.remove(providerId);
    }
}
