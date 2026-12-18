package io.github.llm4j.loom.execution;

import io.github.llm4j.loom.runtime.RunJournal;
import io.github.llm4j.tools.CanonicalArgs;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What a step that changes things was about to send, written to the journal before the first try
 * and kept under the step's own id, not under a hash of its arguments.
 *
 * <p>A resumed or retried step reads it back and sends exactly these arguments under exactly this
 * key, instead of working its arguments out again. Working them out again can give a different
 * answer (a value read at run time, a text a model wrote), and a different answer used to mean a
 * different journal record: the earlier "about to send" record was not found, the unknown-outcome
 * stop did not apply, and the call went out again under a new idempotency key that the receiver
 * could not match to the first.
 *
 * @param args the arguments as they were about to be sent
 * @param effectKey the journal key of the effect record ({@code effect_pending} and so on), or
 *     empty when the tool that performs the call keeps its own (a {@code use} step)
 * @param idempotencyKey the key handed to the receiver, or empty when there is none
 */
record RecordedSend(Map<String, Object> args, String effectKey, String idempotencyKey) {

    /** The part of a journal key that follows the step id. Not an {@code #effect:} key. */
    static final String MARK = "#effect-args";

    /** The kind of the journal entry. */
    static final String KIND = "effect_args";

    RecordedSend {
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(effectKey, "effectKey");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        args = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(args));
    }

    /** The arguments alone, for a step whose tool derives its own record and key from them. */
    static RecordedSend argumentsOnly(Map<String, Object> args) {
        return new RecordedSend(args, "", "");
    }

    /** Whether these are the same arguments, compared as the canonical JSON the effect keys hash. */
    boolean sameArgumentsAs(Map<String, Object> other) {
        return CanonicalArgs.json(args).equals(CanonicalArgs.json(other));
    }

    /** Writes this record for the step, before anything is sent. */
    void writeFor(RunJournal journal, String stepId) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("args", new LinkedHashMap<>(args));
        value.put("effect", effectKey);
        value.put("idempotency_key", idempotencyKey);
        journal.put(stepId + MARK, new RunJournal.Entry(KIND, value));
    }

    /**
     * What the step recorded before an earlier try, if it got that far.
     *
     * @throws IllegalStateException when the record is there but cannot be read: sending anything
     *     else could repeat the call, so the step stops instead
     */
    static Optional<RecordedSend> of(RunJournal journal, String stepId) {
        Optional<RunJournal.Entry> entry =
                journal.get(stepId + MARK).filter(e -> KIND.equals(e.kind()));
        if (entry.isEmpty()) return Optional.empty();
        if (entry.get().value() instanceof Map<?, ?> value
                && value.get("args") instanceof Map<?, ?> args
                && value.get("effect") instanceof String effect
                && value.get("idempotency_key") instanceof String key) {
            Map<String, Object> copy = new LinkedHashMap<>();
            args.forEach((name, arg) -> copy.put(String.valueOf(name), arg));
            return Optional.of(new RecordedSend(copy, effect, key));
        }
        throw new IllegalStateException(
                "The journal's record of what step "
                        + stepId
                        + " was about to send cannot be read, so the step was not run: it may already"
                        + " have acted. Check whether it happened, then fix or remove the "
                        + stepId
                        + MARK
                        + " entry.");
    }
}
