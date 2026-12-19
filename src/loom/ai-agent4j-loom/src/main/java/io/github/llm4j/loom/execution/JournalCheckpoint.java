package io.github.llm4j.loom.execution;

import io.github.llm4j.batch.BatchCheckpoint;
import io.github.llm4j.loom.runtime.RunJournal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A {@code batch for each}'s batch, journaled in the run journal under the step's id (R13, R22): a
 * crashed or redeployed run finds it and resumes it instead of paying for it twice. The entry holds
 * the tag, the key, the item ids and the handle's token: never a request or a key. The journal has
 * no delete, so clearing writes an empty entry.
 */
final class JournalCheckpoint implements BatchCheckpoint {

    /** The journal kind of a batch record. */
    static final String KIND = "batch";

    /** Where under the step's id the record is kept. */
    static final String SUFFIX = "/batch";

    private final RunJournal journal;
    private final String stepId;

    JournalCheckpoint(RunJournal journal, String stepId) {
        this.journal = Objects.requireNonNull(journal, "journal");
        this.stepId = Objects.requireNonNull(stepId, "stepId");
    }

    @Override
    public Optional<Entry> load() {
        return journal.get(stepId + SUFFIX)
                .filter(e -> KIND.equals(e.kind()))
                .map(RunJournal.Entry::value)
                .filter(v -> v instanceof Map<?, ?> m && !m.isEmpty())
                .map(v -> entry((Map<?, ?>) v));
    }

    private static Entry entry(Map<?, ?> m) {
        List<String> ids =
                ((List<?>) m.get("itemIds")).stream().map(String::valueOf).toList();
        Object token = m.get("token");
        return new Entry(
                String.valueOf(m.get("tag")),
                String.valueOf(m.get("key")),
                ids,
                token == null ? null : String.valueOf(token));
    }

    @Override
    public void save(Entry entry) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("tag", entry.tag());
        value.put("key", entry.key());
        value.put("itemIds", entry.itemIds());
        if (entry.token() != null) value.put("token", entry.token());
        journal.put(stepId + SUFFIX, new RunJournal.Entry(KIND, value));
    }

    @Override
    public void clear() {
        journal.put(stepId + SUFFIX, new RunJournal.Entry(KIND, Map.of()));
    }

    /** Whether the host asked, with {@link RunJournal#restartBatch}, to restart this batch. */
    boolean restartAsked() {
        return journal.get(stepId + RunJournal.RESTART_BATCH)
                .map(e -> Boolean.TRUE.equals(e.value()))
                .orElse(false);
    }

    /** Marks the host's restart as done, so a later resume does not restart again. */
    void restartDone() {
        journal.put(
                stepId + RunJournal.RESTART_BATCH,
                new RunJournal.Entry(RunJournal.RESTART_BATCH_KIND, Boolean.FALSE));
    }

    @Override
    public String toString() {
        return "the run journal, step " + stepId;
    }
}
