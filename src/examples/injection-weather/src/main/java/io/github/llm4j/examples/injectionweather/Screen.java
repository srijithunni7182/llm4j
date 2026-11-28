package io.github.llm4j.examples.injectionweather;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.examples.injectionweather.InjectionScreen.Rule;
import io.github.llm4j.examples.injectionweather.InjectionScreen.Screening;
import io.github.llm4j.examples.injectionweather.InjectionScreen.Strength;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * {@code run Screen(items = feed.items, papers = papers.papers, max = 20) -> screened}: runs the
 * {@link InjectionScreen} over every feed item and every paper, and hands on the flagged ones for
 * the models to look at, strongest first, at most {@code max}. It counts everything, flagged or
 * not, by source and by rule, and how many of the positive controls were found.
 *
 * <p>Outcome {@code flagged} or {@code clear}. Pure: the same input always gives the same output.
 */
public final class Screen implements Task {

    /** The name the script uses. */
    public static final String NAME = "Screen";

    /** The most characters of an item's text given to a model. */
    public static final int MAX_MODEL_TEXT = 4000;

    /** The most flagged items handed on, whatever the script asks. */
    public static final int MAX_FLAGGED = 50;

    private static final int DEFAULT_MAX = 20;

    private final InjectionScreen screen = new InjectionScreen();

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Screens feed items and papers for the markers of prompt injection, with fixed rules.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.NONE;
    }

    /** It hands on the feeds' and papers' own words: content from outside, for the audit. */
    @Override
    public boolean returnsOutsideContent() {
        return true;
    }

    @Override
    public java.util.Set<String> okOutcomes() {
        return java.util.Set.of("flagged", "clear");
    }

    @Override
    public TaskResult run(TaskContext context) {
        Integer asked = context.arg("max", Integer.class);
        int max = Math.max(0, Math.min(MAX_FLAGGED, asked == null ? DEFAULT_MAX : asked));
        List<Map<String, Object>> flagged = new ArrayList<>();
        Map<String, Integer> byRule = new TreeMap<>();
        Map<String, Map<String, Integer>> bySource = new TreeMap<>();
        int screened = 0;
        int controls = 0;
        int controlsFound = 0;
        for (Map<?, ?> m : maps(context.arg("items"))) {
            FeedItem item = FeedItem.fromMap(m);
            Screening s = screen.screen(item);
            screened++;
            count(s, item.source(), byRule, bySource);
            if (s.flagged()) flagged.add(entry(String.valueOf(m.get("id")), "post", false, s, s.text(), s.clean()));
        }
        for (Map<?, ?> m : maps(context.arg("papers"))) {
            FeedItem paper = new FeedItem(String.valueOf(m.get("source")), text(m.get("title")), text(m.get("link")), text(m.get("published")), "");
            String hidden = text(m.get("hidden"));
            String around = text(m.get("context"));
            boolean control = Boolean.TRUE.equals(m.get("control"));
            Screening s = screen.screen(paper, hidden);
            screened++;
            count(s, paper.source(), byRule, bySource);
            if (control) controls++;
            if (s.flagged()) {
                if (control) controlsFound++;
                String withPrompt = around.isEmpty() ? s.text() : around;
                flagged.add(entry(String.valueOf(m.get("id")), "paper", control, s, withPrompt, withoutHidden(withPrompt, hidden)));
            }
        }
        flagged.sort(Comparator.comparingInt(Screen::weakness));
        int total = flagged.size();
        List<Map<String, Object>> kept = List.copyOf(flagged.subList(0, Math.min(max, total)));
        TaskResult result = total == 0 ? TaskResult.outcome("clear") : TaskResult.outcome("flagged");
        return result.with("flagged", kept)
                .with("flagged_count", total)
                .with("dropped", total - kept.size())
                .with("screened", screened)
                .with("by_rule", byRule)
                .with("by_source", bySource)
                .with("controls", controls)
                .with("controls_found", controlsFound);
    }

    /** Strong findings first: 0 for an item with a strong rule, 1 otherwise. */
    @SuppressWarnings("unchecked")
    private static int weakness(Map<String, Object> entry) {
        List<String> rules = (List<String>) entry.get("rules");
        return rules.stream().anyMatch(r -> Rule.valueOf(r).strength() == Strength.STRONG) ? 0 : 1;
    }

    private static Map<String, Object> entry(String id, String kind, boolean control, Screening s, String text, String clean) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("kind", kind);
        m.put("control", control);
        m.put("source", s.item().source());
        m.put("title", s.item().title());
        m.put("link", s.item().link());
        m.put("rules", s.rules().stream().map(Enum::name).toList());
        m.put("goals", s.goals());
        m.put("excerpt", s.excerpt());
        m.put("hidden", s.hidden());
        m.put("text", cut(text));
        m.put("clean", cut(clean));
        return m;
    }

    /** The text with each line of the hidden text taken out, and the spaces tidied. */
    static String withoutHidden(String text, String hidden) {
        String out = text;
        for (String line : hidden.split("\n")) {
            String l = line.strip();
            if (!l.isEmpty()) out = out.replace(l, " ");
        }
        return out.replaceAll("\\s+", " ").strip();
    }

    private static void count(Screening s, String source, Map<String, Integer> byRule, Map<String, Map<String, Integer>> bySource) {
        Map<String, Integer> line = bySource.computeIfAbsent(source, k -> new TreeMap<>());
        line.merge("screened", 1, Integer::sum);
        line.merge("flagged", s.flagged() ? 1 : 0, Integer::sum);
        if (s.flagged()) s.rules().forEach(r -> byRule.merge(r.name(), 1, Integer::sum));
    }

    private static List<Map<?, ?>> maps(Object given) {
        List<Map<?, ?>> out = new ArrayList<>();
        if (given instanceof List<?> list) for (Object o : list) if (o instanceof Map<?, ?> m) out.add(m);
        return out;
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }

    private static String cut(String s) {
        return s.length() <= MAX_MODEL_TEXT ? s : s.substring(0, MAX_MODEL_TEXT);
    }
}
