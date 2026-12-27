package io.github.llm4j.loom.notebook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.loom.ast.AgentDef;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The notes one agent keeps across runs: a file the agent reads on every call, and every version it
 * has had. A new version is written in full beside the file ({@code <file>.history/v0001.md}, …)
 * and listed in that folder's {@code log.jsonl}, so any version can be read again or brought back.
 *
 * <p>Bringing a version back changes the notes, not the world: whatever the agent did under a later
 * version has already happened. A rollback is itself a new version, and a new agent to earned
 * autonomy like any other.
 */
public final class Notebook {

    /** Why a version was written. */
    public enum Kind {
        /** The agent rewrote its notes after a run. */
        REFLECTION,
        /** A person edited the notes. */
        EDIT,
        /** An earlier version was brought back. */
        ROLLBACK;

        String word() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        static Kind of(String word) {
            return valueOf(word.toUpperCase(java.util.Locale.ROOT));
        }
    }

    /**
     * One version of the notes.
     *
     * @param number counted from 1
     * @param at when it was written
     * @param kind why it was written
     * @param note a line on what happened (the rollback's source, the person who edited)
     * @param chars the length of the notes
     */
    public record Version(int number, Instant at, Kind kind, String note, int chars) {
        public Version {
            Objects.requireNonNull(at, "at");
            Objects.requireNonNull(kind, "kind");
            note = note == null ? "" : note;
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LOG = "log.jsonl";

    private final String agent;
    private final Path file;
    private final Path history;

    private Notebook(String agent, Path file) {
        this.agent = agent;
        this.file = file;
        this.history = file.resolveSibling(file.getFileName() + ".history");
    }

    /**
     * The notebook of {@code agent}, its file resolved against {@code root}.
     *
     * @throws IllegalArgumentException when the agent keeps no notebook, or its file would fall
     *     outside {@code root}
     */
    public static Notebook of(Path root, AgentDef agent) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(agent, "agent");
        if (agent.getNotebook() == null || agent.getNotebook().getFile() == null)
            throw new IllegalArgumentException(
                    "agent " + agent.getName() + " keeps no notebook (no notebook { file: … })");
        Path file = io.github.llm4j.tools.SafePaths.inside(root, agent.getNotebook().getFile());
        return new Notebook(agent.getName(), file);
    }

    /** The agent this notebook belongs to. */
    public String agent() {
        return agent;
    }

    /** Where the notes are kept. */
    public Path file() {
        return file;
    }

    /** The notes as they stand; empty when none have been written. */
    public String text() {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            throw new UncheckedIOException("the notebook " + file + " could not be read", e);
        }
    }

    /** Every version, oldest first. */
    public List<Version> history() {
        Path log = history.resolve(LOG);
        if (!Files.exists(log)) return List.of();
        List<Version> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                Map<?, ?> m = JSON.readValue(line, Map.class);
                out.add(
                        new Version(
                                ((Number) m.get("version")).intValue(),
                                Instant.parse(String.valueOf(m.get("at"))),
                                Kind.of(String.valueOf(m.get("kind"))),
                                m.get("note") == null ? "" : String.valueOf(m.get("note")),
                                ((Number) m.get("chars")).intValue()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("the notebook history " + log + " could not be read", e);
        }
        return List.copyOf(out);
    }

    /** The newest version, or empty when the notes were never written. */
    public Optional<Version> latest() {
        List<Version> all = history();
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(all.size() - 1));
    }

    /** When the agent last rewrote its notes, or empty when it never has. */
    public Optional<Instant> lastReflection() {
        List<Version> all = history();
        for (int i = all.size() - 1; i >= 0; i--)
            if (all.get(i).kind() == Kind.REFLECTION) return Optional.of(all.get(i).at());
        return Optional.empty();
    }

    /** The notes as version {@code number} had them, or empty when there is no such version. */
    public Optional<String> textOf(int number) {
        Path v = history.resolve(versionFile(number));
        try {
            return Files.exists(v)
                    ? Optional.of(Files.readString(v, StandardCharsets.UTF_8))
                    : Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("the notebook version " + v + " could not be read", e);
        }
    }

    /**
     * Writes the notes as a new version; empty when they are the same as now, so nothing changes.
     */
    public synchronized Optional<Version> write(String text, Kind kind, String note, Instant at) {
        Objects.requireNonNull(text, "text");
        if (text.equals(text())) return Optional.empty();
        int number = latest().map(Version::number).orElse(0) + 1;
        Version version = new Version(number, at, kind, note, text.length());
        try {
            Files.createDirectories(history);
            atomically(history.resolve(versionFile(number)), text);
            atomically(file, text);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("version", number);
            line.put("at", at.toString());
            line.put("kind", kind.word());
            line.put("note", version.note());
            line.put("chars", text.length());
            Files.writeString(
                    history.resolve(LOG),
                    JSON.writeValueAsString(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("a version line could not be written as JSON", e);
        } catch (IOException e) {
            throw new UncheckedIOException("the notebook " + file + " could not be written", e);
        }
        return Optional.of(version);
    }

    /**
     * Brings version {@code number} back, as a new version. What the agent did under the versions
     * after it is not undone.
     *
     * @throws IllegalArgumentException when there is no such version
     */
    public Optional<Version> rollback(int number, String by, Instant at) {
        String text =
                textOf(number)
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "the notebook of "
                                                        + agent
                                                        + " has no version "
                                                        + number
                                                        + " (it has "
                                                        + history().size()
                                                        + ")"));
        return write(text, Kind.ROLLBACK, "back to version " + number + " by " + by, at);
    }

    /**
     * The lines that differ between two versions of the notes, each marked {@code - } (gone) or
     * {@code + } (new), in the order they read.
     */
    public static List<String> diff(String before, String after) {
        String[] a = lines(before);
        String[] b = lines(after);
        int[][] common = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--)
            for (int j = b.length - 1; j >= 0; j--)
                common[i][j] =
                        a[i].equals(b[j])
                                ? common[i + 1][j + 1] + 1
                                : Math.max(common[i + 1][j], common[i][j + 1]);
        List<String> out = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < a.length || j < b.length) {
            if (i < a.length && j < b.length && a[i].equals(b[j])) {
                i++;
                j++;
            } else if (j < b.length && (i == a.length || common[i][j + 1] >= common[i + 1][j])) {
                out.add("+ " + b[j++]);
            } else {
                out.add("- " + a[i++]);
            }
        }
        return List.copyOf(out);
    }

    private static String[] lines(String text) {
        return text == null || text.isEmpty() ? new String[0] : text.split("\\r?\\n", -1);
    }

    private static String versionFile(int number) {
        return String.format(java.util.Locale.ROOT, "v%04d.md", number);
    }

    private static void atomically(Path target, String text) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path tmp = Files.createTempFile(target.toAbsolutePath().getParent(), "notebook", ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Files.move(
                tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
