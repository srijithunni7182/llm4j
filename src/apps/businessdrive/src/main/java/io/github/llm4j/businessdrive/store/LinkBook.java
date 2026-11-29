package io.github.llm4j.businessdrive.store;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Every link BusinessDrive publishes, and what came back through it. Each post or email gets a link
 * of its own ({@code <publicBaseUrl>/go/<code>}), so a click and a lead can be traced to the
 * channel and the feature that brought them. Codes are random, so nobody can guess another post's
 * link to inflate its numbers. Thread-safe.
 */
public final class LinkBook {

    private static final String ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int CODE_LENGTH = 10;

    /** One tracked link. */
    public record Link(String code, String channel, String feature, String created, int clicks) {}

    /** One lead: someone who signed up or asked, through a link (code empty when it came in untracked). */
    public record Lead(String at, String code, String channel, String feature, String email, String source) {}

    /** What one channel brought in. */
    public record ChannelStats(int links, int clicks, int leads) {}

    /** The document on disk. */
    public record Book(Map<String, Link> links, List<Lead> leads) {
        /** Copies both. */
        public Book {
            links = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(links));
            leads = List.copyOf(leads);
        }
    }

    private final JsonFile<Book> file;
    private final SecureRandom random = new SecureRandom();

    /** A book kept at {@code file}, or in memory when it is null. */
    public LinkBook(Path file) {
        this.file = new JsonFile<>(file, Book.class, () -> new Book(Map.of(), List.of()));
    }

    /** Makes a new link for a post or an email on {@code channel} about {@code feature}. */
    public synchronized Link create(String channel, String feature, Instant now) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(feature, "feature");
        String code;
        do {
            StringBuilder b = new StringBuilder(CODE_LENGTH);
            for (int i = 0; i < CODE_LENGTH; i++) b.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            code = b.toString();
        } while (file.get().links().containsKey(code));
        Link link = new Link(code, channel, feature, now.toString(), 0);
        file.update(book -> {
            Map<String, Link> links = new LinkedHashMap<>(book.links());
            links.put(link.code(), link);
            return new Book(links, book.leads());
        });
        return link;
    }

    /** Counts a click on {@code code}; empty when there is no such link. */
    public synchronized Optional<Link> click(String code) {
        Link old = file.get().links().get(code);
        if (old == null) return Optional.empty();
        Link next = new Link(old.code(), old.channel(), old.feature(), old.created(), old.clicks() + 1);
        file.update(book -> {
            Map<String, Link> links = new LinkedHashMap<>(book.links());
            links.put(code, next);
            return new Book(links, book.leads());
        });
        return Optional.of(next);
    }

    /** Records a lead, attributed to {@code code} when it is a known link. */
    public synchronized Lead lead(String code, String email, String source, Instant now) {
        Link link = code == null ? null : file.get().links().get(code);
        Lead lead = new Lead(now.toString(), link == null ? "" : link.code(), link == null ? "" : link.channel(),
                link == null ? "" : link.feature(), email == null ? "" : email, source == null ? "" : source);
        file.update(book -> {
            List<Lead> leads = new ArrayList<>(book.leads());
            leads.add(lead);
            return new Book(book.links(), leads);
        });
        return lead;
    }

    /** The link {@code code}, if there is one. */
    public synchronized Optional<Link> find(String code) {
        return Optional.ofNullable(file.get().links().get(code));
    }

    /** Leads since {@code since}, oldest first. */
    public synchronized List<Lead> leadsSince(Instant since) {
        return file.get().leads().stream().filter(l -> !Instant.parse(l.at()).isBefore(since)).toList();
    }

    /** Links, clicks and leads per channel, for links made and leads that came since {@code since}. */
    public synchronized Map<String, ChannelStats> byChannel(Instant since) {
        Map<String, int[]> counts = new TreeMap<>();
        for (Link l : file.get().links().values()) {
            if (Instant.parse(l.created()).isBefore(since)) continue;
            int[] c = counts.computeIfAbsent(l.channel(), k -> new int[3]);
            c[0]++;
            c[1] += l.clicks();
        }
        for (Lead lead : leadsSince(since)) {
            counts.computeIfAbsent(lead.channel().isEmpty() ? "untracked" : lead.channel(), k -> new int[3])[2]++;
        }
        Map<String, ChannelStats> out = new TreeMap<>();
        counts.forEach((k, c) -> out.put(k, new ChannelStats(c[0], c[1], c[2])));
        return out;
    }

    /** Leads per feature since {@code since}. */
    public synchronized Map<String, Integer> leadsByFeature(Instant since) {
        Map<String, Integer> out = new TreeMap<>();
        for (Lead lead : leadsSince(since)) if (!lead.feature().isEmpty()) out.merge(lead.feature(), 1, Integer::sum);
        return out;
    }
}
