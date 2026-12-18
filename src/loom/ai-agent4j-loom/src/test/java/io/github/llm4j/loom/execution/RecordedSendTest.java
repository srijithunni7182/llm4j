package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.loom.runtime.RunJournal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecordedSendTest {

    private final RunJournal journal = RunJournal.inMemory();

    @Test
    void readsBackWhatWasWritten() {
        new RecordedSend(Map.of("to", "a@example.com", "n", 2L), "S/s0#effect:Send:abc#0", "k1")
                .writeFor(journal, "S/s0");

        RecordedSend read = RecordedSend.of(journal, "S/s0").orElseThrow();

        assertThat(read.args()).containsEntry("to", "a@example.com").containsEntry("n", 2L);
        assertThat(read.effectKey()).isEqualTo("S/s0#effect:Send:abc#0");
        assertThat(read.idempotencyKey()).isEqualTo("k1");
        assertThat(read.sameArgumentsAs(Map.of("n", 2, "to", "a@example.com")))
                .as("compared as canonical JSON: a number read back from JSON is the same number")
                .isTrue();
        assertThat(read.sameArgumentsAs(Map.of("n", 3, "to", "a@example.com"))).isFalse();
    }

    @Test
    void argumentsOnlyLeavesTheKeysToTheTool() {
        RecordedSend.argumentsOnly(Map.of("text", "hi")).writeFor(journal, "S/s1");
        RecordedSend read = RecordedSend.of(journal, "S/s1").orElseThrow();
        assertThat(read.effectKey()).isEmpty();
        assertThat(read.idempotencyKey()).isEmpty();
    }

    @Test
    void nothingRecordedOrAnotherKindIsNothing() {
        assertThat(RecordedSend.of(journal, "S/s2")).isEmpty();
        journal.put("S/s2#effect-args", new RunJournal.Entry("note", "x"));
        assertThat(RecordedSend.of(journal, "S/s2")).isEmpty();
    }

    @Test
    void anUnreadableRecordStopsTheStepRatherThanSendSomethingElse() {
        journal.put("S/s3#effect-args", new RunJournal.Entry("effect_args", "not a map"));
        journal.put("S/s4#effect-args", new RunJournal.Entry("effect_args", Map.of("args", Map.of())));
        journal.put(
                "S/s5#effect-args",
                new RunJournal.Entry("effect_args", Map.of("args", "x", "effect", "", "idempotency_key", "")));
        journal.put(
                "S/s6#effect-args",
                new RunJournal.Entry("effect_args", Map.of("args", Map.of(), "effect", "", "idempotency_key", 1)));

        for (String step : new String[] {"S/s3", "S/s4", "S/s5", "S/s6"})
            assertThatThrownBy(() -> RecordedSend.of(journal, step))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("may already have acted")
                    .hasMessageContaining(step + "#effect-args");
    }

    @Test
    void theArgumentsCannotBeChangedAfterwards() {
        RecordedSend sent = RecordedSend.argumentsOnly(new java.util.HashMap<>(Map.of("a", 1)));
        assertThatThrownBy(() -> sent.args().put("b", 2)).isInstanceOf(UnsupportedOperationException.class);
    }
}
