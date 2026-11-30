package io.github.llm4j.businessdrive.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Every send, decline and refusal, one JSON line each, appended and never rewritten: what went out,
 * where, who decided, which policies passed it and what the platform answered. It holds the exact
 * text (a reviewer must be able to read what was published) and its SHA-256, and never a
 * credential. Thread-safe.
 */
public final class AuditLog {

    /** What happened. */
    public enum Kind { PUBLISHED, DECLINED, NEWSLETTER_SENT, OUTREACH_SENT, REFUSED, NOTICE_SENT, FROZEN, UNFROZEN }

    /**
     * One entry.
     *
     * @param decidedBy {@code person}, {@code on_its_own}, or the name of whoever froze or unfroze
     * @param policies the policies' fingerprint the text passed
     * @param receipt the platform's id or address for what it published, or why it was refused
     */
    public record Entry(String at, String run, Kind kind, String channel, String decidedBy, String feature,
                        String text, String textSha256, String policies, String receipt) {}

    private final Path file;
    private final List<Entry> inMemory = new ArrayList<>();

    /** A log appended to {@code file}, or kept in memory when it is null. */
    public AuditLog(Path file) {
        this.file = file;
    }

    /** The SHA-256 of {@code text}, in hex. */
    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("this Java has no SHA-256", e);
        }
    }

    /** Appends {@code entry}. */
    public synchronized void append(Entry entry) {
        Objects.requireNonNull(entry, "entry");
        inMemory.add(entry);
        if (file == null) return;
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, JsonFile.JSON.writer().without(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT).writeValueAsString(entry) + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("an audit entry could not be written as JSON", e);
        } catch (IOException e) {
            throw new UncheckedIOException("the audit log " + file + " could not be written", e);
        }
    }

    /** Every entry, oldest first: from the file when there is one. */
    public synchronized List<Entry> entries() {
        if (file == null || !Files.exists(file)) return List.copyOf(inMemory);
        try {
            List<Entry> out = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) out.add(JsonFile.JSON.readValue(line, Entry.class));
            }
            return List.copyOf(out);
        } catch (IOException e) {
            throw new UncheckedIOException("the audit log " + file + " could not be read", e);
        }
    }
}
