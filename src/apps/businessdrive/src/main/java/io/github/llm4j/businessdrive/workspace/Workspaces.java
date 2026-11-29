package io.github.llm4j.businessdrive.workspace;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The workspaces BusinessDrive serves, read once from {@code <dir>/*.json}, one file per workspace,
 * named after its id. A file that does not parse, or breaks a rule, stops the start-up with its
 * name: a half-read configuration never runs.
 */
public final class Workspaces {

    private static final ObjectMapper JSON =
            JsonMapper.builder()
                    .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .build();

    private final Map<String, Workspace> byId;

    /** Holds {@code workspaces}; their ids must be unique. */
    public Workspaces(Collection<Workspace> workspaces) {
        Map<String, Workspace> map = new LinkedHashMap<>();
        for (Workspace w : workspaces) {
            if (map.put(w.id(), w) != null) throw new IllegalArgumentException("two workspaces have the id " + w.id());
        }
        this.byId = Map.copyOf(map);
    }

    /** Reads every {@code *.json} in {@code dir}. */
    public static Workspaces load(Path dir) {
        if (!Files.isDirectory(dir)) throw new IllegalArgumentException("there is no workspace folder at " + dir);
        try (Stream<Path> files = Files.list(dir)) {
            List<Workspace> all = files.filter(p -> p.toString().endsWith(".json")).sorted().map(Workspaces::read).toList();
            if (all.isEmpty()) throw new IllegalArgumentException("the folder " + dir + " holds no workspace (*.json)");
            return new Workspaces(all);
        } catch (IOException e) {
            throw new UncheckedIOException("the workspace folder " + dir + " could not be listed", e);
        }
    }

    /** Reads one workspace file; its name must be its id. */
    public static Workspace read(Path file) {
        Workspace w;
        try {
            w = JSON.readValue(file.toFile(), Workspace.class);
        } catch (IOException e) {
            throw new IllegalArgumentException("the workspace file " + file.getFileName() + " could not be read: " + (e instanceof com.fasterxml.jackson.core.JsonProcessingException j ? j.getOriginalMessage() : e.getMessage()), e);
        }
        String expected = file.getFileName().toString().replaceFirst("\\.json$", "");
        if (!w.id().equals(expected))
            throw new IllegalArgumentException("the workspace file " + file.getFileName() + " holds the id " + w.id() + "; name the file " + w.id() + ".json");
        return w;
    }

    /** The workspace {@code id}. */
    public Optional<Workspace> find(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    /**
     * The workspace {@code id}.
     *
     * @throws IllegalArgumentException when there is none: a run for an unknown workspace does nothing
     */
    public Workspace require(String id) {
        return find(id).orElseThrow(() -> new IllegalArgumentException("there is no workspace '" + id + "'"));
    }

    /** Every workspace, in id order. */
    public List<Workspace> all() {
        return byId.values().stream().sorted(java.util.Comparator.comparing(Workspace::id)).toList();
    }
}
