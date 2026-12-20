package io.github.llm4j.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The price file parser that the CLI, Fabric and the Spring starter read the same way (B13). */
class PriceTableParseTest {

    @Test
    void readsEveryShapeOfLineTheFormatAllows() {
        PriceTable.Parsed parsed =
                PriceTable.parse(
                        """
                        # comment
                        a = 1 / 2
                        b = 1 / 2 / 10
                        c = 1 / 2 / 0 / 0.1 / 1.25   # cache rates
                        c@batch = 0.5 / 1 / 0 / 0.05 / 0.6
                        """);

        assertThat(parsed.ok()).isTrue();
        PriceTable table = parsed.table();
        assertThat(table.price("a")).contains(new PriceTable.Price(bd("1"), bd("2")));
        assertThat(table.price("b").orElseThrow().searchPerThousand()).isEqualByComparingTo("10");
        PriceTable.Price c = table.price("c").orElseThrow();
        assertThat(c.cacheReadPerMillion()).isEqualByComparingTo("0.1");
        assertThat(c.cacheWritePerMillion()).isEqualByComparingTo("1.25");
        assertThat(table.batchPrice("c").orElseThrow().cacheReadPerMillion())
                .isEqualByComparingTo("0.05");
        assertThat(table.prices()).containsOnlyKeys("a", "b", "c", "c@batch");
    }

    @Test
    void reportsEveryWrongLineWithItsNumber() {
        PriceTable.Parsed parsed =
                PriceTable.parse(
                        """
                        ok = 1 / 2
                        no equals sign
                        one = 1
                        six = 1 / 2 / 3 / 4 / 5 / 6
                        word = cheap / 2
                        neg = 1 / -2
                        ok = 3 / 4
                         = 1 / 2
                        empty = 1 /
                        """);

        assertThat(parsed.ok()).isFalse();
        assertThat(parsed.problems())
                .extracting(PriceTable.Problem::line)
                .containsExactly(2, 3, 4, 5, 6, 7, 8, 9);
        assertThat(parsed.problems().get(0).message())
                .startsWith("expected '" + PriceTable.LINE_FORMAT);
        assertThat(parsed.problems().get(3).message()).startsWith("the prices must be numbers");
        assertThat(parsed.problems().get(4).message()).startsWith("a price cannot be negative");
        assertThat(parsed.problems().get(5).message()).isEqualTo("'ok' is priced twice");
        assertThat(parsed.problems().get(5)).hasToString("line 7: 'ok' is priced twice");
        // the first line of a model wins, the good lines are still read
        assertThat(parsed.table().price("ok")).contains(new PriceTable.Price(bd("1"), bd("2")));
    }

    @Test
    void anEmptyOrMissingTextIsAnEmptyTable() {
        assertThat(PriceTable.parse(null).ok()).isTrue();
        assertThat(PriceTable.parse("").table().prices()).isEmpty();
        assertThat(PriceTable.parse("\n# only a comment\n").table().prices()).isEmpty();
    }

    @Test
    void loadNamesTheFileAndTheFirstWrongLine(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("prices.properties");
        Files.writeString(file, "a = 1 / 2\nb = 1 / -1\nc = x\n");

        assertThatThrownBy(() -> PriceTable.load(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(file + ":2: a price cannot be negative: b = 1 / -1");
    }

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }
}
