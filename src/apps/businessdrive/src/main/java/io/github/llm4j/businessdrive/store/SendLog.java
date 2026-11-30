package io.github.llm4j.businessdrive.store;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What has been sent, by a key the sender chooses: a newsletter to one contact, an outreach email to
 * one address, a notice for one period. A sender asks {@link #claim} before it sends, and sends only
 * when the claim is new, so a resumed or repeated step never sends the same thing twice. The claim is
 * written before the send: when a send then fails, that message is reported as possibly not sent,
 * never silently sent again. Thread-safe.
 */
public final class SendLog {

    /** The document on disk: each key and when it was claimed. */
    public record Book(Map<String, String> sent) {
        /** Copies the keys, keeping their order. */
        public Book {
            sent = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sent));
        }
    }

    private final JsonFile<Book> file;

    /** A log kept at {@code file}, or in memory when it is null. */
    public SendLog(Path file) {
        this.file = new JsonFile<>(file, Book.class, () -> new Book(Map.of()));
    }

    /** Claims {@code key} at {@code now}: true when it was new, false when it was already claimed. */
    public synchronized boolean claim(String key, Instant now) {
        Objects.requireNonNull(key, "key");
        if (file.get().sent().containsKey(key)) return false;
        file.update(b -> {
            Map<String, String> sent = new LinkedHashMap<>(b.sent());
            sent.put(key, now.toString());
            return new Book(sent);
        });
        return true;
    }

    /**
     * Gives up a claim, for a send the provider definitely refused (nothing went out), so it may be
     * tried again. Never call it for a send whose outcome is unknown: that claim must stay.
     */
    public synchronized void release(String key) {
        Objects.requireNonNull(key, "key");
        if (!file.get().sent().containsKey(key)) return;
        file.update(b -> {
            Map<String, String> sent = new LinkedHashMap<>(b.sent());
            sent.remove(key);
            return new Book(sent);
        });
    }

    /** When {@code key} was claimed, if it was. */
    public synchronized Optional<Instant> when(String key) {
        return Optional.ofNullable(file.get().sent().get(key)).map(Instant::parse);
    }

    /** The latest claim of a key starting with {@code prefix}, if any. */
    public synchronized Optional<Instant> latest(String prefix) {
        return file.get().sent().entrySet().stream()
                .filter(e -> e.getKey().startsWith(prefix))
                .map(e -> Instant.parse(e.getValue()))
                .max(Instant::compareTo);
    }

    /** How many keys starting with {@code prefix} were claimed since {@code since}. */
    public synchronized long countSince(String prefix, Instant since) {
        return file.get().sent().entrySet().stream()
                .filter(e -> e.getKey().startsWith(prefix))
                .filter(e -> !Instant.parse(e.getValue()).isBefore(since))
                .count();
    }
}
