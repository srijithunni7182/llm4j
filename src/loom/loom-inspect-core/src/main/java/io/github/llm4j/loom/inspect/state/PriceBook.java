package io.github.llm4j.loom.inspect.state;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Prices per model, as a server keeps them: the same lines as Loom's own price file, {@code model =
 * input / output [/ searches per 1000 [/ cache read [/ cache write]]]} in dollars per million tokens,
 * with {@code model@batch} lines for a provider batch ({@code #} starts a comment). It lets a server
 * cost a step whose process reported tokens but no cost, because that process has no price file. A
 * model with no price has no cost; {@code ollama/*} is free, as in Loom.
 *
 * <p>This module carries no dependency on the core library, so it keeps its own reader of the
 * core's {@code PriceTable} grammar; a parity test in this module reads a table of lines with both
 * and requires the same prices and the same problems on the same lines (phase 38, B13).
 */
public final class PriceBook {

    /** One line that could not be read. */
    public record Problem(int line, String message) {
        @Override
        public String toString() {
            return "line " + line + ": " + message;
        }
    }

    /**
     * The result of reading a price file: the book, and what was wrong with it (the book is only
     * usable when there is nothing wrong).
     */
    public record Parsed(PriceBook book, List<Problem> problems) {
        /** Copies the problems. */
        public Parsed {
            Objects.requireNonNull(book, "book");
            problems = List.copyOf(problems);
        }

        /** True when every line could be read. */
        public boolean ok() {
            return problems.isEmpty();
        }
    }

    /** The suffix of a model's batch price line, as in the core: {@code model@batch = ...}. */
    public static final String BATCH_SUFFIX = "@batch";

    /** What a price line looks like, as the problems say it (the core's words). */
    public static final String LINE_FORMAT =
            "model = input / output [/ searches per 1000 [/ cache read [/ cache write]]]";

    /** What the page says of a native batched call priced without a batch line. */
    public static final String STANDARD_RATE_NOTE = "standard rate, no batch price set";

    private static final int MIN_PARTS = 2;
    private static final int MAX_PARTS = 5;
    private static final int SEARCH = 2;
    private static final int CACHE_READ = 3;
    private static final int CACHE_WRITE = 4;

    public static final PriceBook EMPTY = new PriceBook(Map.of());

    private final Map<String, Entry> prices;

    private PriceBook(Map<String, Entry> prices) {
        this.prices = Map.copyOf(prices);
    }

    /**
     * Reads a price file. Every wrong line is reported with its number: a line not in the shape of
     * {@link #LINE_FORMAT}, a price that is not a number or is negative, and a model priced twice.
     */
    public static Parsed parse(String text) {
        Map<String, Entry> out = new LinkedHashMap<>();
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
            Entry entry =
                    new Entry(
                            model,
                            rates[0],
                            rates[1],
                            rates.length > SEARCH ? rates[SEARCH] : BigDecimal.ZERO,
                            rates.length > CACHE_READ ? rates[CACHE_READ] : null,
                            rates.length > CACHE_WRITE ? rates[CACHE_WRITE] : null);
            if (out.putIfAbsent(model, entry) != null) {
                problems.add(new Problem(i + 1, "'" + model + "' is priced twice"));
            }
        }
        return new Parsed(new PriceBook(out), problems);
    }

    /**
     * One priced model, in dollars: per million input and output tokens, per thousand searches, and
     * per million cached tokens read and written (null when not known: those tokens cost the input
     * rate). A model named {@code x@batch} is {@code x}'s price in a provider batch.
     */
    public record Entry(
            String model,
            BigDecimal input,
            BigDecimal output,
            BigDecimal search,
            BigDecimal cacheRead,
            BigDecimal cacheWrite) {

        /** Checks the model and the token prices; searches default to free. */
        public Entry {
            Objects.requireNonNull(model, "model");
            Objects.requireNonNull(input, "input");
            Objects.requireNonNull(output, "output");
            if (search == null) search = BigDecimal.ZERO;
        }

        /** A price for tokens only (the shape before searches, cache and batch lines). */
        public Entry(String model, BigDecimal input, BigDecimal output) {
            this(model, input, output, BigDecimal.ZERO, null, null);
        }

        /** True for a {@code model@batch} line. */
        public boolean batch() {
            return model.endsWith(BATCH_SUFFIX);
        }

        private BigDecimal cost(long promptTokens, long completionTokens) {
            return input.multiply(BigDecimal.valueOf(promptTokens))
                    .add(output.multiply(BigDecimal.valueOf(completionTokens)))
                    .movePointLeft(6);
        }

        private String line() {
            StringBuilder out =
                    new StringBuilder(model).append(" = ").append(plain(input)).append(" / ");
            out.append(plain(output));
            boolean cache = cacheRead != null || cacheWrite != null;
            if (search.signum() != 0 || cache) out.append(" / ").append(plain(search));
            if (cache) out.append(" / ").append(plain(cacheRead == null ? input : cacheRead));
            if (cacheWrite != null) out.append(" / ").append(plain(cacheWrite));
            return out.toString();
        }

        private static String plain(BigDecimal value) {
            return value.stripTrailingZeros().toPlainString();
        }
    }

    /** Every line of the book, batch lines included, sorted by model. */
    public List<Entry> entries() {
        List<Entry> out = new ArrayList<>(prices.values());
        out.sort(Comparator.comparing(Entry::model));
        return out;
    }

    /** The file for these entries, as {@link #parse} reads it back. */
    public static String write(List<Entry> entries) {
        StringBuilder out =
                new StringBuilder(
                        "# model = input / output [/ searches per 1000 [/ cache read [/ cache"
                                + " write]]], dollars per million tokens; model@batch is the batch"
                                + " price\n");
        for (Entry e : entries.stream().sorted(Comparator.comparing(Entry::model)).toList()) {
            out.append(e.line()).append('\n');
        }
        return out.toString();
    }

    public int size() {
        return prices.size();
    }

    public boolean isEmpty() {
        return prices.isEmpty();
    }

    /**
     * The model's cost for these tokens at its standard price, or null when it has no price: exact
     * id, then without its provider prefix; {@code ollama/*} is free.
     */
    public BigDecimal cost(String model, long promptTokens, long completionTokens) {
        if (model == null) return null;
        Entry e = find(model, "");
        if (e == null && model.startsWith("ollama/")) return BigDecimal.ZERO;
        return e == null ? null : e.cost(promptTokens, completionTokens);
    }

    /**
     * The cost of a call that ran on a provider's batch API: at the model's {@code model@batch}
     * line, or, when it has none, at its standard price, which is too high for a batch and never too
     * low ({@link #hasBatchPrice} says which, and the page says {@value #STANDARD_RATE_NOTE}).
     */
    public BigDecimal batchCost(String model, long promptTokens, long completionTokens) {
        Entry e = model == null ? null : find(model, BATCH_SUFFIX);
        return e == null
                ? cost(model, promptTokens, completionTokens)
                : e.cost(promptTokens, completionTokens);
    }

    /** True when the book has a {@code model@batch} line for this model. */
    public boolean hasBatchPrice(String model) {
        return model != null && find(model, BATCH_SUFFIX) != null;
    }

    private Entry find(String model, String suffix) {
        Entry e = prices.get(model + suffix);
        if (e == null && model.contains("/"))
            e = prices.get(model.substring(model.indexOf('/') + 1) + suffix);
        return e;
    }
}
