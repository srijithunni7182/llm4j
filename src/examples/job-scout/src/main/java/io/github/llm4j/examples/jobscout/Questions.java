package io.github.llm4j.examples.jobscout;

/** Reads the questions Loom puts to a person. */
final class Questions {

    private Questions() {}

    /**
     * The draft a review question shows (each of its lines is marked {@code | }), or null when the question shows no
     * draft.
     */
    static String proposal(String question) {
        int start = question.indexOf("The agent proposes:\n");
        if (start < 0) return null;
        StringBuilder out = new StringBuilder();
        for (String line : question.substring(start + "The agent proposes:\n".length()).split("\n", -1)) {
            if (!line.startsWith("|")) break;
            out.append(line.length() > 2 ? line.substring(2) : "").append('\n');
        }
        String text = out.toString();
        return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
    }
}
