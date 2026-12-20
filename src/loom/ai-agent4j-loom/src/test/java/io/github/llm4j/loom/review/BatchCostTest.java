package io.github.llm4j.loom.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.loom.review.cost.CostEstimator;
import io.github.llm4j.loom.review.cost.WorkflowCost;
import io.github.llm4j.loom.review.settings.ReviewSettings;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 38, R15: the estimate {@code weave review}, {@code preflight} and {@code whatif} give never
 * uses a {@code model@batch} line, even for a {@code batch for each}, because the loop may fall back
 * to ordinary calls: an estimate may be too high, never too low.
 */
class BatchCostTest {

    @TempDir Path dir;

    private static String script(String loop) {
        return """
                extractor Invoice { model: "m" fields { vendor: string } }
                workflow Main(docs) {
                    %s doc in docs max 10 {
                        extract Invoice from doc -> out[doc]
                    }
                }
                """
                .formatted(loop);
    }

    private WorkflowCost estimate(String source) {
        return new CostEstimator(prices(), "prices.properties")
                .estimate(
                        ReviewFixtures.input(dir, source),
                        ReviewSettings.parse("review.properties", ""))
                .workflows()
                .get(0);
    }

    private static PriceTable prices() {
        return PriceTable.parse("m = 2 / 8\nm@batch = 1 / 4\n").table();
    }

    @Test
    void aBatchForEachIsEstimatedAtTheStandardRateLikeTheLoopItBatches() {
        WorkflowCost batched = estimate(script("batch for each"));
        WorkflowCost ordinary = estimate(script("for each"));

        assertThat(batched.typical().calls()).isEqualTo(ordinary.typical().calls());
        assertThat(batched.worst().money(prices()).amount())
                .isEqualByComparingTo(ordinary.worst().money(prices()).amount());
        assertThat(batched.worst().money(prices()).amount()).isPositive();
    }
}
