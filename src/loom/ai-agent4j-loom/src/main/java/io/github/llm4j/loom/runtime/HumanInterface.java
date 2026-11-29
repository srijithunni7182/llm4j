package io.github.llm4j.loom.runtime;

/** Standard interface for human-in-the-loop interactions within a Loom workflow. */
public interface HumanInterface {
    /**
     * Prompts a human user for input.
     *
     * @param message the message/prompt to display to the human
     * @return the human's response
     */
    String promptHuman(String message);

    /**
     * Asks a human at a known step. Return the answer to continue now, or throw {@link
     * RunSuspended} to pause the run without holding a thread; resume it later with the answer in
     * the journal.
     *
     * @param stepId the step's stable id in the run journal
     */
    default String promptHuman(String stepId, String message) {
        return promptHuman(message);
    }

    /**
     * What the asker knows about the question, so a channel can present it well (the words to reply
     * with) and safely (an approval needs more than a bare reply).
     *
     * @param kind what is being asked
     * @param choices the answers that make sense, or an empty list for free text
     * @param to the name the script asked ({@code ask: support-lead}), or null
     * @param payload for an approval, the exact arguments of the step, unmasked, so the approver
     *     sees what they approve (the question's text masks personal data); empty otherwise. Show
     *     it only to people who may approve; Loom never writes it to the audit log or the trace
     */
    record Hints(Kind kind, java.util.List<String> choices, String to, java.util.Map<String, Object> payload) {
        public enum Kind {
            PROMPT,
            APPROVAL,
            DECIDE
        }

        public Hints {
            choices = choices == null ? java.util.List.of() : java.util.List.copyOf(choices);
            payload = payload == null
                    ? java.util.Map.of()
                    : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(payload));
        }

        /** Hints with no payload: what a question that is not an approval carries. */
        public Hints(Kind kind, java.util.List<String> choices, String to) {
            this(kind, choices, to, java.util.Map.of());
        }

        public static Hints none() {
            return new Hints(Kind.PROMPT, java.util.List.of(), null);
        }
    }

    /**
     * The journal key under which an approval's exact arguments are kept, for the question whose
     * step id is {@code questionKey}: a host reads them back with it after a restart.
     */
    static String payloadKey(String questionKey) {
        return questionKey + "#payload";
    }

    /**
     * As {@link #promptHuman(String, String)}, with what is known about the question.
     * Implementations that don't care need not override it.
     */
    default String promptHuman(String stepId, String message, Hints hints) {
        return promptHuman(stepId, message);
    }
}
