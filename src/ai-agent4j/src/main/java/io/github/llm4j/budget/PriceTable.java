package io.github.llm4j.budget;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Prices per model, in the developer's currency per million input and output tokens. No prices ship
 * with the library because they go stale; load your own:
 *
 * <pre>
 * # prices.properties — model = input / output [/ searches [/ cache read [/ cache write]]]
 * # (tokens per million, searches per 1000)
 * gemini/gemini-2.5-flash = 0.30 / 2.50
 * gemini/gemini-3.7-flash = 0.75 / 3.75 / 14.00
 * </pre>
 *
 * Models with the {@code ollama/} prefix run locally and cost nothing unless listed.
 */
public final class PriceTable {

    /**
     * A model's price per million input and output tokens, per thousand searches, and, where the
     * provider has a prompt cache, per million cached tokens read and written. A null cache rate
     * means "not known": those tokens are priced as ordinary input, which never under-charges a
     * write and over-charges a read.
     */
    public record Price(
            BigDecimal inputPerMillion,
            BigDecimal outputPerMillion,
            BigDecimal searchPerThousand,
            BigDecimal cacheReadPerMillion,
            BigDecimal cacheWritePerMillion)
            implements BudgetSet.Pricing {

        public static final Price FREE = new Price(BigDecimal.ZERO, BigDecimal.ZERO);

        public Price {
            if (searchPerThousand == null) searchPerThousand = BigDecimal.ZERO;
        }

        /** A price for tokens only (searches cost nothing unless a vendor reports a cost). */
        public Price(BigDecimal inputPerMillion, BigDecimal outputPerMillion) {
            this(inputPerMillion, outputPerMillion, BigDecimal.ZERO);
        }

        /** A price for tokens and searches, with no cache rates. */
        public Price(
                BigDecimal inputPerMillion,
                BigDecimal outputPerMillion,
                BigDecimal searchPerThousand) {
            this(inputPerMillion, outputPerMillion, searchPerThousand, null, null);
        }

        @Override
        public BigDecimal cost(
                long promptTokens, long completionTokens, long cachedRead, long cacheWrite) {
            // the prompt count includes both, so a provider reporting more than it holds is wrong
            long read = Math.max(0, Math.min(cachedRead, promptTokens));
            long written = Math.max(0, Math.min(cacheWrite, promptTokens - read));
            long fresh = promptTokens - read - written;
            return inputPerMillion
                    .multiply(BigDecimal.valueOf(fresh))
                    .add(rate(cacheReadPerMillion).multiply(BigDecimal.valueOf(read)))
                    .add(rate(cacheWritePerMillion).multiply(BigDecimal.valueOf(written)))
                    .add(outputPerMillion.multiply(BigDecimal.valueOf(completionTokens)))
                    .movePointLeft(6);
        }

        private BigDecimal rate(BigDecimal cacheRate) {
            return cacheRate == null ? inputPerMillion : cacheRate;
        }

        @Override
        public BigDecimal cost(long promptTokens, long completionTokens) {
            return inputPerMillion
                    .multiply(BigDecimal.valueOf(promptTokens))
                    .add(outputPerMillion.multiply(BigDecimal.valueOf(completionTokens)))
                    .movePointLeft(6);
        }

        @Override
        public BigDecimal searchCost(long searches) {
            return searchPerThousand.multiply(BigDecimal.valueOf(searches)).movePointLeft(3);
        }

        @Override
        public BigDecimal perOutputToken() {
            return outputPerMillion.movePointLeft(6);
        }
    }

    private final Map<String, Price> prices;

    private PriceTable(Map<String, Price> prices) {
        this.prices = Map.copyOf(prices);
    }

    public static PriceTable of(Map<String, Price> prices) {
        return new PriceTable(prices);
    }

    /** The suffix of a model's batch price line: {@code model@batch = ...}. */
    public static final String BATCH_SUFFIX = "@batch";

    /** One line of a price file that could not be read, with its 1-based line number. */
    public record Problem(int line, String message) {
        @Override
        public String toString() {
            return "line " + line + ": " + message;
        }
    }

    /**
     * The result of reading a price file: the table, and every line that was wrong. The table holds
     * the lines that could be read; it is only safe to use when {@link #ok()}.
     */
    public record Parsed(PriceTable table, List<Problem> problems) {
        public Parsed {
            Objects.requireNonNull(table, "table");
            problems = List.copyOf(problems);
        }

