package io.github.llm4j.batch;

import io.github.llm4j.exception.LLMException;
import io.github.llm4j.model.LLMResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * A scriptable batch provider for tests: it accepts or refuses parts, reports progress steps and
 * returns whatever results a test gives it, in any order, with gaps, duplicates or unknown ids. It
 * records every call, so a test can assert what was (and was not) sent.
 */
final class FakeBatchProvider implements BatchProvider {

    /** One submitted part, as the fake saw it. */
    record Part(String providerId, BatchKind kind, String model, List<String> itemIds) {}

    private final String name;
    private final Map<String, BatchCapability> capabilities = new HashMap<>();
    private BatchCapability defaultCapability = BatchCapability.NONE;
    private final List<Part> submitted = new ArrayList<>();
    private final List<String> cancelled = new ArrayList<>();
    private final List<String> progressCalls = new ArrayList<>();
    private final Map<String, Integer> pollsUntilEnded = new HashMap<>();
    private final Map<String, Integer> polls = new HashMap<>();
    private final Map<String, List<BatchResult>> scriptedResults = new LinkedHashMap<>();
    private int refuseSubmissionNumber = -1;
    private RuntimeException refusalOf;
    private final java.util.Set<String> endedParts = new java.util.HashSet<>();
    private boolean rejectsCancellingEnded;
    private final java.util.Set<String> rejectedCancels = new java.util.HashSet<>();
    private Function<String, BatchProgress> progressOverride;
    private int submitCalls;
    private int endAfterPolls = 0;
    private boolean neverEnds;
    private boolean endsOnCancel;
    private Function<BatchItem, BatchResult> answer =
            item ->
                    item instanceof EmbeddingItem
                            ? new BatchResult.Embedded(item.id(), new float[] {1f, 2f})
                            : new BatchResult.Succeeded(
                                    item.id(),
                                    LLMResponse.builder().content("answer " + item.id()).build());
    private final Map<String, List<BatchItem>> partItems = new HashMap<>();
    private final Map<String, List<String>> byTag = new HashMap<>();
    private final List<String> tags = new ArrayList<>();
    private boolean findsByTag;
    private final List<List<String>> prepared = new ArrayList<>();
    private int abandoned;
    private RuntimeException preparationRefusal;

    FakeBatchProvider(String name) {
        this.name = name;
    }

    FakeBatchProvider supporting(BatchCapability capability) {
        this.defaultCapability = capability;
        return this;
    }

    FakeBatchProvider supporting(String model, BatchCapability capability) {
        capabilities.put(model, capability);
        return this;
    }

    /** Refuses the n-th submit call (1-based). */
    FakeBatchProvider refusingSubmission(int n) {
        this.refuseSubmissionNumber = n;
        return this;
    }

    /** Fails the n-th submit call (1-based) with this exact exception. */
    FakeBatchProvider failingSubmission(int n, RuntimeException failure) {
        this.refuseSubmissionNumber = n;
        this.refusalOf = failure;
        return this;
    }

    /** Reports this part as ended whatever else is scripted. */
    /** Keeps running until cancelled, and ends once it has been. */
    FakeBatchProvider runningUntilCancelled() {
        this.neverEnds = true;
        this.endsOnCancel = true;
        return this;
    }

    FakeBatchProvider withEndedPart(String providerId) {
        endedParts.add(providerId);
        return this;
    }

    /** Refuses to cancel a part that has ended, as providers do. */
    FakeBatchProvider rejectingCancelOfEndedParts() {
        this.rejectsCancellingEnded = true;
        return this;
    }

    /** Refuses to cancel this part, whatever its state. */
    FakeBatchProvider rejectingCancelOf(String providerId) {
        rejectedCancels.add(providerId);
        return this;
    }

    /** Answers every progress call with this. */
    FakeBatchProvider reportingProgress(Function<String, BatchProgress> progress) {
        this.progressOverride = progress;
        return this;
    }

    /** Each part reports "in progress" for this many progress calls, then ended. */
    FakeBatchProvider endingAfterPolls(int n) {
        this.endAfterPolls = n;
        return this;
    }

