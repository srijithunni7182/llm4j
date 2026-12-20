package io.github.llm4j.budget;

import io.github.llm4j.LLMClient;
import io.github.llm4j.context.ContextWindow;
import io.github.llm4j.context.ContextWindows;
import io.github.llm4j.grounding.SearchUsage;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.provider.Providers;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Spliterators;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Meters every call of the wrapped client against a {@link BudgetSet}:
 *
 * <ol>
 *   <li><b>Preflight.</b> Estimate the call and reserve it from every applicable budget, or refuse
 *       with {@link BudgetExceeded} <em>without calling the model</em>.
 *   <li><b>Cap.</b> Lower the request's {@code maxTokens} to what the budgets can still afford, so
 *       the answer itself can't break them.
 *   <li><b>Settle.</b> Replace the reservation with the provider's reported usage — or an estimate,
 *       marked as such, when the provider reports none.
 * </ol>
 *
 * The budgets are read from a supplier on every call, so the caller can change which budgets apply
 * (run, agent, step…) without rebuilding clients.
 *
 * <p>A provider batch through this client is metered the same way, per item (see {@link
 * #batchProvider()}).
 *
 * <p>Responses carry {@value #ESTIMATED} (true when usage was estimated) and {@value #COST} (when a
 * price is known) in their metadata.
 */
public final class BudgetedLLMClient implements LLMClient {

    private static final org.slf4j.Logger logger =
            org.slf4j.LoggerFactory.getLogger(BudgetedLLMClient.class);

    public static final String ESTIMATED = "llm4j.usage.estimated";
    public static final String COST = "llm4j.cost";

    /** Told about every settled call — for spend reports. */
    @FunctionalInterface
    public interface ChargeListener {
        void onCharge(String model, Charge charge);
    }

    private final LLMClient delegate;
    private final Supplier<BudgetSet> budgets;
    private final TokenEstimator estimator;
    private final PriceTable prices;
    private final String model;
    private final Integer perCallCap;
    private final ContextWindows windows;
    private final List<ChargeListener> chargeListeners = new CopyOnWriteArrayList<>();

    private BudgetedLLMClient(Builder b) {
        this.delegate = Objects.requireNonNull(b.delegate, "delegate");
        this.budgets = b.budgets != null ? b.budgets : BudgetSet::of;
        this.estimator = b.estimator != null ? b.estimator : CharsPerTokenEstimator.INSTANCE;
        this.prices = b.prices;
        this.model = b.model;
        this.perCallCap = b.perCallCap;
        this.windows = b.windows != null ? b.windows : ContextWindows.defaults();
    }

    public static Builder builder(LLMClient delegate) {
        return new Builder(delegate);
    }

    public LLMClient delegate() {
        return delegate;
    }

    public void addChargeListener(ChargeListener listener) {
        chargeListeners.add(listener);
    }

    @Override
    public LLMResponse chat(LLMRequest request) {
        Call call = begin(request);
        LLMResponse response;
        try {
            response = delegate.chat(call.request);
        } catch (RuntimeException e) {
            call.failed(e);
            throw e;
        }
        return call.settle(response, response.getContent());
    }

    @Override
    public Stream<LLMResponse> chatStream(LLMRequest request) {
        Call call = begin(request);
        Stream<LLMResponse> source;
        try {
            source = delegate.chatStream(call.request);
        } catch (RuntimeException e) {
            call.failed(e);
            throw e;
        }
        Iterator<LLMResponse> it = source.iterator();
        StringBuilder text = new StringBuilder();
        LLMResponse[] last = new LLMResponse[1];
        Iterator<LLMResponse> metered =
                new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        boolean more;
                        try {
                            more = it.hasNext();
                        } catch (RuntimeException e) {
                            call.failed(e);
                            throw e;
                        }
                        if (!more) call.settle(last[0], text.toString());
                        return more;
                    }

                    @Override
                    public LLMResponse next() {
                        LLMResponse chunk = it.next();
                        if (chunk.getContent() != null) text.append(chunk.getContent());
                        last[0] = chunk;
                        return chunk;
                    }
                };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(metered, 0), false)
                .onClose(
                        () -> {
                            call.settle(last[0], text.toString());
                            source.close();
                        });
    }

    // ── one call ─────────────────────────────────────────────────────────────────────────────

    private Call begin(LLMRequest request) {
        return begin(request, false);
    }

    /** Reserves one call, or one batch item at the model's batch price when {@code batched}. */
    private Call begin(LLMRequest request, boolean batched) {
        BudgetSet set = budgets.get();
        if (set == null) set = BudgetSet.of();
        String modelId = request.getModel() != null ? request.getModel() : model;
        PriceTable.Price price = priceOf(modelId, batched);
        if (set.hasCostLimit()) {
            if (prices == null) {
                throw new IllegalStateException(
                        "A cost budget needs a price table (per-million input/output prices "
                                + "per model); supply one, or budget in tokens instead.");
            }
            if (price == null) {
                throw new IllegalStateException(
                        "A cost budget is set but model '"
                                + modelId
                                + "' has no entry in the price table.");
            }
        }
        long prompt = estimator.prompt(request);
        Long wanted = min(request.getMaxTokens(), perCallCap);
        long searchCap =
                request.getGrounding() == null
                        ? 0
                        : Math.max(
                                1,
                                request.getGrounding().maxSearches() == null
                                        ? 1
                                        : request.getGrounding().maxSearches());
        BudgetSet.Lease lease =
                set.reserve(prompt, wanted, modelMaximum(modelId), price, searchCap);
        LLMRequest sent = request;
        if (lease.output() != null) {
            int cap = (int) Math.min(Integer.MAX_VALUE, lease.output());
            if (request.getMaxTokens() == null || request.getMaxTokens() != cap)
                sent = withMaxTokens(request, cap);
        }
        return new Call(sent, lease, prompt, price, modelId, searchCap);
    }

    /** The model's price; for a batch item its batch price, else the standard one (too high). */
    private PriceTable.Price priceOf(String modelId, boolean batched) {
        if (prices == null) return null;
        java.util.Optional<PriceTable.Price> batchPrice =
                batched ? prices.batchPrice(modelId) : java.util.Optional.empty();
        return batchPrice.or(() -> prices.price(modelId)).orElse(null);
    }

    /** The most the model can write, when the catalogue knows it; null otherwise. */
    private Long modelMaximum(String modelId) {
        if (modelId == null) return null;
        return windows.window(modelId)
                .map(ContextWindow::reservedForOutput)
                .filter(reserve -> reserve > 0)
                .map(Integer::longValue)
                .orElse(null);
    }

    private final class Call {
        final LLMRequest request;
        final BudgetSet.Lease lease;
        final long prompt;
        final PriceTable.Price price;
        final String modelId;
        final long searchCap;
        private boolean settled;

        Call(
                LLMRequest request,
                BudgetSet.Lease lease,
                long prompt,
                PriceTable.Price price,
                String modelId,
                long searchCap) {
            this.request = request;
            this.lease = lease;
            this.prompt = prompt;
            this.price = price;
            this.modelId = modelId;
            this.searchCap = searchCap;
        }

        /**
         * A sent request that failed: providers may bill it, so charge its prompt and one call,
         * estimated. A rate-limit refusal (429) is not billed: it counts as a call only.
         */
        void failed(RuntimeException e) {
            if (e instanceof io.github.llm4j.exception.RateLimitException) {
                charge(new Charge(0, 0, 1, BigDecimal.ZERO, false));
                return;
            }
            failed();
        }

        /** A request the provider refused after it was sent: its prompt and one call, estimated. */
        void failed() {
            charge(new Charge(prompt, 0, 1, cost(prompt, 0), true));
        }

        /** A reservation for a call that never happened (a batch item never answered). */
        synchronized void release() {
            if (settled) return;
            settled = true;
            lease.release();
        }

        LLMResponse settle(LLMResponse response, String content) {
            LLMResponse.TokenUsage usage = response == null ? null : response.getTokenUsage();
            boolean estimated = usage == null;
            long p = estimated ? prompt : usage.getPromptTokens();
            long c =
                    estimated
                            ? estimator.completion(content + toolCallText(response))
                            : usage.getCompletionTokens();
            SearchUsage found = response == null ? null : response.getSearches();
            boolean searchesEstimated = searchCap > 0 && found != null && !found.countKnown();
            long searches = found == null ? 0 : searchesEstimated ? searchCap : found.count();
            BigDecimal money =
                    cost(
                                    p,
                                    c,
                                    cacheTokens(response, Providers.CACHED_TOKENS),
                                    cacheTokens(response, Providers.CACHE_WRITE_TOKENS))
                            .add(searchCost(found, searches));
            charge(new Charge(p, c, 1, money, estimated || searchesEstimated, searches));
            if (response == null || (!estimated && price == null && found == null)) return response;
            Map<String, Object> meta =
                    new HashMap<>(
                            response.getMetadata() == null ? Map.of() : response.getMetadata());
            if (estimated || searchesEstimated) meta.put(ESTIMATED, true);
            if (price != null) meta.put(COST, money);
            LLMResponse.Builder out = response.toBuilder().metadata(meta);
            if (estimated)
                out.tokenUsage(new LLMResponse.TokenUsage((int) p, (int) c, (int) (p + c)));
            return out.build();
        }

        private synchronized void charge(Charge charge) {
            if (settled) return;
            settled = true;
            lease.settle(charge);
            for (ChargeListener l : chargeListeners) {
                try {
                    l.onCharge(modelId, charge);
                } catch (RuntimeException ignored) {
                    // reporting must never break a call
                }
            }
        }

        /** What the vendor says the searches cost, else the price table's rate. */
        private BigDecimal searchCost(SearchUsage found, long searches) {
            if (searches == 0) return BigDecimal.ZERO;
            if (found != null && found.estimatedCostUsd() != null)
                return BigDecimal.valueOf(found.estimatedCostUsd());
            return price == null ? BigDecimal.ZERO : price.searchCost(searches);
        }

        private BigDecimal cost(long p, long c) {
            return cost(p, c, 0, 0);
        }

        private BigDecimal cost(long p, long c, long cachedRead, long cacheWrite) {
            return price == null ? BigDecimal.ZERO : price.cost(p, c, cachedRead, cacheWrite);
        }

        /** The prompt tokens a provider says went through its cache, 0 when it did not say. */
        private long cacheTokens(LLMResponse response, String key) {
            if (response == null || response.getMetadata() == null) return 0;
            return response.getMetadata().get(key) instanceof Number n ? n.longValue() : 0;
        }
    }

    // ── batches ──────────────────────────────────────────────────────────────────────────────

    /**
     * The wrapped client's batch API, metered as calls are (R9). Before the first part of a batch
     * is sent, every chat item is estimated and reserved from every applicable budget at the
     * model's batch price ({@link PriceTable#batchPrice}, else the standard price, which is too
     * high, never too low), and its answer capped as a call's would be; if one does not fit, the
     * reservations already taken are given back and the whole batch is refused with {@link
     * BudgetExceeded}, so no part is sent. When the results are read, each answered item is charged
     * its reported usage (and carries {@value #COST}); a failed item is charged as a failed call;
     * an expired, cancelled or missing item gives its reservation back and costs nothing.
     *
     * <p>Results read again are not charged again. A batch read by a client that did not submit it
     * (after a restart) has no reservation to settle, so its answers are charged as spend that was
     * never reserved ({@link BudgetSet#charge}), never refused. Embedding batches are not metered.
     */
    @Override
    public java.util.Optional<io.github.llm4j.batch.BatchProvider> batchProvider() {
        return delegate.batchProvider().map(BudgetedBatchProvider::new);
    }

    /** One reserved batch item: its reservation, and the item as it is sent (answer capped). */
    private record HeldItem(Call call, io.github.llm4j.batch.BatchItem sent) {}

    private final class BudgetedBatchProvider
            extends io.github.llm4j.batch.ForwardingBatchProvider {
        private final Map<io.github.llm4j.batch.BatchItem, HeldItem> prepared =
                java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
        private final Map<String, Map<String, Call>> submitted =
                new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.Set<String> charged =
                java.util.concurrent.ConcurrentHashMap.newKeySet();

        BudgetedBatchProvider(io.github.llm4j.batch.BatchProvider inner) {
            super(inner);
        }

        @Override
        public Prepared prepare(
                io.github.llm4j.batch.BatchKind kind, List<io.github.llm4j.batch.BatchItem> items) {
            List<HeldItem> held = reserveAll(items);
            Prepared below;
            try {
                below = delegate().prepare(kind, held.stream().map(HeldItem::sent).toList());
            } catch (RuntimeException refused) {
                giveBack(items, held);
                throw refused;
            }
            for (int i = 0; i < items.size(); i++) prepared.put(items.get(i), held.get(i));
            return () -> {
                giveBack(items, held);
                below.abandon();
            };
        }

        /** Reserves every item, or none: a refusal gives back what was already taken. */
        private List<HeldItem> reserveAll(List<io.github.llm4j.batch.BatchItem> items) {
            List<HeldItem> held = new java.util.ArrayList<>();
            try {
                for (io.github.llm4j.batch.BatchItem item : items) held.add(hold(item));
            } catch (RuntimeException refused) {
                held.forEach(h -> h.call().release());
                throw refused;
            }
            return held;
        }

        private HeldItem hold(io.github.llm4j.batch.BatchItem item) {
            if (!(item instanceof io.github.llm4j.batch.ChatItem chat))
                return new HeldItem(null, item);
            Call call = begin(chat.request(), true);
            return new HeldItem(call, new io.github.llm4j.batch.ChatItem(chat.id(), call.request));
        }

        private void giveBack(List<io.github.llm4j.batch.BatchItem> items, List<HeldItem> held) {
            items.forEach(prepared::remove);
            for (HeldItem h : held) if (h.call() != null) h.call().release();
        }

        @Override
        public String submit(
                io.github.llm4j.batch.BatchKind kind,
                String model,
                List<io.github.llm4j.batch.BatchItem> part,
                String tag) {
            List<HeldItem> held = new java.util.ArrayList<>();
            List<io.github.llm4j.batch.BatchItem> unprepared = new java.util.ArrayList<>();
            for (io.github.llm4j.batch.BatchItem item : part) {
                HeldItem h = prepared.remove(item);
                if (h == null) unprepared.add(item);
                held.add(h);
            }
            // a caller that did not prepare the batch: reserve this part now, all or nothing
            if (!unprepared.isEmpty()) {
                java.util.Iterator<HeldItem> fresh = reserveAll(unprepared).iterator();
                for (int i = 0; i < held.size(); i++)
                    if (held.get(i) == null) held.set(i, fresh.next());
            }
            String id;
            try {
                id =
                        delegate()
                                .submit(
                                        kind,
                                        model,
                                        held.stream().map(HeldItem::sent).toList(),
                                        tag);
            } catch (RuntimeException refused) {
                for (HeldItem h : held) if (h.call() != null) h.call().release();
                throw refused;
            }
            Map<String, Call> calls = new java.util.concurrent.ConcurrentHashMap<>();
            for (HeldItem h : held) if (h.call() != null) calls.put(h.sent().id(), h.call());
            submitted.put(id, calls);
            return id;
        }

        /**
         * A cancelled batch gives its reservations back at once: its results may never be read (the
         * batch was given up on), and a batch read later is charged for what it answered, as after
         * a restart.
         */
        @Override
        public void cancel(String providerId) {
            delegate().cancel(providerId);
            Map<String, Call> calls = submitted.remove(providerId);
            if (calls != null) calls.values().forEach(Call::release);
        }

        @Override
        public Stream<io.github.llm4j.batch.BatchResult> results(String providerId) {
            List<io.github.llm4j.batch.BatchResult> results;
            try (Stream<io.github.llm4j.batch.BatchResult> read = delegate().results(providerId)) {
                results = read.toList();
            }
            if (!charged.add(providerId)) return results.stream();
            Map<String, Call> calls = submitted.remove(providerId);
            List<io.github.llm4j.batch.BatchResult> out =
                    calls == null ? chargeUnreserved(results) : settle(calls, results);
            return out.stream();
        }

        private List<io.github.llm4j.batch.BatchResult> settle(
                Map<String, Call> calls, List<io.github.llm4j.batch.BatchResult> results) {
            List<io.github.llm4j.batch.BatchResult> out = new java.util.ArrayList<>();
            for (io.github.llm4j.batch.BatchResult result : results) {
                Call call = calls.remove(result.id());
                if (call == null) {
                    out.add(result); // an id this batch never sent: Batches refuses it
                } else if (result instanceof io.github.llm4j.batch.BatchResult.Succeeded ok) {
                    LLMResponse settled = call.settle(ok.response(), ok.response().getContent());
                    out.add(new io.github.llm4j.batch.BatchResult.Succeeded(ok.id(), settled));
                } else if (result instanceof io.github.llm4j.batch.BatchResult.Failed) {
                    call.failed();
                    out.add(result);
                } else {
                    call.release();
                    out.add(result);
                }
            }
            calls.values().forEach(Call::release); // never answered
            return out;
        }

        /** Answers of a batch this client did not submit: charged, never refused. */
        private List<io.github.llm4j.batch.BatchResult> chargeUnreserved(
                List<io.github.llm4j.batch.BatchResult> results) {
            BudgetSet set = budgets.get();
            if (set == null) set = BudgetSet.of();
            for (io.github.llm4j.batch.BatchResult result : results) {
                if (result instanceof io.github.llm4j.batch.BatchResult.Succeeded ok) {
                    chargeAnswer(set, ok.response());
                } else if (result instanceof io.github.llm4j.batch.BatchResult.Failed) {
                    notifyCharge(set, model, new Charge(0, 0, 1, BigDecimal.ZERO, true));
                }
            }
            return results;
        }

        private void chargeAnswer(BudgetSet set, LLMResponse response) {
            String modelId = response.getModel() != null ? response.getModel() : model;
            PriceTable.Price price = priceOf(modelId, true);
            LLMResponse.TokenUsage usage = response.getTokenUsage();
            boolean estimated = usage == null;
            long p = estimated ? 0 : usage.getPromptTokens();
            long c =
                    estimated
                            ? estimator.completion(
                                    response.getContent() == null ? "" : response.getContent())
                            : usage.getCompletionTokens();
            BigDecimal money = price == null ? BigDecimal.ZERO : price.cost(p, c);
            notifyCharge(set, modelId, new Charge(p, c, 1, money, estimated));
        }

        private void notifyCharge(BudgetSet set, String modelId, Charge charge) {
            set.charge(charge);
            for (ChargeListener l : chargeListeners) {
                try {
                    l.onCharge(modelId, charge);
                } catch (RuntimeException failed) {
                    // reporting must never break reading results
                    logger.warn("a charge listener failed: {}", failed.toString());
                }
            }
        }
    }

    private static Long min(Integer a, Integer b) {
        if (a == null) return b == null ? null : (long) b;
        if (b == null) return (long) a;
        return (long) Math.min(a, b);
    }

    private static String toolCallText(LLMResponse response) {
        if (response == null || !response.hasToolCalls()) return "";
        StringBuilder sb = new StringBuilder();
        for (io.github.llm4j.model.ToolCall c : response.getToolCalls())
            sb.append(c.name()).append(c.arguments());
        return sb.toString();
    }

    static LLMRequest withMaxTokens(LLMRequest r, int maxTokens) {
        return r.toBuilder().maxTokens(maxTokens).build();
    }

    @Override
    public io.github.llm4j.model.StructuredOutput structuredOutput(String model) {
        return delegate.structuredOutput(model);
    }

    @Override
    public io.github.llm4j.model.MediaCapabilities mediaCapabilities(String model) {
        return delegate.mediaCapabilities(model);
    }

    @Override
    public boolean supportsToolCalling() {
        return delegate.supportsToolCalling();
    }

    public static final class Builder {
        private final LLMClient delegate;
        private Supplier<BudgetSet> budgets;
        private TokenEstimator estimator;
        private PriceTable prices;
        private String model;
        private Integer perCallCap;
        private ContextWindows windows;

        private Builder(LLMClient delegate) {
            this.delegate = delegate;
        }

        /** The budgets that apply, read on every call. */
        public Builder budgets(Supplier<BudgetSet> budgets) {
            this.budgets = budgets;
            return this;
        }

        public Builder budget(Budget budget) {
            BudgetSet set = BudgetSet.of(budget);
            this.budgets = () -> set;
            return this;
        }

        public Builder estimator(TokenEstimator estimator) {
            this.estimator = estimator;
            return this;
        }

        public Builder prices(PriceTable prices) {
            this.prices = prices;
            return this;
        }

        /** The model id used for pricing when requests don't name one. */
        public Builder model(String model) {
            this.model = model;
            return this;
        }

        /**
         * The models whose maximum output is known, used as the answer limit when a request names
         * none. Default: {@link ContextWindows#defaults()}.
         */
        public Builder contextWindows(ContextWindows windows) {
            this.windows = windows;
            return this;
        }

        /** Caps every answer's output tokens. */
        public Builder perCallCap(Integer maxTokens) {
            if (maxTokens != null && maxTokens <= 0)
                throw new IllegalArgumentException("perCallCap must be positive");
            this.perCallCap = maxTokens;
            return this;
        }

        public BudgetedLLMClient build() {
            return new BudgetedLLMClient(this);
        }
    }
}
