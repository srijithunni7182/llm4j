package io.github.llm4j.batch;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.exception.LLMException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Where a batch that must never be paid for twice is journaled (R13): before it is submitted, an
 * intent (a tag, a key for the work and the item ids); once the provider accepts it, the handle's
 * token. {@link Batches#submitOnce} reads it back after a crash and resumes the batch instead of
 * submitting it again. It holds no request text and no key.
 */
public interface BatchCheckpoint {

    /** The recorded batch, if any. */
    Optional<Entry> load();

    /** Records the entry, replacing any other, atomically. */
    void save(Entry entry);

    /** Forgets the recorded batch; done once its results are safely used. */
    void clear();

    /**
     * One recorded batch.
     *
     * @param tag the random label the batch was submitted with
     * @param key what the batch is for (a dataset version and a script hash, say); a record with
     *     another key is never resumed for this work
     * @param itemIds the items' ids, in order
     * @param token the handle's token once the provider accepted the batch, or null while only the
     *     intent is recorded
     */
    record Entry(String tag, String key, List<String> itemIds, String token) {

        private static final Pattern TAG = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

        /** Checks the parts and copies the ids. */
        public Entry {
            Objects.requireNonNull(tag, "tag");
            if (!TAG.matcher(tag).matches())
                throw new IllegalArgumentException(
                        "a batch tag is 1 to 64 letters, digits, '_' or '-'");
            Objects.requireNonNull(key, "key");
            itemIds = List.copyOf(itemIds);
            if (itemIds.isEmpty())
                throw new IllegalArgumentException("a batch entry needs its item ids");
        }

        /** Whether the provider accepted the batch and its token was saved. */
        public boolean submitted() {
            return token != null;
        }

        /** This entry with the handle's token. */
        public Entry withToken(String handleToken) {
            return new Entry(tag, key, itemIds, Objects.requireNonNull(handleToken, "token"));
        }
    }

    /**
     * A checkpoint kept in one JSON file, written to a temporary file and renamed into place, so a
     * crash leaves either the old record or the new one.
     */
    static BatchCheckpoint file(Path file) {
        return new FileCheckpoint(file);
    }

    /** {@link BatchCheckpoint#file}. */
    final class FileCheckpoint implements BatchCheckpoint {
        private static final ObjectMapper JSON = new ObjectMapper();
        private final Path file;

        private FileCheckpoint(Path file) {
            this.file = Objects.requireNonNull(file, "file").toAbsolutePath().normalize();
        }

        @Override
        public Optional<Entry> load() {
            if (!Files.exists(file)) return Optional.empty();
            try {
                return Optional.of(JSON.readValue(file.toFile(), Entry.class));
            } catch (IOException | RuntimeException e) {
                throw new LLMException(
                        "the batch checkpoint "
                                + file
                                + " cannot be read; a batch may be running at the provider. Check its console, then delete"
                                + " the file to start again",
                        e);
            }
        }

        @Override
        public void save(Entry entry) {
            Objects.requireNonNull(entry, "entry");
            try {
                Path dir = file.getParent();
                if (dir != null) Files.createDirectories(dir);
                Path temp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
                Files.write(temp, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(entry));
                try {
                    Files.move(
                            temp,
                            file,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                throw new LLMException(
                        "could not write the batch checkpoint " + file + ": " + e.getMessage(), e);
            }
        }

        @Override
        public void clear() {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                throw new LLMException(
                        "could not delete the batch checkpoint " + file + ": " + e.getMessage(), e);
            }
        }

        @Override
        public String toString() {
            return "BatchCheckpoint[" + file + "]";
        }
    }
}