        /** True when every line could be read. */
        public boolean ok() {
            return problems.isEmpty();
        }
    }

    /** What a price line looks like, as the problems say it. */
    public static final String LINE_FORMAT =
            "model = input / output [/ searches per 1000 [/ cache read [/ cache write]]]";

    private static final int MIN_PARTS = 2;
    private static final int MAX_PARTS = 5;

    /**
     * Reads {@code model = input / output [/ searches [/ cache read [/ cache write]]]} lines;
     * {@code #} starts a comment. Write {@code 0} for searches to give a cache rate without one. A
     * line for {@code model@batch} is the model's price in a provider batch (see {@link
     * #batchPrice(String)}). Every wrong line is reported, not just the first: a line that is not
     * in that shape, a price that is not a number or is negative, and a model priced twice.
     */
    public static Parsed parse(String text) {
        Map<String, Price> prices = new LinkedHashMap<>();
        List<Problem> problems = new ArrayList<>();
        String[] lines = (text == null ? "" : text).split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            String line = raw.replaceFirst("#.*$", "").strip();
            if (line.isEmpty()) continue;
            int eq = line.indexOf('=');
            String model = eq < 0 ? "" : line.substring(0, eq).strip();
            String[] parts = eq < 0 ? new String[0] : line.substring(eq + 1).split("/", -1);
            if (model.isEmpty() || parts.length < MIN_PARTS || parts.length > MAX_PARTS) {
                problems.add(
                        new Problem(i + 1, "expected '" + LINE_FORMAT + "', got: " + raw.strip()));
                continue;
            }
            BigDecimal[] rates = new BigDecimal[parts.length];
            String wrong = null;
            for (int k = 0; k < parts.length && wrong == null; k++) {
                try {
                    rates[k] = new BigDecimal(parts[k].strip());
                    if (rates[k].signum() < 0) wrong = "a price cannot be negative: " + raw.strip();
                } catch (NumberFormatException e) {
                    wrong = "the prices must be numbers, got: " + raw.strip();
                }
            }
            if (wrong != null) {
                problems.add(new Problem(i + 1, wrong));
                continue;
            }
            Price price =
                    new Price(
                            rates[0],
                            rates[1],
                            rates.length >= 3 ? rates[2] : null,
                            rates.length >= 4 ? rates[3] : null,
                            rates.length == MAX_PARTS ? rates[4] : null);
            if (prices.putIfAbsent(model, price) != null) {
                problems.add(new Problem(i + 1, "'" + model + "' is priced twice"));
            }
        }
        return new Parsed(new PriceTable(prices), problems);
    }

    /**
     * Reads a price file with {@link #parse(String)}.
     *
     * @throws IllegalArgumentException naming the file and line of the first wrong line
     */
    public static PriceTable load(Path file) throws IOException {
        Parsed parsed = parse(Files.readString(file, StandardCharsets.UTF_8));
        if (!parsed.ok()) {
            Problem first = parsed.problems().get(0);
            throw new IllegalArgumentException(file + ":" + first.line() + ": " + first.message());
        }
        return parsed.table();
    }

    /** The models this table prices, batch lines included ({@code model@batch}), in file order. */
    public Map<String, Price> prices() {
        return prices;
    }

    /**
     * The model's price in a provider batch, from its {@code model@batch} line (exact id, then the
     * id without its provider prefix); empty when the file has none, and then the caller uses
     * {@link #price(String)}, which is too high for a batch, never too low.
     */
    public Optional<Price> batchPrice(String model) {
        if (model == null) return Optional.empty();
        Price p = prices.get(model + BATCH_SUFFIX);
        if (p == null && model.contains("/"))
            p = prices.get(model.substring(model.indexOf('/') + 1) + BATCH_SUFFIX);
        return Optional.ofNullable(p);
    }

    /**
     * The model's price: exact id, then the id without its provider prefix; {@code ollama/*} is
     * free.
     */
    public Optional<Price> price(String model) {
        if (model == null) return Optional.empty();
        Price p = prices.get(model);
        if (p == null && model.contains("/"))
            p = prices.get(model.substring(model.indexOf('/') + 1));
        if (p == null && model.startsWith("ollama/")) p = Price.FREE;
        return Optional.ofNullable(p);
    }
}
