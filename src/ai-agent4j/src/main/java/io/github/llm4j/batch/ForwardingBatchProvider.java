package io.github.llm4j.batch;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * A batch API that passes every call to another, for a client wrapper that keeps its guarantee for
 * batches: it overrides only the calls its guarantee touches (a budget's {@link #prepare} and
 * {@link #results}, masking's {@link #submit}), and every other call reaches the wrapped API
 * unchanged, including its own checks, sizes and preparation.
 */
public abstract class ForwardingBatchProvider implements BatchProvider {

    private final BatchProvider delegate;

    /** Forwards to {@code delegate}. */
    protected ForwardingBatchProvider(BatchProvider delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    /** The wrapped batch API. */
    protected final BatchProvider delegate() {
        return delegate;
    }

    @Override
    public String providerName() {
        return delegate.providerName();
    }

    @Override
    public BatchCapability capability(BatchKind kind, String model) {
        return delegate.capability(kind, model);
    }

    @Override
    public void check(BatchItem item) {
        delegate.check(item);
    }

    @Override
    public Prepared prepare(BatchKind kind, List<BatchItem> items) {
        return delegate.prepare(kind, items);
    }

    @Override
    public long sizeOf(BatchItem item) {
        return delegate.sizeOf(item);
    }

    @Override
    public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
        return delegate.submit(kind, model, part, tag);
    }

    @Override
    public BatchProgress progress(String providerId) {
        return delegate.progress(providerId);
    }

    @Override
    public Stream<BatchResult> results(String providerId) {
        return delegate.results(providerId);
    }

    @Override
    public void cancel(String providerId) {
        delegate.cancel(providerId);
    }

    @Override
    public Lookup find(String tag) {
        return delegate.find(tag);
    }
}
