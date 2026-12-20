package io.github.llm4j.loom.eval;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchItem;
import java.util.List;

/** The batch test doubles of {@link JudgeMeterBatchTest}, for tests in other packages. */
public final class JudgeMeterBatchTestAccess {

    private JudgeMeterBatchTestAccess() {}

    public static LLMClient clientWithBatches() {
        return JudgeMeterBatchTest.clientWith(new JudgeMeterBatchTest.AnsweringBatches());
    }

    public static LLMClient clientWithoutBatches() {
        return JudgeMeterBatchTest.clientWith(null);
    }

    public static List<BatchItem> items(String... ids) {
        return JudgeMeterBatchTest.items(ids);
    }
}
