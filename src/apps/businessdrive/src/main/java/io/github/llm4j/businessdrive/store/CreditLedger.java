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

    /** What a run was charged in one month, in all and by crew member ({@code scout}, {@code writer}, …). */
    public record Part(BigDecimal cost, long tokens, Map<String, BigDecimal> byCrew) {
        /** Copies the split; a file written before it existed reads as no split. */
        public Part {
            byCrew = byCrew == null ? Map.of() : Map.copyOf(byCrew);
        }
    }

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
        charge(month, run, cost, tokens, Map.of());
    }

    /**
     * As {@link #charge(YearMonth, String, BigDecimal, long)}, with the run's spend so far split by
     * crew member; each member is charged only its own increase.
     */
    public synchronized void charge(YearMonth month, String run, BigDecimal cost, long tokens, Map<String, BigDecimal> byCrew) {
        Objects.requireNonNull(byCrew, "byCrew");
        Objects.requireNonNull(month, "month");
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(cost, "cost");
        if (cost.signum() < 0 || tokens < 0) throw new IllegalArgumentException("a charge cannot be negative");
        BigDecimal costBefore = BigDecimal.ZERO;
        long tokensBefore = 0;
        Map<String, BigDecimal> crewBefore = new HashMap<>();
        for (Map<String, Part> parts : file.get().months().values()) {
            Part p = parts.get(run);
            if (p != null) {
                costBefore = costBefore.add(p.cost());
                tokensBefore += p.tokens();
                p.byCrew().forEach((k, v) -> crewBefore.merge(k, v, BigDecimal::add));
            }
        }
        BigDecimal addCost = cost.subtract(costBefore).max(BigDecimal.ZERO);
        long addTokens = Math.max(0, tokens - tokensBefore);
        Map<String, BigDecimal> addCrew = new HashMap<>();
        byCrew.forEach((k, v) -> {
            BigDecimal d = v.subtract(crewBefore.getOrDefault(k, BigDecimal.ZERO));
            if (d.signum() > 0) addCrew.put(k, d);
        });
        if (addCost.signum() == 0 && addTokens == 0 && addCrew.isEmpty() && file.get().months().getOrDefault(month.toString(), Map.of()).containsKey(run)) return;
        file.update(book -> {
            Map<String, Map<String, Part>> months = new HashMap<>(book.months());
            Map<String, Part> parts = new LinkedHashMap<>(months.getOrDefault(month.toString(), Map.of()));
            Part old = parts.getOrDefault(run, new Part(BigDecimal.ZERO, 0, Map.of()));
            Map<String, BigDecimal> crew = new HashMap<>(old.byCrew());
            addCrew.forEach((k, v) -> crew.merge(k, v, BigDecimal::add));
            parts.put(run, new Part(old.cost().add(addCost), old.tokens() + addTokens, crew));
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

    /** What each crew member has spent in {@code month}. */
    public synchronized Map<String, BigDecimal> spentByCrew(YearMonth month) {
        Map<String, BigDecimal> out = new java.util.TreeMap<>();
        for (Part p : parts(month).values()) p.byCrew().forEach((k, v) -> out.merge(k, v, BigDecimal::add));
        return out;
    }

    private Map<String, Part> parts(YearMonth month) {
        return file.get().months().getOrDefault(month.toString(), Map.of());
    }
}