    FakeBatchProvider neverEnding() {
        this.neverEnds = true;
        return this;
    }

    FakeBatchProvider answering(Function<BatchItem, BatchResult> answer) {
        this.answer = answer;
        return this;
    }

    /** Replaces what the given (1-based) part returns with exactly these results. */
    FakeBatchProvider resultsForPart(int n, List<BatchResult> results) {
        scriptedResults.put("part-" + n, results);
        return this;
    }

    /** Refuses every preparation with this exception. */
    FakeBatchProvider refusingPreparation(RuntimeException refusal) {
        this.preparationRefusal = refusal;
        return this;
    }

    /** The item ids of each preparation, in order. */
    List<List<String>> prepared() {
        return prepared;
    }

    /** How many preparations were abandoned. */
    int abandoned() {
        return abandoned;
    }

    /** The items of one submitted part, exactly as they reached the provider. */
    List<BatchItem> itemsOf(String partId) {
        return partItems.get(partId);
    }

    List<Part> submitted() {
        return submitted;
    }

    List<String> cancelled() {
        return cancelled;
    }

    /** The tag each part was submitted with, in order (null for none). */
    List<String> tags() {
        return tags;
    }

    /** Looks batches up by their tag (else {@link #find} cannot tell). */
    FakeBatchProvider findingByTag() {
        this.findsByTag = true;
        return this;
    }

    @Override
    public Lookup find(String tag) {
        if (!findsByTag) return Lookup.UNKNOWN;
        List<String> ids = byTag.get(tag);
        return ids == null ? Lookup.ABSENT : new Lookup.Found(ids);
    }

    List<String> progressCalls() {
        return progressCalls;
    }

    @Override
    public String providerName() {
        return name;
    }

    @Override
    public BatchCapability capability(BatchKind kind, String model) {
        return capabilities.getOrDefault(model, defaultCapability);
    }

    @Override
    public Prepared prepare(BatchKind kind, List<BatchItem> items) {
        if (preparationRefusal != null) throw preparationRefusal;
        prepared.add(items.stream().map(BatchItem::id).toList());
        return () -> abandoned++;
    }

    @Override
    public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
        submitCalls++;
        if (submitCalls == refuseSubmissionNumber) {
            throw refusalOf != null ? refusalOf : new LLMException("queue full", 429);
        }
        String id = "part-" + (submitted.size() + 1);
        if (tag != null) byTag.computeIfAbsent(tag, t -> new ArrayList<>()).add(id);
        tags.add(tag);
        submitted.add(new Part(id, kind, model, part.stream().map(BatchItem::id).toList()));
        partItems.put(id, List.copyOf(part));
        pollsUntilEnded.put(id, endAfterPolls);
        return id;
    }

    @Override
    public BatchProgress progress(String providerId) {
        progressCalls.add(providerId);
        if (progressOverride != null) return progressOverride.apply(providerId);
        if (endedParts.contains(providerId)) {
            int done = partItems.getOrDefault(providerId, List.of()).size();
            return new BatchProgress(true, 0, 0, done, 0, 0, 0);
        }
        int seen = polls.merge(providerId, 1, Integer::sum);
        boolean ended =
                (cancelled.contains(providerId) && (!neverEnds || endsOnCancel))
                        || (!neverEnds && seen > pollsUntilEnded.getOrDefault(providerId, 0));
        int size = partItems.getOrDefault(providerId, List.of()).size();
        return ended
                ? new BatchProgress(true, 0, 0, size, 0, 0, 0)
                : new BatchProgress(false, size, 0, 0, 0, 0, 0);
    }

    @Override
    public Stream<BatchResult> results(String providerId) {
        List<BatchResult> scripted = scriptedResults.get(providerId);
        if (scripted != null) return scripted.stream();
        return partItems.get(providerId).stream().map(answer);
    }

    @Override
    public void cancel(String providerId) {
        if (rejectedCancels.contains(providerId)
                || (rejectsCancellingEnded && endedParts.contains(providerId))) {
            throw new LLMException("batch already completed", 400);
        }
        cancelled.add(providerId);
    }
}
