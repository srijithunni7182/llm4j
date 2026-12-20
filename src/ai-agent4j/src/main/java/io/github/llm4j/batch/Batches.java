package io.github.llm4j.batch;

import io.github.llm4j.LLMClient;
import io.github.llm4j.agent.rag.embedding.EmbeddingProvider;
import io.github.llm4j.audit.AuditLogger;
import io.github.llm4j.budget.BudgetedLLMClient;
import io.github.llm4j.exception.LLMException;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.ratelimit.RateLimited;
import io.github.llm4j.ratelimit.Sleeper;
import io.github.llm4j.telemetry.ErrorCategory;
import io.github.llm4j.telemetry.ModelCallEvent;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Submits many independent requests at once and gives back exactly one result per request.
 *
 * <p>Where the client's provider has a batch API ({@link LLMClient#batchProvider()}) and it is
 * recorded as supporting every item's model, the batch goes through it, at the provider's batch
 * price, split into parts that fit the provider's limits and, for several models, one part per
 * model. Otherwise the batch is refused ({@link Fallback#REFUSE}, the default), or, when the caller
 * opts in with {@link Fallback#CONCURRENT}, run as ordinary calls on a bounded pool through the
 * same client, at the standard price. A batch never mixes the two.
 *
 * <pre>{@code
 * Batches batches = Batches.builder(client).build();
 * List<BatchResult> results = batches.run(items);      // submit, wait, read
 * }</pre>
 *
 * <p>For control over the wait, use {@link #submit}, {@link #progress}, {@link #await}, {@link
 * #results} and {@link #cancel}. A native batch outlives this process: keep {@link
 * BatchHandle#token()} and resume it elsewhere. Thread-safe.
 */
public final class Batches {

    /** What to do when a batch cannot go through the provider's batch API. */
    public enum Fallback {
        /** Refuse with {@link BatchNotSupportedException}; nothing is sent. The default. */
        REFUSE,
        /** Run the items as ordinary calls on a bounded pool, at the standard price. */
        CONCURRENT
    }

    /** The most calls the fallback runs at once. */
    public static final int MAX_CONCURRENCY = 64;

    /** How many texts the embedding fallback sends in one {@code embedBatch} call. */
    static final int EMBEDDING_CHUNK = 16;

    /** How many rate-limit waits the fallback makes for one item before failing it. */
    static final int RATE_LIMIT_RETRIES = 3;

    /** The longest rate-limit wait the fallback makes for one item; longer fails the item. */
    static final Duration LONGEST_RATE_LIMIT_WAIT = Duration.ofMinutes(5);

    /**
     * How long to wait for a cancelled batch to end before giving its unread items up as cancelled.
     */
    static final Duration CANCEL_GRACE = Duration.ofMinutes(15);

    /** The provider name a fallback batch's handle carries. */
    static final String CONCURRENT_PROVIDER = "concurrent";

    private static final Logger log = LoggerFactory.getLogger(Batches.class);

    /** The audit event types a batch writes (R18). */
    static final String SUBMITTED = "BATCH_SUBMITTED";

    static final String CANCELLED = "BATCH_CANCELLED";
    static final String ENDED = "BATCH_ENDED";

    private final BatchKind kind;
    private final LLMClient client;
    private final EmbeddingProvider embeddings;
    private final BatchProvider provider;
    private final Fallback fallback;
    private final int concurrency;
    private final Duration pollFirst;
    private final Duration pollMax;
    private final Duration deadline;
    private final Clock clock;
    private final Sleeper sleeper;
    private final BatchListener listener;
    private final AuditLogger audit;
    private final Set<String> reported = ConcurrentHashMap.newKeySet();
    private final Map<String, ConcurrentRun> runs = new ConcurrentHashMap<>();
    private final Map<String, Duration> windows = new ConcurrentHashMap<>();
    private final Set<String> cancelledParts = ConcurrentHashMap.newKeySet();

    private Batches(Builder b) {
        this.kind = b.kind;
        this.client = b.client;
        this.embeddings = b.embeddings;
        this.provider =
                (b.client != null ? b.client.batchProvider() : b.embeddings.batchProvider())
                        .orElse(null);
        this.fallback = b.fallback;
        this.concurrency = b.concurrency;
        this.pollFirst = b.pollFirst;
        this.pollMax = b.pollMax;
        this.deadline = b.deadline;
        this.clock = b.clock;
        this.sleeper = b.sleeper;
        this.listener = b.listener;
        this.audit = b.audit;
    }

    /** Batches of chat requests sent through this client and the wrappers around it. */
    public static Builder builder(LLMClient client) {
        return new Builder(BatchKind.CHAT, Objects.requireNonNull(client, "client"), null);
    }

    /** Batches of texts to embed with this provider. */
    public static Builder builder(EmbeddingProvider embeddings) {
        return new Builder(
                BatchKind.EMBEDDING, null, Objects.requireNonNull(embeddings, "embeddings"));
    }

    /**
     * Checks the items, then submits them: every part is accepted, or the accepted parts are
     * cancelled and a {@link BatchSubmissionException} is thrown. Returns once the provider has
     * accepted the whole batch (or, for the fallback, once the calls have started).
     *
     * @throws IllegalArgumentException for an empty list, a duplicate id, an item of the wrong
     *     kind, or an item the provider refuses or that is larger than one provider batch; nothing
     *     is sent
     * @throws BatchNotSupportedException when the batch cannot go native and the fallback is not
     *     allowed; nothing is sent
     */
    public BatchHandle submit(List<? extends BatchItem> items) {
        return submit(items, plan(items), null);
    }

    private BatchHandle submit(List<? extends BatchItem> items, Plan plan, String tag) {
        List<String> itemIds = items.stream().map(BatchItem::id).toList();
        BatchHandle handle =
                plan.mode == BatchMode.NATIVE
                        ? submitNative(plan, itemIds, tag)
                        : startConcurrent(plan, items, itemIds);
        notify(l -> l.submitted(handle));
        audit(handle, SUBMITTED, Map.of());
        return handle;
    }

    /**
     * {@link #submit}, journaled so that a crash never pays for the same batch twice (R13). Before
     * the batch is sent, an intent (a random tag, {@code key} and the item ids) is saved to {@code
     * checkpoint}; once the provider accepts it, its token. Called again after a crash with the
     * same key and items:
     *
     * <ul>
     *   <li>with a saved token, the recorded batch is resumed and nothing is sent;
     *   <li>with only an intent, the provider is asked for a batch with the tag: one found is
     *       resumed, and only a provider that is sure there is none lets it be sent again;
     *   <li>otherwise, and for a record with another key or other items, it refuses with {@link
     *       BatchStateUnknownException} and sends nothing; {@link #restart} settles it.
     * </ul>
     *
     * A batch that runs as ordinary calls (the fallback) is not journaled: there is no batch to
     * find again. Clear the checkpoint once the results are safely used.
     */
    public BatchHandle submitOnce(
            List<? extends BatchItem> items, BatchCheckpoint checkpoint, String key) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        Objects.requireNonNull(key, "key");
        Plan plan = plan(items);
        List<String> itemIds = items.stream().map(BatchItem::id).toList();
        java.util.Optional<BatchCheckpoint.Entry> recorded = checkpoint.load();
        if (recorded.isPresent()) {
            BatchCheckpoint.Entry entry = recorded.get();
            requireSameWork(entry, key, itemIds, checkpoint);
            if (entry.submitted()) return resumed(BatchHandle.parse(entry.token()), itemIds);
            BatchHandle found = lookUp(entry, plan, itemIds, checkpoint);
            if (found != null) {
                checkpoint.save(entry.withToken(found.token()));
                return resumed(found, itemIds);
            }
            return submitJournaled(items, plan, entry, checkpoint);
        }
        if (plan.mode == BatchMode.CONCURRENT) return submit(items, plan, null);
        BatchCheckpoint.Entry intent = new BatchCheckpoint.Entry(newTag(), key, itemIds, null);
        checkpoint.save(intent);
        return submitJournaled(items, plan, intent, checkpoint);
    }

    /**
     * Settles a checkpoint after {@link BatchStateUnknownException}: cancels the recorded batch
     * when its token was saved, and forgets the record, so the next {@link #submitOnce} sends a new
     * batch. Use it only once you know from the provider's console that no batch is running, or
     * that paying for a second one is acceptable.
     */
    public void restart(BatchCheckpoint checkpoint) {
        java.util.Optional<BatchCheckpoint.Entry> recorded = checkpoint.load();
        if (recorded.isPresent() && recorded.get().submitted()) {
            BatchHandle handle =
                    BatchHandle.parse(recorded.get().token()).withItemIds(recorded.get().itemIds());
            if (handle.mode() == BatchMode.NATIVE) cancel(handle);
        }
        checkpoint.clear();
    }

    private static void requireSameWork(
            BatchCheckpoint.Entry entry,
            String key,
            List<String> itemIds,
            BatchCheckpoint checkpoint) {
        if (!entry.key().equals(key) || !entry.itemIds().equals(itemIds)) {
            throw new BatchStateUnknownException(
                    checkpoint
                            + " records a batch for other work (key '"
                            + entry.key()
                            + "', "
                            + entry.itemIds().size()
                            + " items); it was neither resumed nor sent again. Read or cancel that batch, or restart"
                            + " it to discard the record");
        }
    }

    private BatchHandle lookUp(
            BatchCheckpoint.Entry entry,
            Plan plan,
            List<String> itemIds,
            BatchCheckpoint checkpoint) {
        BatchProvider.Lookup lookup =
                provider == null ? BatchProvider.Lookup.UNKNOWN : provider.find(entry.tag());
        if (lookup instanceof BatchProvider.Lookup.Absent) return null;
        if (lookup instanceof BatchProvider.Lookup.Found found
                && found.providerIds().size() == plan.parts.size()) {
            found.providerIds().forEach(id -> windows.put(id, plan.window));
            return new BatchHandle(
                    provider.providerName(),
                    kind,
                    BatchMode.NATIVE,
                    found.providerIds(),
                    clock.instant(),
                    itemIds.size(),
                    itemIds);
        }
        String why =
                lookup instanceof BatchProvider.Lookup.Found found
                        ? "found "
                                + found.providerIds().size()
                                + " batch(es) tagged '"
                                + entry.tag()
                                + "' where "
                                + plan.parts.size()
                                + " were to be sent"
                        : "cannot look a batch up by its tag";
        throw new BatchStateUnknownException(
                "a batch tagged '"
                        + entry.tag()
                        + "' may already have been submitted (the process stopped before its id was saved"
                        + " in "
                        + checkpoint
                        + "), and the provider "
                        + why
                        + "; nothing was sent. Check the provider's console, then restart the batch to send it"
                        + " again");
    }

    private BatchHandle submitJournaled(
            List<? extends BatchItem> items,
            Plan plan,
            BatchCheckpoint.Entry intent,
            BatchCheckpoint checkpoint) {
        BatchHandle handle;
        try {
            handle = submit(items, plan, intent.tag());
        } catch (BatchSubmissionException failure) {
            // a part that may exist keeps the intent, so the next call asks the provider for it
            if (!failure.outcomeUnknown()) checkpoint.clear();
            throw failure;
        } catch (RuntimeException refused) {
            checkpoint.clear(); // refused before anything was sent (a budget, a check)
            throw refused;
        }
        checkpoint.save(intent.withToken(handle.token()));
        return handle;
    }

    private BatchHandle resumed(BatchHandle handle, List<String> itemIds) {
        BatchHandle withIds = handle.withItemIds(itemIds);
        log.info(
                "resuming batch {} at {} instead of submitting it again",
                withIds.providerIds(),
                withIds.provider());
        return withIds;
    }

    private static String newTag() {
        return "llm4j-" + UUID.randomUUID().toString().replace("-", "");
    }

    /** How far the batch has got, asked of the provider. */
    public BatchProgress progress(BatchHandle handle) {
        BatchProgress progress = progressOf(handle);
        notify(l -> l.progress(handle, progress));
        return progress;
    }

    /**
     * Waits for the batch to end and returns its results. A native batch is polled with an
     * increasing interval; past its deadline (the builder's {@code deadline}, else the provider's
     * window, both counted from submission) it is cancelled, and what had not finished comes back
     * {@link BatchResult.Cancelled}. It never waits forever.
     */
    public List<BatchResult> await(BatchHandle handle) {
        if (handle.mode() == BatchMode.CONCURRENT) {
            try {
                concurrentRun(handle).awaitDone(deadline, CANCEL_GRACE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LLMException("interrupted while waiting for a fallback batch", e);
            }
            return results(handle);
        }
        return pollUntilEnded(handle);
    }

    /** {@link #submit}, then {@link #await}. */
    public List<BatchResult> run(List<? extends BatchItem> items) {
        return await(submit(items));
    }

    /**
     * One result per item, in the order the items were submitted, once the batch has ended. An item
     * the provider never answered is {@link BatchResult.Expired}, or {@link BatchResult.Cancelled}
     * after a cancel.
     *
     * @throws IllegalStateException when the batch has not ended, or for a handle without its item
     *     ids (add them with {@link BatchHandle#withItemIds})
     * @throws BatchProtocolException when the provider answers an id that was never sent, or one id
     *     twice
     */
    public List<BatchResult> results(BatchHandle handle) {
        if (handle.itemIds().isEmpty()) {
            throw new IllegalStateException(
                    "this handle has no item ids, so it cannot give one result per item; a handle parsed from a token"
                            + " needs them back: handle.withItemIds(ids)");
        }
        List<BatchResult> results =
                handle.mode() == BatchMode.CONCURRENT
                        ? concurrentResults(handle)
                        : nativeResults(handle);
        BatchProgress counts = count(results);
        if (reported.add(String.join(",", handle.providerIds()))) {
            if (kind == BatchKind.CHAT) reportCalls(handle, results);
            audit(handle, ENDED, countsOf(counts));
        }
        notify(l -> l.ended(handle, counts));
        return results;
    }

    /** Asks the provider to stop the batch; items already answered keep their results. */
    public void cancel(BatchHandle handle) {
        if (handle.mode() == BatchMode.CONCURRENT) {
            concurrentRun(handle).cancel();
        } else {
            cancelNative(handle);
        }
        audit(handle, CANCELLED, Map.of());
    }

    /**
     * Cancels each part that has not ended, one at a time: a provider may refuse to cancel a part
     * that is done, and one part's refusal must not leave the others running or lose answers.
     */
    private void cancelNative(BatchHandle handle) {
        BatchProvider own = nativeProviderFor(handle);
        for (String id : handle.providerIds()) {
            try {
                if (own.progress(id).ended()) continue;
                own.cancel(id);
                cancelledParts.add(id);
            } catch (RuntimeException refused) {
                log.warn(
                        "could not cancel part {} of batch at {}: {}",
                        id,
                        handle.provider(),
                        refused.getMessage());
            }
        }
    }

    // ---- planning

    private record Part(String model, List<BatchItem> items) {}

    private record Plan(BatchMode mode, List<Part> parts, Duration window, String fallbackReason) {}

    private Plan plan(List<? extends BatchItem> items) {
        requireItems(items);
        Map<String, List<BatchItem>> byModel = new LinkedHashMap<>();
        for (BatchItem item : items)
            byModel.computeIfAbsent(modelOf(item), m -> new ArrayList<>()).add(item);

        String reason = unsupportedReason(byModel.keySet());
        if (reason == null) return nativePlan(byModel);
        if (fallback == Fallback.REFUSE) {
            throw new BatchNotSupportedException(
                    reason
                            + "; nothing was sent. To run the items as ordinary calls at the standard price, build"
                            + " Batches with .fallback(Batches.Fallback.CONCURRENT)");
        }
        return new Plan(BatchMode.CONCURRENT, List.of(), null, reason);
    }

    private String unsupportedReason(Set<String> models) {
        if (provider == null) {
            return "the client offers no native batch API, so "
                    + describe(models)
                    + " cannot be batched";
        }
        List<String> unsupported =
                models.stream()
                        .filter(m -> !provider.capability(kind, m).supported())
                        .collect(Collectors.toList());
        if (unsupported.isEmpty()) return null;
        return "provider "
                + provider.providerName()
                + " has no native batch support recorded for "
                + describe(unsupported);
    }

    private Plan nativePlan(Map<String, List<BatchItem>> byModel) {
        byModel.values().forEach(list -> list.forEach(provider::check));
        List<Part> parts = new ArrayList<>();
        Duration window = Duration.ZERO;
        for (Map.Entry<String, List<BatchItem>> group : byModel.entrySet()) {
            BatchCapability capability = provider.capability(kind, group.getKey());
            parts.addAll(split(group.getKey(), group.getValue(), capability));
            if (capability.window().compareTo(window) > 0) window = capability.window();
        }
        return new Plan(BatchMode.NATIVE, parts, window, null);
    }

    private List<Part> split(String model, List<BatchItem> items, BatchCapability capability) {
        List<Part> parts = new ArrayList<>();
        List<BatchItem> current = new ArrayList<>();
        long bytes = 0;
        for (BatchItem item : items) {
            long size = provider.sizeOf(item);
            if (size > capability.maxBytes()) {
                throw new IllegalArgumentException(
                        "item '"
                                + item.id()
                                + "' is "
                                + size
                                + " bytes, more than the "
                                + capability.maxBytes()
                                + " bytes one batch of provider "
                                + provider.providerName()
                                + " takes; nothing was sent");
            }
            if (!current.isEmpty()
                    && (current.size() == capability.maxItems()
                            || bytes + size > capability.maxBytes())) {
                parts.add(new Part(model, List.copyOf(current)));
                current.clear();
                bytes = 0;
            }
            current.add(item);
            bytes += size;
        }
        parts.add(new Part(model, List.copyOf(current)));
        return parts;
    }

    private void requireItems(List<? extends BatchItem> items) {
        Objects.requireNonNull(items, "items");
        if (items.isEmpty()) throw new IllegalArgumentException("a batch needs at least one item");
        Set<String> seen = new HashSet<>();
        for (BatchItem item : items) {
            Objects.requireNonNull(item, "item");
            if (item.kind() != kind) {
                throw new IllegalArgumentException(
                        kind == BatchKind.CHAT
                                ? "this is a chat batch; embedding item '"
                                        + item.id()
                                        + "' belongs in a batch built with Batches.builder(EmbeddingProvider)"
                                : "this is an embedding batch; chat item '"
                                        + item.id()
                                        + "' belongs in a batch built with Batches.builder(LLMClient)");
            }
            if (!seen.add(item.id())) {
                throw new IllegalArgumentException(
                        "duplicate id '" + item.id() + "': every item in a batch needs its own id");
            }
        }
    }

    private static String modelOf(BatchItem item) {
        return item instanceof ChatItem chat ? chat.request().getModel() : null;
    }

    private static String describe(java.util.Collection<String> models) {
        List<String> names =
                models.stream().map(m -> m == null ? "(the default model)" : m).toList();
        return (names.size() == 1 ? "model " : "models ") + String.join(", ", names);
    }

    // ---- the native route

    private BatchHandle submitNative(Plan plan, List<String> itemIds, String tag) {
        List<BatchItem> everyItem = plan.parts.stream().flatMap(p -> p.items.stream()).toList();
        BatchProvider.Prepared prepared = provider.prepare(kind, everyItem);
        List<String> accepted = new ArrayList<>();
        int total = plan.parts.size();
        for (int i = 0; i < total; i++) {
            Part part = plan.parts.get(i);
            try {
                accepted.add(provider.submit(kind, part.model, part.items, tag));
            } catch (RuntimeException refused) {
                BatchSubmissionException failure = undo(accepted, i + 1, total, refused);
                abandon(prepared, failure);
                throw failure;
            }
        }
        accepted.forEach(id -> windows.put(id, plan.window));
        return new BatchHandle(
                provider.providerName(),
                kind,
                BatchMode.NATIVE,
                accepted,
                clock.instant(),
                itemIds.size(),
                itemIds);
    }

    private static void abandon(BatchProvider.Prepared prepared, BatchSubmissionException failure) {
        try {
            prepared.abandon();
        } catch (RuntimeException abandonFailed) {
            failure.addSuppressed(abandonFailed);
        }
    }

    /** Whether a failed submit may still have created the batch: no answer, or a server error. */
    private static boolean unclear(RuntimeException failure) {
        return failure instanceof io.github.llm4j.exception.ServiceUnavailableException
                || failure.getCause() instanceof java.io.IOException;
    }

    private BatchSubmissionException undo(
            List<String> accepted, int part, int total, RuntimeException refused) {
        BatchSubmissionException failure =
                new BatchSubmissionException(
                        "provider "
                                + provider.providerName()
                                + " refused part "
                                + part
                                + " of "
                                + total
                                + "; cancelled the "
                                + accepted.size()
                                + " accepted part(s), so nothing of this batch is left running"
                                + (unclear(refused)
                                        ? ", except that part "
                                                + part
                                                + " may have been created: its reply was lost"
                                        : ""),
                        refused,
                        unclear(refused));
        for (String id : accepted) {
            try {
                provider.cancel(id);
            } catch (RuntimeException cancelFailed) {
                failure.addSuppressed(cancelFailed);
            }
        }
        return failure;
    }

    private BatchProvider nativeProviderFor(BatchHandle handle) {
        if (provider == null || !provider.providerName().equals(handle.provider())) {
            throw new IllegalArgumentException(
                    "this handle belongs to provider "
                            + handle.provider()
                            + ", but these Batches use "
                            + (provider == null
                                    ? "a client with no native batch API"
                                    : "provider " + provider.providerName())
                            + "; build Batches with a client for "
                            + handle.provider());
        }
        return provider;
    }

    private BatchProgress progressOf(BatchHandle handle) {
        if (handle.mode() == BatchMode.CONCURRENT) return concurrentRun(handle).progress();
        BatchProvider own = nativeProviderFor(handle);
        BatchProgress sum = null;
        for (String id : handle.providerIds()) {
            BatchProgress part = own.progress(id);
            sum = sum == null ? part : sum.plus(part);
        }
        return sum;
    }

    private List<BatchResult> pollUntilEnded(BatchHandle handle) {
        Instant deadlineAt =
                handle.submittedAt().plus(deadline != null ? deadline : windowOf(handle));
        Instant giveUpAt = null;
        Duration interval = pollFirst;
        while (true) {
            if (progress(handle).ended()) return results(handle);
            Instant now = clock.instant();
            if (giveUpAt == null && !now.isBefore(deadlineAt)) {
                cancel(handle);
                giveUpAt = now.plus(CANCEL_GRACE);
                continue;
            }
            if (giveUpAt != null && !now.isBefore(giveUpAt)) return givenUp(handle);
            sleep(interval, handle);
            interval =
                    interval.multipliedBy(2).compareTo(pollMax) > 0
                            ? pollMax
                            : interval.multipliedBy(2);
        }
    }

    private Duration windowOf(BatchHandle handle) {
        Duration window = windows.get(handle.providerIds().get(0));
        return window != null ? window : Duration.ofHours(24);
    }

    private List<BatchResult> givenUp(BatchHandle handle) {
        log.warn(
                "batch {} of provider {} had not ended {} after it was cancelled; its unread items are reported cancelled."
                        + " Its results may still be read later from the handle's token",
                handle.providerIds(),
                handle.provider(),
                CANCEL_GRACE);
        List<BatchResult> results =
                handle.itemIds().stream()
                        .map(id -> (BatchResult) new BatchResult.Cancelled(id))
                        .toList();
        BatchProgress counts = count(results);
        if (reported.add(String.join(",", handle.providerIds()))) {
            if (kind == BatchKind.CHAT) reportCalls(handle, results);
            audit(handle, ENDED, countsOf(counts));
        }
        notify(l -> l.ended(handle, counts));
        return results;
    }

    private void sleep(Duration interval, BatchHandle handle) {
        try {
            sleeper.sleep(interval);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LLMException(
                    "interrupted while waiting for batch "
                            + handle.providerIds()
                            + "; it is still running at provider "
                            + handle.provider()
                            + ", so resume it from its token rather than submit it again",
                    e);
        }
    }

    private List<BatchResult> nativeResults(BatchHandle handle) {
        BatchProvider own = nativeProviderFor(handle);
        if (!progressOf(handle).ended()) {
            throw new IllegalStateException(
                    "batch "
                            + handle.providerIds()
                            + " has not ended; wait with await(handle) or cancel it first");
        }
        Set<String> expected = new HashSet<>(handle.itemIds());
        Map<String, BatchResult> answered = new LinkedHashMap<>();
        for (String id : handle.providerIds()) {
            try (Stream<BatchResult> part = own.results(id)) {
                part.forEach(result -> accept(own, expected, answered, result));
            }
        }
        boolean cancelled =
                handle.providerIds().stream().anyMatch(cancelledParts::contains)
                        || progressOf(handle).cancelled() > 0;
        List<BatchResult> results = new ArrayList<>();
        for (String id : handle.itemIds()) {
            BatchResult result = answered.get(id);
            if (result == null)
                result = cancelled ? new BatchResult.Cancelled(id) : new BatchResult.Expired(id);
            results.add(result);
        }
        return List.copyOf(results);
    }

    private static void accept(
            BatchProvider own,
            Set<String> expected,
            Map<String, BatchResult> answered,
            BatchResult result) {
        if (!expected.contains(result.id())) {
            throw new BatchProtocolException(
                    "provider "
                            + own.providerName()
                            + " returned a result for '"
                            + result.id()
                            + "', which this batch never sent");
        }
        if (answered.put(result.id(), result) != null) {
            throw new BatchProtocolException(
                    "provider "
                            + own.providerName()
                            + " returned two results for '"
                            + result.id()
                            + "'");
        }
    }

    // ---- the fallback

    private BatchHandle startConcurrent(
            Plan plan, List<? extends BatchItem> items, List<String> itemIds) {
        notify(l -> l.fallback(plan.fallbackReason));
        List<List<BatchItem>> groups = new ArrayList<>();
        int size = kind == BatchKind.CHAT ? 1 : EMBEDDING_CHUNK;
        for (int i = 0; i < items.size(); i += size) {
            groups.add(List.copyOf(items.subList(i, Math.min(items.size(), i + size))));
        }
        ConcurrentRun run =
                ConcurrentRun.cancellable(
                        groups,
                        concurrency,
                        kind == BatchKind.CHAT
                                ? this::callEach
                                : (group, cancelled) -> embedChunk(group));
        String id = "local-" + UUID.randomUUID();
        runs.put(id, run);
        return new BatchHandle(
                CONCURRENT_PROVIDER,
                kind,
                BatchMode.CONCURRENT,
                List.of(id),
                clock.instant(),
                itemIds.size(),
                itemIds);
    }

    private ConcurrentRun concurrentRun(BatchHandle handle) {
        ConcurrentRun run = runs.get(handle.providerIds().get(0));
        if (run == null) {
            throw new IllegalStateException(
                    "a fallback batch runs in the process that started it and cannot be resumed here; submit its items"
                            + " again");
        }
        return run;
    }

    private List<BatchResult> concurrentResults(BatchHandle handle) {
        ConcurrentRun run = concurrentRun(handle);
        if (!run.ended()) {
            throw new IllegalStateException(
                    "this fallback batch has not ended; wait with await(handle) first");
        }
        return handle.itemIds().stream()
                .map(
                        id ->
                                run.result(id) != null
                                        ? run.result(id)
                                        : (BatchResult) new BatchResult.Cancelled(id))
                .toList();
    }

    private List<BatchResult> callEach(List<BatchItem> group, BooleanSupplier cancelled) {
        return group.stream().map(item -> call((ChatItem) item, cancelled)).toList();
    }

    private BatchResult call(ChatItem item, BooleanSupplier cancelled) {
        int waits = 0;
        while (true) {
            if (cancelled.getAsBoolean()) return new BatchResult.Cancelled(item.id());
            try {
                return new BatchResult.Succeeded(item.id(), client.chat(item.request()));
            } catch (RateLimited limited) {
                Duration wait = limited.info().waitFrom(clock.instant());
                if (waits == RATE_LIMIT_RETRIES || wait.compareTo(LONGEST_RATE_LIMIT_WAIT) > 0) {
                    return failed(item.id(), ErrorCategory.RATE_LIMITED, limited);
                }
                try {
                    sleeper.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return failed(item.id(), ErrorCategory.OTHER, e);
                }
                waits++;
            } catch (RuntimeException e) {
                return failed(item.id(), ErrorCategory.of(e), e);
            }
        }
    }

    private List<BatchResult> embedChunk(List<BatchItem> chunk) {
        List<String> texts = chunk.stream().map(item -> ((EmbeddingItem) item).text()).toList();
        List<float[]> vectors;
        try {
            vectors = embeddings.embedBatch(texts);
        } catch (RuntimeException e) {
            return chunk.stream().map(item -> failed(item.id(), ErrorCategory.of(e), e)).toList();
        }
        if (vectors == null || vectors.size() != texts.size()) {
            String message =
                    "the embedding provider returned "
                            + (vectors == null ? 0 : vectors.size())
                            + " vectors for "
                            + texts.size()
                            + " texts";
            return chunk.stream()
                    .map(
                            item ->
                                    (BatchResult)
                                            new BatchResult.Failed(
                                                    item.id(),
                                                    new BatchError(
                                                            ErrorCategory.SERVER_ERROR, message)))
                    .toList();
        }
        int dimensions = embeddings.getDimensions();
        List<BatchResult> results = new ArrayList<>();
        for (int i = 0; i < chunk.size(); i++) {
            float[] vector = vectors.get(i);
            String id = chunk.get(i).id();
            if (dimensions > 0 && vector.length != dimensions) {
                results.add(
                        new BatchResult.Failed(
                                id,
                                new BatchError(
                                        ErrorCategory.SERVER_ERROR,
                                        "the embedding provider returned a vector of "
                                                + vector.length
                                                + " dimensions, expected "
                                                + dimensions)));
            } else {
                results.add(new BatchResult.Embedded(id, vector));
            }
        }
        return results;
    }

    private static BatchResult failed(String id, ErrorCategory category, Throwable cause) {
        String message =
                cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
        return new BatchResult.Failed(id, new BatchError(category, message));
    }

    // ---- shared

    private static BatchProgress count(List<BatchResult> results) {
        int succeeded = 0;
        int failed = 0;
        int expired = 0;
        int cancelled = 0;
        for (BatchResult result : results) {
            if (result instanceof BatchResult.Failed) failed++;
            else if (result instanceof BatchResult.Expired) expired++;
            else if (result instanceof BatchResult.Cancelled) cancelled++;
            else succeeded++;
        }
        return new BatchProgress(true, 0, 0, succeeded, failed, expired, cancelled);
    }

    // ---- telemetry and audit (R14, R18)

    private void reportCalls(BatchHandle handle, List<BatchResult> results) {
        Instant readAt = clock.instant();
        long waited = Math.max(0, Duration.between(handle.submittedAt(), readAt).toMillis());
        for (BatchResult result : results) {
            ModelCallEvent event = callEvent(handle, result, waited);
            notify(l -> l.call(event));
        }
    }

    private static ModelCallEvent callEvent(BatchHandle handle, BatchResult result, long waited) {
        ModelCallEvent.Builder event =
                ModelCallEvent.builder()
                        .startedAt(handle.submittedAt())
                        .durationMillis(waited)
                        .batch(
                                handle.mode(),
                                handle.provider(),
                                String.join(",", handle.providerIds()));
        if (result instanceof BatchResult.Succeeded ok) {
            describe(event, ok.response());
        } else if (result instanceof BatchResult.Failed failed) {
            event.failed(failed.error().category(), "BatchError");
        } else if (result instanceof BatchResult.Expired) {
            event.failed(ErrorCategory.TIMEOUT, "BatchExpired");
        } else {
            event.failed(ErrorCategory.OTHER, "BatchCancelled");
        }
        return event.build();
    }

    private static void describe(ModelCallEvent.Builder event, LLMResponse response) {
        event.model(response.getModel())
                .finishReason(response.getFinishReason())
                .toolCallsRequested(response.getToolCalls().size());
        LLMResponse.TokenUsage usage = response.getTokenUsage();
        if (usage != null) {
            event.promptTokens(usage.getPromptTokens())
                    .completionTokens(usage.getCompletionTokens())
                    .totalTokens(usage.getTotalTokens());
        }
        Map<String, Object> meta = response.getMetadata();
        if (meta != null) {
            event.usageEstimated(Boolean.TRUE.equals(meta.get(BudgetedLLMClient.ESTIMATED)));
            if (meta.get(BudgetedLLMClient.COST) instanceof BigDecimal cost) event.cost(cost);
        }
    }

    private static Map<String, Object> countsOf(BatchProgress counts) {
        return Map.of(
                "succeeded", counts.succeeded(),
                "failed", counts.failed(),
                "expired", counts.expired(),
                "cancelled", counts.cancelled());
    }

    /** Writes one audit record: the handle's numbers and names, never an item's text. */
    private void audit(BatchHandle handle, String type, Map<String, Object> counts) {
        if (audit == null) return;
        Map<String, Object> metadata = new LinkedHashMap<>(counts);
        metadata.put("provider", handle.provider());
        metadata.put("mode", handle.mode().name());
        metadata.put("kind", handle.kind().name());
        metadata.put("items", handle.itemCount());
        metadata.put("provider_ids", List.copyOf(handle.providerIds()));
        try {
            audit.logConversationEvent(handle.providerIds().get(0), null, type, metadata);
        } catch (RuntimeException e) {
            log.warn(
                    "could not write the {} audit record for batch {}",
                    type,
                    handle.providerIds(),
                    e);
        }
    }

    private void notify(Consumer<BatchListener> event) {
        try {
            event.accept(listener);
        } catch (RuntimeException e) {
            log.warn("a batch listener failed; the batch carries on", e);
        }
    }

    /** Settings for {@link Batches}. */
    public static final class Builder {
        private final BatchKind kind;
        private final LLMClient client;
        private final EmbeddingProvider embeddings;
        private Fallback fallback = Fallback.REFUSE;
        private int concurrency = 4;
        private Duration pollFirst = Duration.ofSeconds(30);
        private Duration pollMax = Duration.ofMinutes(5);
        private Duration deadline;
        private Clock clock = Clock.systemUTC();
        private Sleeper sleeper = Sleeper.SYSTEM;
        private BatchListener listener = BatchListener.NONE;
        private AuditLogger audit;

        private Builder(BatchKind kind, LLMClient client, EmbeddingProvider embeddings) {
            this.kind = kind;
            this.client = client;
            this.embeddings = embeddings;
        }

        /** What to do when a batch cannot go native; {@link Fallback#REFUSE} unless set. */
        public Builder fallback(Fallback fallback) {
            this.fallback = Objects.requireNonNull(fallback, "fallback");
            return this;
        }

        /** How many calls the fallback runs at once: 1 to {@value #MAX_CONCURRENCY}, default 4. */
        public Builder concurrency(int concurrency) {
            if (concurrency < 1 || concurrency > MAX_CONCURRENCY) {
                throw new IllegalArgumentException(
                        "concurrency must be 1 to " + MAX_CONCURRENCY + ", got " + concurrency);
            }
            this.concurrency = concurrency;
            return this;
        }

        /**
         * The first wait between progress checks and the longest; defaults 30 seconds and 5
         * minutes.
         */
        public Builder pollEvery(Duration first, Duration max) {
            Objects.requireNonNull(first, "first");
            Objects.requireNonNull(max, "max");
            if (first.isZero() || first.isNegative()) {
                throw new IllegalArgumentException(
                        "the first poll interval must be positive, got " + first);
            }
            if (max.compareTo(first) < 0) {
                throw new IllegalArgumentException(
                        "the longest poll interval ("
                                + max
                                + ") cannot be shorter than the first ("
                                + first
                                + ")");
            }
            this.pollFirst = first;
            this.pollMax = max;
            return this;
        }

        /**
         * How long {@link #await} waits, counted from submission, before it cancels the batch; the
         * provider's window unless set. For the fallback, how long it waits for the calls.
         */
        public Builder deadline(Duration waitAtMost) {
            Objects.requireNonNull(waitAtMost, "waitAtMost");
            if (waitAtMost.isZero() || waitAtMost.isNegative()) {
                throw new IllegalArgumentException(
                        "the deadline must be positive, got " + waitAtMost);
            }
            this.deadline = waitAtMost;
            return this;
        }

        /** The clock for submission times and deadlines; the system clock unless set. */
        public Builder clock(Clock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        /** How waits are made; {@link Sleeper#SYSTEM} unless set. */
        public Builder sleeper(Sleeper sleeper) {
            this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
            return this;
        }

        /** Hears what the batch does; {@link BatchListener#NONE} unless set. */
        public Builder listener(BatchListener listener) {
            this.listener = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Writes the batch's submit, cancel and end to {@code logger} as conversation events
         * ({@code BATCH_SUBMITTED}, {@code BATCH_CANCELLED}, {@code BATCH_ENDED}) with the
         * provider, the mode, the item count, the provider's batch ids and, at the end, the counts
         * of each kind of result; never an item's text. The session id is the first provider batch
         * id. Nothing is audited unless set.
         */
        public Builder auditLogger(AuditLogger logger) {
            this.audit = Objects.requireNonNull(logger, "logger");
            return this;
        }

        /** The configured {@link Batches}. */
        public Batches build() {
            return new Batches(this);
        }
    }
}
