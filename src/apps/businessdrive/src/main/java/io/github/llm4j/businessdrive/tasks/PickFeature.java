package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.store.FeatureCatalog;
import io.github.llm4j.businessdrive.store.FeatureCatalog.Feature;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Takes the features a model read from the sources, keeps only those the sources really state, and
 * picks the one to announce. A feature is kept only when its evidence (at least {@link
 * #MIN_EVIDENCE_WORDS} words) appears, word for word, in the text of the source it cites: a feature
 * the model inferred or made up never reaches a writer. The pick is the first feature never
 * announced; with none left, the one that brought the most leads, if it was last announced more than
 * {@link #RESURFACE_AFTER} ago; otherwise nothing.
 */
public final class PickFeature extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "PickFeature";

    /** The fewest words a quote must have to count as evidence. */
    public static final int MIN_EVIDENCE_WORDS = 4;

    /** How long before an announced feature may be announced again. */
    public static final Duration RESURFACE_AFTER = Duration.ofDays(30);

    private static final int MAX_NAME = 80;
    private static final int MAX_BENEFIT = 300;
    private static final int MAX_EVIDENCE = 400;
    private static final int MAX_FEATURES = 40;
    private static final Duration LEADS_WINDOW = Duration.ofDays(90);

    /** For weave: a demo drive of its own. */
    public PickFeature() {}

    /** Picks for {@code drive}'s workspaces. */
    public PickFeature(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Keeps only the features the sources state, records them, and picks the one to announce.";
    }

    /**
     * It records into BusinessDrive's own catalog and sends nothing anywhere, so it is not an exit
     * for model-written text: the features it is handed are its input by design, and it checks them.
     */
    @Override
    public TaskEffect effect() {
        return TaskEffect.READS;
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("ok", "nothing_new");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        FeatureCatalog catalog = data(ctx).catalog();
        String text = ctx.requireArg("text", String.class);
        if (text.length() > 2 * ReadSources.MAX_TOTAL) throw new IllegalArgumentException("the sources' text is longer than ReadSources ever returns");
        Map<String, String> sections = sections(text);
        List<Feature> stated = new ArrayList<>();
        List<String> dropped = new ArrayList<>();
        Object given = ctx.arg("features");
        List<?> features = given instanceof List<?> l ? l : List.of();
        for (Object item : features.stream().limit(MAX_FEATURES).toList()) {
            check(item, sections, drive.now()).ifPresentOrElse(stated::add, () -> dropped.add(nameOf(item)));
        }
        catalog.merge(bounded(ctx.arg("product"), MAX_NAME), bounded(ctx.arg("one_liner"), MAX_BENEFIT), bounded(ctx.arg("audience"), MAX_BENEFIT), stated);

        Optional<Feature> pick = pick(catalog, data(ctx).links().leadsByFeature(drive.now().minus(LEADS_WINDOW)), drive.now());
        if (pick.isEmpty()) {
            return TaskResult.outcome("nothing_new")
                    .reason("every feature the sources state has been announced in the last " + RESURFACE_AFTER.toDays() + " days")
                    .with("kept", stated.size()).with("dropped", dropped);
        }
        Feature f = pick.get();
        Map<String, Object> feature = new LinkedHashMap<>();
        feature.put("key", f.key());
        feature.put("name", f.name());
        feature.put("benefit", f.benefit());
        feature.put("evidence", f.evidence());
        feature.put("source", f.source());
        return TaskResult.ok().with("feature", feature).with("kept", stated.size()).with("dropped", dropped);
    }

    /** The feature to announce: never announced first, then the best by leads that is due again. */
    static Optional<Feature> pick(FeatureCatalog catalog, Map<String, Integer> leadsByFeature, Instant now) {
        List<Feature> all = List.copyOf(catalog.book().features().values());
        Optional<Feature> fresh = all.stream().filter(f -> f.announced().isEmpty()).findFirst();
        if (fresh.isPresent()) return fresh;
        return all.stream()
                .filter(f -> f.lastAnnounced().map(t -> t.isBefore(now.minus(RESURFACE_AFTER))).orElse(true))
                .max(Comparator.<Feature>comparingInt(f -> leadsByFeature.getOrDefault(f.name(), 0))
                        .thenComparing(f -> f.lastAnnounced().orElse(Instant.EPOCH), Comparator.reverseOrder()));
    }

    /** A feature from the model, when the source it cites states its evidence. */
    static Optional<Feature> check(Object item, Map<String, String> sections, Instant now) {
        if (!(item instanceof Map<?, ?> m)) return Optional.empty();
        String name = string(m.get("name"));
        String benefit = string(m.get("benefit"));
        String evidence = string(m.get("evidence"));
        String source = string(m.get("source"));
        if (name.isEmpty() || benefit.isEmpty() || name.length() > MAX_NAME || benefit.length() > MAX_BENEFIT || evidence.length() > MAX_EVIDENCE) return Optional.empty();
        String quote = normal(evidence);
        if (quote.split(" ").length < MIN_EVIDENCE_WORDS) return Optional.empty();
        if (!source.startsWith("https://")) return Optional.empty();
        String section = sections.get(source);
        if (section == null || !normal(section).contains(quote)) return Optional.empty();
        String key;
        try {
            key = FeatureCatalog.keyOf(name);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return Optional.of(new Feature(key, name, benefit, evidence, source, now.toString(), List.of()));
    }

    /** The text of each source, by the address on its {@code SOURCE:} line. */
    static Map<String, String> sections(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        String address = null;
        StringBuilder body = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            if (line.startsWith("SOURCE: ")) {
                if (address != null) out.put(address, body.toString());
                address = line.substring("SOURCE: ".length()).strip();
                body.setLength(0);
            } else if (address != null) {
                body.append(line).append('\n');
            }
        }
        if (address != null) out.put(address, body.toString());
        return out;
    }

    /** Lower case, typographic quotes made plain, anything but letters and digits one space. */
    static String normal(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\u2018\\u2019\\u201C\\u201D]", "'").replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static String nameOf(Object item) {
        return item instanceof Map<?, ?> m ? bounded(m.get("name"), MAX_NAME) : "(not a feature)";
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value).strip();
    }

    private static String bounded(Object value, int max) {
        String s = string(value);
        return s.length() > max ? s.substring(0, max) : s;
    }
}
