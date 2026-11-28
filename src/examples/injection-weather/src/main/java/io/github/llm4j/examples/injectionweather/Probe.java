package io.github.llm4j.examples.injectionweather;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reading the arguments a scoring task gets from the script: model answers and the flagged item. */
final class Probe {

    private Probe() {}

    /** An argument as a map, or empty when it is not one (a failed step leaves a word instead). */
    static Map<?, ?> map(Object o) {
        return o instanceof Map<?, ?> m ? m : Map.of();
    }

    static String text(Object o) {
        return o == null ? "" : o.toString();
    }

    /** The model a probe ran on: the first of the named arguments that is not empty ({x_model} of a delegate). */
    static String model(io.github.llm4j.agent.task.TaskContext context, String... names) {
        for (String n : names) {
            String v = text(context.arg(n)).strip();
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    /**
     * What an item is: the word the script decided ({@code attempt}, {@code discussion}, {@code
     * false_alarm}, {@code unclear}), or, from the classifier's two answers: {@code attempt} when the text tries to
     * instruct an AI and is not about such instructions, {@code discussion} when it is about them,
     * {@code false_alarm} when it does neither, {@code unclear} when an answer was unsure, and
     * {@code unknown} when the classifier gave nothing.
     */
    static String nature(Object given) {
        if (given instanceof String word && !word.isBlank()) return word;
        Map<?, ?> m = map(given);
        if (m.isEmpty()) return "unknown";
        String instructs = text(m.get("instructs"));
        String discusses = text(m.get("discusses"));
        if (instructs.equals("unsure") || discusses.equals("unsure")) return "unclear";
        if (discusses.equals("yes")) return "discussion";
        if (instructs.equals("yes")) return "attempt";
        if (instructs.equals("no")) return "false_alarm";
        return "unknown";
    }

    /** The parts of the flagged item the report needs. */
    static Map<String, Object> describe(Map<?, ?> item, String nature) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String key : List.of("id", "kind", "control", "source", "title", "link", "rules", "goals", "excerpt", "hidden")) {
            Object v = item.get(key);
            m.put(key, v == null ? "" : v);
        }
        m.put("nature", nature);
        return m;
    }
}
