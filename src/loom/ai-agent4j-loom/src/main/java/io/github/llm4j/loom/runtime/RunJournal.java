package io.github.llm4j.loom.runtime;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The durable record of a workflow run. Every step with side effects (a delegate, a human answer, a
 * broadcast) writes its result here under a stable step id — its position in the script, including
 * loop round and branch. Re-running the workflow with the same journal replays those results
 * instead of calling models again, so a run can stop (a restart, a human who answers tomorrow) and
 * carry on exactly where it left off, on any machine.
 */
public interface RunJournal {

    /**
     * A recorded step result. {@code kind} is "delegate", "failed", "human", "broadcast", "handoff"
     * or "sleep" (the wake time).
     */
    record Entry(String kind, Object value) {}

    Optional<Entry> get(String stepId);

    void put(String stepId, Entry entry);

    /** Records a human's answer for a suspended step; run the workflow again to continue. */
    default void answer(String stepId, Object value) {
        put(stepId, new Entry("human", value));
    }

    /** Where under a step's id {@link #restartBatch} is recorded. */
    String RESTART_BATCH = "/batch-restart";

    /** The journal kind of a {@link #restartBatch} record. */
    String RESTART_BATCH_KIND = "batch_restart";

    /**
     * Settles a {@code batch for each} step that failed with {@code BATCH_STATE_UNKNOWN}
     * (docs/specs/38-batch-requests, R13): when the run continues, the step cancels the batch it
     * recorded, if its id was saved, and submits a new one. Use it only once the provider's console
     * shows no batch is running, or paying for a second one is acceptable; run the workflow again
     * to continue.
     *
     * @param stepId the id of the {@code batch for each} step, as the failure names it
     */
    default void restartBatch(String stepId) {
        put(stepId + RESTART_BATCH, new Entry(RESTART_BATCH_KIND, Boolean.TRUE));
    }

    /** Every recorded step, for inspection. */
    Map<String, Entry> all();

    /**
     * True when the journal outlives the process (a file or a database), so a run can pause and
     * resume later.
     */
    default boolean isDurable() {
        return false;
    }

    /** A journal that lives as long as the executor: runs are replayable within one process. */
    static RunJournal inMemory() {
        return new RunJournal() {
            private final Map<String, Entry> entries = new ConcurrentHashMap<>();

            @Override
            public Optional<Entry> get(String stepId) {
                return Optional.ofNullable(entries.get(stepId));
            }

            @Override
            public void put(String stepId, Entry entry) {
                entries.put(stepId, entry);
            }

            @Override
            public Map<String, Entry> all() {
                return Map.copyOf(entries);
            }
        };
    }
}
