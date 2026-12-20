package io.github.llm4j.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R9, B8: a model's batch price is a second line, {@code model@batch = ...}, in the same file. */
class BatchPriceTest {

    @TempDir Path dir;

    private PriceTable load(String text) throws Exception {
        Path file = dir.resolve("prices.properties");
        Files.writeString(file, text);
        return PriceTable.load(file);
    }

    @Test
    void readsABatchLineBesideTheStandardOne() throws Exception {
        PriceTable prices = load("gpt-x = 2.00 / 8.00\ngpt-x@batch = 1.00 / 4.00\n");

        assertThat(prices.batchPrice("gpt-x"))
                .hasValueSatisfying(
                        p -> {
                            assertThat(p.inputPerMillion()).isEqualByComparingTo("1.00");
                            assertThat(p.outputPerMillion()).isEqualByComparingTo("4.00");
                        });
        assertThat(prices.price("gpt-x").orElseThrow().inputPerMillion())
                .isEqualByComparingTo("2.00");
    }

    @Test
    void aBatchLineTakesSearchAndCacheRatesLikeAnyOther() throws Exception {
        PriceTable prices = load("gpt-x@batch = 1 / 4 / 0 / 0.25 / 1.25\n");

        PriceTable.Price batch = prices.batchPrice("gpt-x").orElseThrow();
        assertThat(batch.cacheReadPerMillion()).isEqualByComparingTo("0.25");
        assertThat(batch.cacheWritePerMillion()).isEqualByComparingTo("1.25");
    }

    @Test
    void aModelWithNoBatchLineHasNoBatchPrice() throws Exception {
        PriceTable prices = load("gpt-x = 2 / 8\n");
        assertThat(prices.batchPrice("gpt-x")).isEmpty();
        assertThat(prices.batchPrice(null)).isEmpty();
    }

    @Test
    void theProviderPrefixIsOptionalForABatchLineToo() throws Exception {
        PriceTable prices = load("gpt-x@batch = 1 / 4\n");
        assertThat(prices.batchPrice("openai/gpt-x")).isPresent();
    }

    @Test
    void aModelIdThatHasAnAtSignOfItsOwnIsAnOrdinaryModel() throws Exception {
        PriceTable prices = load("claude-x@20250101 = 3 / 15\n");
        assertThat(prices.price("claude-x@20250101")).isPresent();
        assertThat(prices.batchPrice("claude-x@20250101")).isEmpty();
    }

    @Test
    void aBatchLineWithTooFewPricesNamesItsLine() throws Exception {
        Path file = dir.resolve("bad.properties");
        Files.writeString(file, "gpt-x = 2 / 8\ngpt-x@batch = 1\n");
        assertThatThrownBy(() -> PriceTable.load(file)).hasMessageContaining(":2:");
    }

    @Test
    void aBatchLineTakesTheSameTwoToFiveNumbersAsAnyLine() throws Exception {
        PriceTable prices =
                load(
                        "a@batch = 1 / 2\n"
                                + "b@batch = 1 / 2 / 3\n"
                                + "c@batch = 1 / 2 / 3 / 4\n"
                                + "d@batch = 1 / 2 / 3 / 4 / 5\n");

        assertThat(prices.batchPrice("a").orElseThrow().searchPerThousand()).isZero();
        assertThat(prices.batchPrice("b").orElseThrow().searchPerThousand())
                .isEqualByComparingTo("3");
        assertThat(prices.batchPrice("b").orElseThrow().cacheReadPerMillion()).isNull();
        assertThat(prices.batchPrice("c").orElseThrow().cacheReadPerMillion())
                .isEqualByComparingTo("4");
        assertThat(prices.batchPrice("c").orElseThrow().cacheWritePerMillion()).isNull();
        assertThat(prices.batchPrice("d").orElseThrow().cacheWritePerMillion())
                .isEqualByComparingTo("5");
        assertThatThrownBy(() -> load("e@batch = 1 / 2 / 3 / 4 / 5 / 6\n"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
