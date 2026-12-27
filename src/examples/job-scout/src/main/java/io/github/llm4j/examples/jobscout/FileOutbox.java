package io.github.llm4j.examples.jobscout;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * An outbox that sends nothing: each application is kept in {@code outbox.json}, so you can read exactly what would
 * have gone out, and when. A fresh clone of the repository can never mail anyone.
 */
public final class FileOutbox implements Outbox {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path file;
    private final Clock clock;

    public FileOutbox(Path file, Clock clock) {
        this.file = Objects.requireNonNull(file, "file");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public synchronized Sent send(String key, String to, String subject, String body, String resume) {
        List<Sent> all = new ArrayList<>(sent());
        for (Sent s : all) if (s.key().equals(key)) return s;
        Sent s = new Sent("APP-" + (all.size() + 1), key, clock.instant().toString(), to, subject, body, resume);
        all.add(s);
        write(all);
        return s;
    }

    @Override
    public synchronized List<Sent> sent() {
        if (!Files.exists(file)) return List.of();
        try {
            return JSON.readValue(file.toFile(), new TypeReference<List<Sent>>() {});
        } catch (IOException e) {
            throw new UncheckedIOException("the outbox " + file + " could not be read", e);
        }
    }

    private void write(List<Sent> all) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            JSON.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), all);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("the outbox " + file + " could not be written", e);
        }
    }
}
