package io.github.llm4j.loom.execution;

import io.github.llm4j.budget.Charge;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where a run's tokens went: every settled LLM call, tagged with the step and agent that made it,
 * and totals per agent and per step. Charges estimated because a provider reported no usage are
 * marked.
 */
public final class SpendReport {

    /** One settled LLM call. */
    public record Line(String step, String agent, String model, Charge charge) {}

    /** Totals for a run, an agent or a step. */
    public record Totals(
            long promptTokens,
            long completionTokens,
            long calls,
            BigDecimal cost,
            boolean estimated) {
        static final Totals ZERO = new Totals(0, 0, 0, BigDecimal.ZERO, false);

        public long tokens() {
            return promptTokens + completionTokens;
        }

        Totals plus(Charge c) {
            return new Totals(
                    promptTokens + c.promptTokens(),
                    completionTokens + c.completionTokens(),
                    calls + c.calls(),
                    cost.add(c.cost()),
                    estimated || c.estimated());
        }
    }

    private final List<Line> lines;
    private final java.util.Set<String> unpriced;

    public SpendReport(List<Line> lines) {
        this(lines, java.util.Set.of());
    }

    /**
     * A report whose table says "no price" for the agents that ran on one of {@code unpricedModels}
     * rather than a cost of $0, which would read as a fact.
     */
    public SpendReport(List<Line> lines, java.util.Set<String> unpricedModels) {
        this.lines = List.copyOf(lines);
        this.unpriced = java.util.Set.copyOf(unpricedModels);
    }

    /** The models of this report that have no price, so their calls cost an unknown amount. */
    public java.util.Set<String> unpricedModels() {
        return unpriced;
    }

    public List<Line> lines() {
        return lines;
    }

    public Totals total() {
        Totals t = Totals.ZERO;
        for (Line l : lines) t = t.plus(l.charge());
        return t;
    }

    public Map<String, Totals> byAgent() {
        Map<String, Totals> out = new LinkedHashMap<>();
        for (Line l : lines) out.merge(l.agent(), Totals.ZERO.plus(l.charge()), SpendReport::add);
        return out;
    }

    public Map<String, Totals> byStep() {
        Map<String, Totals> out = new LinkedHashMap<>();
        for (Line l : lines) out.merge(l.step(), Totals.ZERO.plus(l.charge()), SpendReport::add);
        return out;
    }

    /** A plain-text table: one row per agent, then the total. */
    public String table() {
        StringBuilder out = new StringBuilder();
        out.append(
                String.format(
                        "%-24s %7s %10s %12s %12s%n",
                        "agent", "calls", "prompt", "completion", "cost"));
        java.util.Set<String> unpricedAgents = new java.util.HashSet<>();
        for (Line l : lines) if (l.model() != null && unpriced.contains(l.model())) unpricedAgents.add(l.agent());
        byAgent().forEach((agent, t) -> out.append(row(agent, t, unpricedAgents.contains(agent))));
        out.append(row("total", total(), !unpricedAgents.isEmpty()));
        List<String> estimated =
                byAgent().entrySet().stream()
                        .filter(e -> e.getValue().estimated())
                        .map(Map.Entry::getKey)
                        .toList();
        if (!estimated.isEmpty())
            out.append(
                    "(usage was estimated for "
                            + String.join(", ", estimated)
                            + ": the provider reported none; figures marked ~ are approximate)\n");
        if (!unpriced.isEmpty())
            out.append(
                    "(no price for "
                            + String.join(", ", new java.util.TreeSet<>(unpriced))
                            + ": its calls are not in the cost; give a price table with --prices)\n");
        return out.toString();
    }

    private static Totals add(Totals a, Totals b) {
        return new Totals(
                a.promptTokens() + b.promptTokens(),
                a.completionTokens() + b.completionTokens(),
                a.calls() + b.calls(),
                a.cost().add(b.cost()),
                a.estimated() || b.estimated());
    }

    private static String row(String name, Totals t, boolean hasUnpriced) {
        String money =
                (t.estimated() ? "~$" : "$")
                        + (t.cost().signum() == 0 ? "0" : t.cost().stripTrailingZeros().toPlainString());
        String cost = !hasUnpriced ? money : t.cost().signum() == 0 ? "no price" : money + " + ?";
        return String.format(
                "%-24s %7d %10d %12d %12s%n",
                name, t.calls(), t.promptTokens(), t.completionTokens(), cost);
    }
}
