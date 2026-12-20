package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.batch.Batches;
import io.github.llm4j.loom.eval.JudgeMeterBatchTestAccess;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** R7: the model the provider says answered is reported for each answered batch item. */
class ServedModelRecorderBatchTest {

    @Test
    void reportsTheServedModelOfEveryAnsweredItem() {
        List<String> served = new ArrayList<>();
        ServedModelRecorder recorder = new ServedModelRecorder(
                JudgeMeterBatchTestAccess.clientWithBatches(), served::add);

        Batches.builder(recorder).build().run(JudgeMeterBatchTestAccess.items("a", "b", "bad"));

        assertThat(served).containsExactly("served-model", "served-model");
    }

    @Test
    void aRecorderWhoseClientHasNoBatchApiHasNone() {
        assertThat(new ServedModelRecorder(JudgeMeterBatchTestAccess.clientWithoutBatches(), s -> {}).batchProvider())
                .isEmpty();
    }
}
