package io.github.llm4j.businessdrive.store;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * What a workspace has spent on models, by calendar month and by run. The host reports a run's
 * cumulative spend each time part of it ends (its first start, and every resume after a person
 * answers); the ledger charges only the increase since the run's last report, to the month the
 * report came in. So a run that pauses and resumes is charged once for each call, a report sent
 * twice adds nothing, and a run that pauses across a month's end is charged once in all. Thread-safe.
 */
public final class CreditLedger {

    /** What a run was charged in one month. */
    public record Part(BigDecimal cost, long tokens) {}

    /** The document on disk: by month ({@code yyyy-MM}), each run's charge in that month. */
    public record Book(Map<String, Map<String, Part>> months) {
        /** Copies the months. */
        public Book {
            Map<String, Map<String, Part>> copy = new HashMap<>();
            months.forEach((k, v) -> copy.put(k, Map.copyOf(v)));
            months = Map.copyOf(copy);
        }
    }

    private final JsonFile<Book> file;

    /** A ledger kept at {@code file}, or in memory when it is null. */
    public CreditLedger(Path file) {
        this.file = new JsonFile<>(file, Book.class, () -> new Book(Map.of()));
    }

    /**
     * Records that {@code run} has spent {@code cost} and {@code tokens} in all so far, charging the
     * increase since its last report to {@code month}.
     */
    public synchronized void charge(YearMonth month, String run, BigDecimal cost, long tokens) {
        Objects.requireNonNull(month, "month");
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(cost, "cost");
        if (cost.signum() < 0 || tokens < 0) throw new IllegalArgumentException("a charge cannot be negative");
        BigDecimal costBefore = BigDecimal.ZERO;
        long tokensBefore = 0;
        for (Map<String, Part> parts : file.get().months().values()) {
            Part p = parts.get(run);
            if (p != null) {
                costBefore = costBefore.add(p.cost());
                tokensBefore += p.tokens();
            }
        }
        BigDecimal addCost = cost.subtract(costBefore).max(BigDecimal.ZERO);
        long addTokens = Math.max(0, tokens - tokensBefore);
        if (addCost.signum() == 0 && addTokens == 0 && file.get().months().getOrDefault(month.toString(), Map.of()).containsKey(run)) return;
        file.update(book -> {
            Map<String, Map<String, Part>> months = new HashMap<>(book.months());
            Map<String, Part> parts = new LinkedHashMap<>(months.getOrDefault(month.toString(), Map.of()));
            Part old = parts.getOrDefault(run, new Part(BigDecimal.ZERO, 0));
            parts.put(run, new Part(old.cost().add(addCost), old.tokens() + addTokens));
            months.put(month.toString(), parts);
            return new Book(months);
        });
    }

    /** What {@code month} has cost so far. */
    public synchronized BigDecimal spent(YearMonth month) {
        return parts(month).values().stream().map(Part::cost).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** How many tokens {@code month} has used so far. */
    public synchronized long tokens(YearMonth month) {
        return parts(month).values().stream().mapToLong(Part::tokens).sum();
    }

    /** How many runs {@code month} has been charged for. */
    public synchronized int runs(YearMonth month) {
        return parts(month).size();
    }

    private Map<String, Part> parts(YearMonth month) {
        return file.get().months().getOrDefault(month.toString(), Map.of());
    }
}
