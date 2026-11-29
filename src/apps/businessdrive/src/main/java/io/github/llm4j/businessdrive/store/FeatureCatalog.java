package io.github.llm4j.businessdrive.store;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The product's features as BusinessDrive knows them, each with the quote and the page that state
 * it, and when it was last announced. A feature is known by its key (its name, lower case, with
 * runs of anything but letters and digits made one dash), so a feature read again under slightly
 * different spacing or capitals is the same feature. Thread-safe.
 */
public final class FeatureCatalog {

    /** One feature, and its announcements (ISO instants, oldest first). */
    public record Feature(String key, String name, String benefit, String evidence, String source, String firstSeen, List<String> announced) {
        /** Copies the announcements. */
        public Feature {
            announced = List.copyOf(announced);
        }

        /** When it was last announced, if ever. */
        public Optional<Instant> lastAnnounced() {
            return announced.isEmpty() ? Optional.empty() : Optional.of(Instant.parse(announced.get(announced.size() - 1)));
        }
    }

    /** The document on disk: the product as last read, and its features by key. */
    public record Book(String product, String oneLiner, String audience, Map<String, Feature> features) {
        /** Copies the features, keeping their order. */
        public Book {
            features = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(features));
        }
    }

    private final JsonFile<Book> file;

    /** A catalog kept at {@code file}, or in memory when it is null. */
    public FeatureCatalog(Path file) {
        this.file = new JsonFile<>(file, Book.class, () -> new Book("", "", "", Map.of()));
    }

    /** The key a feature named {@code name} is known by. */
    public static String keyOf(String name) {
        String key = Objects.requireNonNull(name, "name").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("^-|-$", "");
        if (key.isEmpty()) throw new IllegalArgumentException("a feature needs a name with a letter or a digit in it");
        return key;
    }

    /**
     * Records what the product's sources say now: the product's description, and each feature (a
     * feature already known keeps its announcements; its wording is refreshed).
     */
    public synchronized void merge(String product, String oneLiner, String audience, List<Feature> seen) {
        file.update(book -> {
            Map<String, Feature> features = new LinkedHashMap<>(book.features());
            for (Feature f : seen) {
                Feature old = features.get(f.key());
                features.put(f.key(), old == null ? f : new Feature(f.key(), f.name(), f.benefit(), f.evidence(), f.source(), old.firstSeen(), old.announced()));
            }
            return new Book(product, oneLiner, audience, features);
        });
    }

    /** Records that the feature {@code key} was announced at {@code when}. */
    public synchronized boolean markAnnounced(String key, Instant when) {
        if (!file.get().features().containsKey(key)) return false;
        file.update(book -> {
            Map<String, Feature> features = new LinkedHashMap<>(book.features());
            Feature f = features.get(key);
            List<String> announced = new ArrayList<>(f.announced());
            announced.add(when.toString());
            features.put(key, new Feature(f.key(), f.name(), f.benefit(), f.evidence(), f.source(), f.firstSeen(), announced));
            return new Book(book.product(), book.oneLiner(), book.audience(), features);
        });
        return true;
    }

    /** The catalog as it stands. */
    public synchronized Book book() {
        return file.get();
    }

    /** The feature {@code key}, if known. */
    public synchronized Optional<Feature> find(String key) {
        return Optional.ofNullable(file.get().features().get(key));
    }
}
