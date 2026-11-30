package io.github.llm4j.loom.host;

import java.util.List;

/**
 * Told when a run asks a person something and suspends, so the application can show the question
 * wherever it likes. It is told once the run is recorded as suspended, so an answer given from
 * the listener itself ({@link LoomHost#answer}) is taken.
 */
@FunctionalInterface
public interface QuestionListener {
    void asked(String runId, String stepId, String prompt, List<String> choices);

    /**
     * As {@link #asked(String, String, String, List)}, with the exact arguments of an approval
     * (empty for other questions): the question's text masks personal data, so show the approver
     * this. The host calls this one; by default it calls the other, so a listener written before
     * payloads were passed still hears every question. {@link LoomHost#payload} reads it back later.
     */
    default void asked(String runId, String stepId, String prompt, List<String> choices, java.util.Map<String, Object> payload) {
        asked(runId, stepId, prompt, choices);
    }
}
