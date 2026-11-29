package io.github.llm4j.businessdrive.store;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What a person is about to approve: for each run, the draft it last put up for a decision, with
 * the exact text that will go out, where it goes, what it rests on and how it was checked. A run
 * waits on one decision at a time, so its latest draft is the one its open question is about. The
 * book keeps the newest {@link #KEEP}. Thread-safe.
 */
public final class DraftBook {

    /** How many drafts are kept. */
    public static final int KEEP = 300;

    /**
     * One draft.
     *
     * @param kind {@code post}, {@code newsletter} or {@code outreach}
     * @param text the exact text that will be sent (for a newsletter, with the footer every contact gets)
     * @param to who it goes to: the address for outreach, a count for a newsletter, empty for a post
     * @param evidence the quote the feature rests on, as the source states it
     * @param source the address of that source
     * @param checked how the policy check ended ({@code none}: passed as written; {@code rewritten}: passed after a rewrite)
     * @param trust the channel's standing when it was put up ({@code 7 of 10}, {@code always asks})
     */
    public record Draft(String at, String run, String kind, String channel, String title, String text, String to,
                        String feature, String evidence, String source, String link, String policies, String checked,
                        int streak, String trust, String trustNote) {}

    /** The document on disk: by run, newest last. */
    public record Book(Map<String, Draft> drafts) {
        /** Copies them, keeping their order. */
        public Book {
            drafts = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(drafts));
        }
    }

    private final JsonFile<Book> file;

    /** A book kept at {@code file}, or in memory when it is null. */
    public DraftBook(Path file) {
        this.file = new JsonFile<>(file, Book.class, () -> new Book(Map.of()));
    }

    /** Records {@code draft} as its run's current one. */
    public synchronized void put(Draft draft) {
        Objects.requireNonNull(draft, "draft");
        file.update(b -> {
            Map<String, Draft> drafts = new LinkedHashMap<>(b.drafts());
            drafts.remove(draft.run());
            drafts.put(draft.run(), draft);
            while (drafts.size() > KEEP) drafts.remove(drafts.keySet().iterator().next());
            return new Book(drafts);
        });
    }

    /** The draft run {@code run} last put up. */
    public synchronized Optional<Draft> of(String run) {
        return Optional.ofNullable(file.get().drafts().get(run));
    }

    /** Every draft kept, oldest first. */
    public synchronized List<Draft> all() {
        return List.copyOf(file.get().drafts().values());
    }
}
