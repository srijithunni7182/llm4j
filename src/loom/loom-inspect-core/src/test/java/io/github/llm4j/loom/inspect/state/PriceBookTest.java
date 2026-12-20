package io.github.llm4j.loom.inspect.state;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** The server's price table: the same lines as Loom's price file, and what a model costs by it. */
class PriceBookTest {

    @Test
    void readsModelEqualsInputSlashOutputPerMillion_withCommentsAndBlankLines() {
        PriceBook.Parsed p =
                PriceBook.parse(
                        "# prices\n\ngemini-2.5-flash = 0.30 / 2.50   # per million\nclaude-sonnet = 3 / 15\n");
        assertThat(p.ok()).isTrue();
        assertThat(p.book().size()).isEqualTo(2);
        // 1,000,000 in at 0.30 + 1,000,000 out at 2.50
        assertThat(p.book().cost("gemini-2.5-flash", 1_000_000, 1_000_000))
                .isEqualByComparingTo(new BigDecimal("2.80"));
        assertThat(p.book().cost("claude-sonnet", 1000, 500))
                .isEqualByComparingTo(new BigDecimal("0.0105"));
    }

    @Test
    void aModelIsFoundWithOrWithoutItsProviderPrefix_ollamaIsFree_andAnUnpricedModelHasNoCost() {
        PriceBook b = PriceBook.parse("gemini-2.5-flash = 1 / 2").book();
        assertThat(b.cost("gemini/gemini-2.5-flash", 1_000_000, 0)).isEqualByComparingTo("1");
        assertThat(b.cost("ollama/llama3", 5_000, 5_000)).isEqualByComparingTo("0");
        assertThat(b.cost("unknown-model", 1000, 1000)).isNull();
        assertThat(b.cost(null, 1, 1)).isNull();
    }

    @Test
    void everyBadLineIsReportedWithItsNumber_andNothingIsUsable() {
        PriceBook.Parsed p =
                PriceBook.parse(
                        "ok = 1 / 2\nno equals sign\nm = 1\nn = a / b\nneg = -1 / 2\nok = 3 / 4\n");
        assertThat(p.ok()).isFalse();
        assertThat(p.problems()).extracting(PriceBook.Problem::line).containsExactly(2, 3, 4, 5, 6);
    }

    @Test
    void readsTheWholeCoreFormat_searchesCacheRatesAndBatchLines() {
        PriceBook.Parsed p =
                PriceBook.parse(
                        "a = 1 / 2 / 10\nb = 3 / 15 / 0 / 0.3 / 3.75\nb@batch = 1.5 / 7.5\n");
        assertThat(p.ok()).isTrue();
        PriceBook book = p.book();
        assertThat(book.entries()).extracting(PriceBook.Entry::batch).containsExactly(false, false, true);
        assertThat(book.entries().get(0).search()).isEqualByComparingTo("10");
        assertThat(book.entries().get(1).cacheRead()).isEqualByComparingTo("0.3");
        assertThat(book.entries().get(1).cacheWrite()).isEqualByComparingTo("3.75");
        assertThat(book.cost("b", 1_000_000, 0)).isEqualByComparingTo("3");
    }

    @Test
    void aNativeBatchedCallCostsTheBatchLine_orTheStandardRateWhenThereIsNone() {
        PriceBook book = PriceBook.parse("b = 3 / 15\nb@batch = 1.5 / 7.5\nc = 2 / 8\n").book();
        assertThat(book.hasBatchPrice("openai/b")).isTrue();
        assertThat(book.batchCost("openai/b", 1_000_000, 1_000_000)).isEqualByComparingTo("9");
        assertThat(book.hasBatchPrice("c")).isFalse();
        assertThat(book.batchCost("c", 1_000_000, 0)).isEqualByComparingTo("2");
        assertThat(book.batchCost("unknown", 1, 1)).isNull();
        assertThat(book.batchCost(null, 1, 1)).isNull();
        assertThat(book.hasBatchPrice(null)).isFalse();
        assertThat(book.batchCost("ollama/llama3", 5, 5)).isEqualByComparingTo("0");
    }

    @Test
    void writtenEntriesKeepSearchCacheAndBatchLines() {
        String text =
                PriceBook.write(
                        java.util.List.of(
                                new PriceBook.Entry(
                                        "m",
                                        new java.math.BigDecimal("3"),
                                        new java.math.BigDecimal("15"),
                                        new java.math.BigDecimal("10"),
                                        null,
                                        new java.math.BigDecimal("3.75")),
                                new PriceBook.Entry(
                                        "m@batch",
                                        new java.math.BigDecimal("1.5"),
                                        new java.math.BigDecimal("7.5")),
                                new PriceBook.Entry(
                                        "s",
                                        new java.math.BigDecimal("1"),
                                        new java.math.BigDecimal("2"),
                                        new java.math.BigDecimal("5"),
                                        null,
                                        null)));
        assertThat(text)
                .contains("m = 3 / 15 / 10 / 3 / 3.75\n")
                .contains("m@batch = 1.5 / 7.5\n")
                .contains("s = 1 / 2 / 5\n");
        assertThat(PriceBook.parse(text).ok()).isTrue();
    }

    @Test
    void entriesWrittenReadBackTheSame_inputAndOutputApart() {
        java.util.List<PriceBook.Entry> in =
                java.util.List.of(
                        new PriceBook.Entry(
                                "b-model", new BigDecimal("0.30"), new BigDecimal("2.50")),
                        new PriceBook.Entry(
                                "a-model", new BigDecimal("3"), new BigDecimal("15.000")));
        String text = PriceBook.write(in);
        assertThat(text).contains("a-model = 3 / 15").contains("b-model = 0.3 / 2.5");
        PriceBook.Parsed back = PriceBook.parse(text);
        assertThat(back.ok()).isTrue();
        assertThat(back.book().entries())
                .extracting(PriceBook.Entry::model)
                .containsExactly("a-model", "b-model");
        assertThat(back.book().cost("b-model", 1_000_000, 0)).isEqualByComparingTo("0.3");
        assertThat(back.book().cost("b-model", 0, 1_000_000)).isEqualByComparingTo("2.5");
    }
}
