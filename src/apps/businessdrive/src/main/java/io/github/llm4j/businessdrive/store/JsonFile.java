package io.github.llm4j.businessdrive.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * One JSON document on disk, or in memory when no file is given, read and replaced whole. A write
 * goes to a temporary file that is then moved over the old one, so a crash leaves either the old
 * document or the new one, never half of one. Callers serialise access to it.
 *
 * @param <T> the document's type: a record or a class Jackson can read and write
 */
final class JsonFile<T> {

    static final ObjectMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private final Path file;
    private final Class<T> type;
    private T inMemory;

    /** A document kept at {@code file}, or in memory only when {@code file} is null. */
    JsonFile(Path file, Class<T> type, Supplier<T> empty) {
        this.file = file;
        this.type = Objects.requireNonNull(type, "type");
        this.inMemory = file != null && Files.exists(file) ? read(file, type) : empty.get();
    }

    T get() {
        return inMemory;
    }

    /** Replaces the document with what {@code change} makes of it, and returns the new one. */
    T update(UnaryOperator<T> change) {
        T next = Objects.requireNonNull(change.apply(inMemory), "a change returned nothing");
        if (file != null) write(next);
        inMemory = next;
        return next;
    }

    private void write(T value) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            JSON.writeValue(temp.toFile(), value);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("could not save " + file + "; nothing was changed", e);
        }
    }

    private static <T> T read(Path file, Class<T> type) {
        try {
            return JSON.readValue(file.toFile(), type);
        } catch (IOException e) {
            throw new UncheckedIOException("could not read " + file + ": fix or move it, then start again", e);
        }
    }
}
