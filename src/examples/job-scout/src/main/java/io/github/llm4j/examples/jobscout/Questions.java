package io.github.llm4j.examples.jobscout;

/** Reads the questions Loom puts to a person. */
final class Questions {

    private Questions() {}

    /**
     * The draft a review question shows (each of its lines is marked {@code | }), or null when the question shows no
     * draft.
     */
    /** Whether the question asks why the person decided differently from the agent. */
    static boolean isWhy(String question) {
        return question.contains(", one more question about ");
    }

    /** Whether a why question is about an email (a draft) rather than a choice. */
    static boolean aboutEmail(String question) {
        return question.contains("the agent's email");
    }

    /** Whether a why question is about an email the person stopped. */
    static boolean stopped(String question) {
        return question.contains("You stopped the agent's");
    }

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
