package io.github.llm4j.examples.jobscout;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The master data: everything true about the person that a resume may say, one fact per line, each with an id. A
 * tailored resume is a choice of these ids; there is no other way to put a line on it.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Profile(String name, String email, String location, String headline, List<Fact> facts) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Fact(String id, String kind, String text, List<String> skills) {}

    public static Profile read(Path file) {
        try {
            return new ObjectMapper().readValue(file.toFile(), Profile.class);
        } catch (IOException e) {
            throw new UncheckedIOException("the master data " + file + " could not be read", e);
        }
    }

    public Optional<Fact> fact(String id) {
        return facts.stream().filter(f -> f.id().equals(id)).findFirst();
    }

    /** Every skill any fact shows. */
    public Set<String> skills() {
        Set<String> all = new LinkedHashSet<>();
        facts.forEach(f -> all.addAll(f.skills()));
        return all;
    }

    /** How many of these requirements the master data covers, as a whole percentage. */
    public int fit(List<String> requirements) {
        if (requirements.isEmpty()) return 0;
        Set<String> have = skills();
        long met = requirements.stream().filter(have::contains).count();
        return (int) Math.round(100.0 * met / requirements.size());
    }

    /** The catalogue the Tailor picks from: id, then the skills it shows (not its words, which it never writes). */
    public String catalogue() {
        StringBuilder out = new StringBuilder();
        for (Fact f : facts) out.append(f.id()).append(" [").append(String.join(" ", f.skills())).append("]; ");
        return out.toString().strip();
    }

    /** The first name, for signing an email. */
    public String firstName() {
        int space = name.indexOf(' ');
        return space < 0 ? name : name.substring(0, space);
    }

    /** Facts by id, in the master data's order. */
    Map<String, Fact> byId() {
        Map<String, Fact> m = new LinkedHashMap<>();
        facts.forEach(f -> m.put(f.id(), f));
        return m;
    }
}
