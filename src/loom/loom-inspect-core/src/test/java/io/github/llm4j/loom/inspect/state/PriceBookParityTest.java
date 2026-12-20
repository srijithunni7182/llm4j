package io.github.llm4j.loom.inspect.state;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.budget.PriceTable;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The server's price book and the core's price table read one format (phase 38, B13): the same
 * prices from the same lines, and the same problems on the same lines with the same words.
 */
class PriceBookParityTest {

    private static final String TABLE =
            """
            # every shape of line the format allows
            plain = 3 / 15
            openai/searching = 1 / 4 / 10
            cached = 3 / 15 / 0 / 0.3 / 3.75
            cached@batch = 1.5 / 7.5 / 0 / 0.15 / 1.875
            grok-4@batch = 1 / 5
            # and every way a line can be wrong
            no equals sign
            one = 1
            six = 1 / 2 / 3 / 4 / 5 / 6
            word = cheap / 2
            neg = 1 / -2
            plain = 9 / 9
             = 1 / 2
            empty = 1 /
            """;

    @Test
    void bothReadTheSamePricesFromTheSameLines() {
        PriceTable.Parsed core = PriceTable.parse(TABLE);
        PriceBook.Parsed book = PriceBook.parse(TABLE);

        Map<String, PriceTable.Price> prices = core.table().prices();
        assertThat(book.book().entries())
                .extracting(PriceBook.Entry::model)
                .containsExactlyInAnyOrderElementsOf(prices.keySet());
        for (PriceBook.Entry e : book.book().entries()) {
            PriceTable.Price p = prices.get(e.model());
            assertThat(e.input()).as(e.model()).isEqualByComparingTo(p.inputPerMillion());
            assertThat(e.output()).as(e.model()).isEqualByComparingTo(p.outputPerMillion());
            assertThat(e.search()).as(e.model()).isEqualByComparingTo(p.searchPerThousand());
            assertSame(e.cacheRead(), p.cacheReadPerMillion());
            assertSame(e.cacheWrite(), p.cacheWritePerMillion());
        }
    }

    @Test
    void bothReportTheSameProblemsOnTheSameLines() {
        assertThat(PriceBook.parse(TABLE).problems())
                .extracting(PriceBook.Problem::line, PriceBook.Problem::message)
                .containsExactlyElementsOf(
                        PriceTable.parse(TABLE).problems().stream()
                                .map(p -> org.assertj.core.groups.Tuple.tuple(p.line(), p.message()))
                                .toList());
        assertThat(PriceBook.LINE_FORMAT).isEqualTo(PriceTable.LINE_FORMAT);
        assertThat(PriceBook.BATCH_SUFFIX).isEqualTo(PriceTable.BATCH_SUFFIX);
    }

    @Test
    void bothPriceABatchedCallAtTheBatchLineAndFallBackToTheStandardRate() {
        PriceTable core = PriceTable.parse(TABLE).table();
        PriceBook book = PriceBook.parse(TABLE).book();

        assertThat(book.batchCost("xai/grok-4", 1_000_000, 1_000_000))
                .isEqualByComparingTo(
                        core.batchPrice("xai/grok-4").orElseThrow().cost(1_000_000, 1_000_000));
        assertThat(book.hasBatchPrice("plain")).isFalse();
        assertThat(core.batchPrice("plain")).isEmpty();
        assertThat(book.batchCost("plain", 1_000_000, 0))
                .isEqualByComparingTo(core.price("plain").orElseThrow().cost(1_000_000, 0));
    }

    @Test
    void whatTheBookWritesTheCoreReadsBack() {
        PriceBook book = PriceBook.parse(TABLE).book();

        PriceTable.Parsed back = PriceTable.parse(PriceBook.write(book.entries()));

        assertThat(back.ok()).isTrue();
        assertThat(back.table().prices()).hasSize(book.size());
        assertThat(back.table().batchPrice("cached").orElseThrow().cacheWritePerMillion())
                .isEqualByComparingTo("1.875");
    }

    private static void assertSame(BigDecimal book, BigDecimal core) {
        if (core == null) assertThat(book).isNull();
        else assertThat(book).isEqualByComparingTo(core);
    }
}
