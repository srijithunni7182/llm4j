package io.github.llm4j.examples.injectionweather;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A feed to read: our name for it, its HTTPS address and how many of its items to take.
 *
 * @param name a short name, used in the report: letters, digits, {@code .}, {@code -} and {@code _}
 * @param url the feed's address; HTTPS only
 * @param maxItems how many items to take, 1 to {@link #MAX_ITEMS}
 */
public record FeedSource(String name, String url, int maxItems) {

    /** The most items taken from one feed. */
    public static final int MAX_ITEMS = 100;

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,40}");

    /** Holds the invariants; a bad entry names itself. */
    public FeedSource {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(url, "url");
        if (!NAME.matcher(name).matches())
            throw new IllegalArgumentException("a feed name is 1 to 40 letters, digits, '.', '-' or '_', not '" + name + "'");
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null)
            throw new IllegalArgumentException("the feed " + name + " must be an https:// address, not " + url);
        if (maxItems < 1 || maxItems > MAX_ITEMS)
            throw new IllegalArgumentException("the feed " + name + " takes 1 to " + MAX_ITEMS + " items, not " + maxItems);
    }

    /** The host the feed is on: what the fetcher's allow-list is made of. */
    public String host() {
        return URI.create(url).getHost();
    }

    /**
     * Reads a sources file: {@code {"sources": [{"name", "url", "maxItems"}, ...]}}.
     *
     * @throws IllegalArgumentException for a file with no sources, a bad entry or a name used twice
     */
    public static List<FeedSource> read(Path file) {
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(Files.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException("the sources file " + file + " could not be read", e);
        }
        JsonNode list = root == null ? null : root.get("sources");
        if (list == null || !list.isArray() || list.isEmpty())
            throw new IllegalArgumentException(file + ": a non-empty \"sources\" list was expected");
        List<FeedSource> out = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (JsonNode n : list) {
            FeedSource s = new FeedSource(n.path("name").asText(null), n.path("url").asText(null), n.path("maxItems").asInt(20));
            if (!names.add(s.name())) throw new IllegalArgumentException(file + ": the feed name " + s.name() + " is used twice");
            out.add(s);
        }
        return List.copyOf(out);
    }
}
