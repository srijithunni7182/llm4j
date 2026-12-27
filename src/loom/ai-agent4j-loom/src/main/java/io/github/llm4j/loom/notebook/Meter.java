package io.github.llm4j.loom.notebook;

import io.github.llm4j.loom.ast.AgentDef;
import io.github.llm4j.loom.ast.DecisionDef;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.autonomy.Ledger;
import io.github.llm4j.loom.autonomy.Rec;
import io.github.llm4j.loom.ladder.LCase;
import io.github.llm4j.loom.ladder.LadderEngine;
import io.github.llm4j.loom.ladder.LadderPolicy;
import io.github.llm4j.loom.ladder.LevelLog;
import io.github.llm4j.loom.travel.RunTravel;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Where an agent stands, read from the ledger and nothing else: for each decision it proposes, its
 * rung and epoch, how often the person agreed with it, where they differed and what they said about
 * it, how they changed its drafts, and what was reversed. It tells the agent where it stands and
 * never what to do about it.
 *
 * <p>It is built only from what the ledger holds, never from a run's mail, pages or tool results:
 * the only case fields it shows are the ones the notebook's {@code shows:} names, each cut to one
 * short line.
 */
public final class Meter {

    /** The most cases a meter lists for one decision, newest first. */
    static final int MAX_LISTED = 12;

    /** The longest a field, a reason or a draft line is shown. */
    static final int MAX_FIELD = 80;

    static final int MAX_REASON = 300;
    static final int MAX_DIFF_LINES = 12;

    private final String text;
    private final int cases;

    Meter(String text, int cases) {
        this.text = text;
        this.cases = cases;
    }

    /**
     * The meter of {@code agent}, over the cases decided after {@code since} (all of them when it
     * is null).
     *
     * @throws IllegalArgumentException when the agent keeps no notebook
     */
    public static Meter of(
            LoomScript script, AgentDef agent, Ledger ledger, Clock clock, Instant since) {
        Objects.requireNonNull(script, "script");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(ledger, "ledger");
        Objects.requireNonNull(clock, "clock");
        if (agent.getNotebook() == null)
            throw new IllegalArgumentException("agent " + agent.getName() + " keeps no notebook");
        List<String> shows = agent.getNotebook().getShows();
        StringBuilder out = new StringBuilder();
        int counted = 0;
        for (DecisionDef def : script.getDecisions()) {
            if (!agent.getName().equals(def.getAgent()) || def.getLadder() == null) continue;
            LadderEngine engine = new LadderEngine(LadderPolicy.of(script, def), ledger, clock);
            Map<String, String> because = reasons(ledger, def.getName());
            Map<String, String> noted = notes(ledger, def.getName());
            for (Map.Entry<String, LevelLog.Standing> e : engine.log().all().entrySet()) {
                List<LCase> recent =
                        engine.cases().stream()
                                .filter(c -> !c.superseded() && e.getKey().equals(c.scope()))
                                .filter(
                                        c ->
                                                since == null
                                                        || c.at() == null
                                                        || c.at().isAfter(since))
                                .sorted(Comparator.comparing(LCase::at).reversed())
                                .toList();
                counted += recent.size();
                section(out, def, e.getKey(), e.getValue(), engine, recent, because, noted, shows);
            }
        }
        if (out.length() == 0)
            out.append("No decision of yours has a case yet, so there is no record to show.\n");
        return new Meter(out.toString(), counted);
    }

    /** The meter as the agent reads it. */
    public String text() {
        return text;
    }

    /** How many cases it covers. */
    public int cases() {
        return cases;
    }

    private static void section(
            StringBuilder out,
            DecisionDef def,
            String scope,
            LevelLog.Standing standing,
            LadderEngine engine,
            List<LCase> recent,
            Map<String, String> because,
            Map<String, String> noted,
            List<String> shows) {
        boolean draft = def.getProposes() != null;
        out.append("Decision ")
                .append(def.getName())
                .append(" · scope ")
                .append(scope)
                .append(" · rung ")
                .append(standing.rungName())
                .append(" · epoch ")
                .append(standing.epoch())
                .append('\n');
        List<LCase> answered =
                recent.stream()
                        .filter(LCase::responded)
                        .filter(c -> c.responder() != null && !"agent".equals(c.responder()))
                        .toList();
        long agreed = answered.stream().filter(c -> agreed(c, draft)).count();
        long alone = recent.stream().filter(c -> "agent".equals(c.responder())).count();
        out.append("  Since your last notes: ")
                .append(recent.size())
                .append(" cases, ")
                .append(answered.size())
                .append(" answered by a person (")
                .append(agreed)
                .append(draft ? " taken as you wrote them), " : " agreeing with you), ")
                .append(alone)
                .append(" decided by you alone.\n");
        List<LCase> epochBlind =
                engine.cases().stream()
                        .filter(c -> !c.superseded() && scope.equals(c.scope()))
                        .filter(c -> c.epoch() == standing.epoch() && c.blind())
                        .toList();
        long epochAgreed = epochBlind.stream().filter(c -> agreed(c, draft)).count();
        out.append("  In this epoch: ")
                .append(epochBlind.size())
                .append(" cases answered without seeing your proposal, ")
                .append(epochAgreed)
                .append(
                        draft
                                ? " of them matching your draft.\n"
                                : " of them agreeing with you.\n");
        engine.openProposal(scope)
                .ifPresent(
                        p ->
                                out.append("  A move to ")
                                        .append(p.to())
                                        .append(" is waiting for a person's approval.\n"));
        List<LCase> differed =
                answered.stream().filter(c -> !agreed(c, draft)).limit(MAX_LISTED).toList();
        if (!differed.isEmpty()) {
            out.append(
                    draft
                            ? "  Where the person changed or stopped your draft:\n"
                            : "  Where the person decided differently:\n");
            for (LCase c : differed) {
                out.append("  - ").append(describe(c, shows)).append(": ");
                if (draft) out.append(draftStory(c));
                else
                    out.append("you proposed ")
                            .append(one(c.proposalChoice()))
                            .append("; the person chose ")
                            .append(one(c.responseChoice()))
                            .append('.');
                String why = because.get(c.id());
                if (why != null)
                    out.append(" They said: \"").append(cut(why, MAX_REASON)).append('"');
                out.append('\n');
            }
        }
        List<LCase> reversed =
                recent.stream().filter(c -> "reversed".equals(c.latestOutcome())).toList();
        for (LCase c : reversed) {
            out.append("  Reversed later: ").append(describe(c, shows));
            String note = noted.get(c.id());
            if (note != null)
                out.append(". The person noted: \"").append(cut(note, MAX_REASON)).append('"');
            out.append('\n');
        }
        out.append('\n');
    }

    private static boolean agreed(LCase c, boolean draft) {
        if (draft) return "accept".equals(c.responseKind());
        return Objects.equals(c.proposalChoice(), c.responseChoice());
    }

    private static String draftStory(LCase c) {
        if ("reject".equals(c.responseKind())) return "the person stopped it.";
        List<String> changed =
                Notebook.diff(
                        Objects.requireNonNullElse(c.proposalValue(), ""),
                        Objects.requireNonNullElse(c.responseFinal(), ""));
        StringBuilder s = new StringBuilder("the person changed it:");
        for (String line : changed.stream().limit(MAX_DIFF_LINES).toList())
            s.append("\n      ").append(cut(line, MAX_FIELD));
        if (changed.size() > MAX_DIFF_LINES)
            s.append("\n      (").append(changed.size() - MAX_DIFF_LINES).append(" more lines)");
        return s.toString();
    }

    private static String describe(LCase c, List<String> shows) {
        List<String> parts = new ArrayList<>();
        for (String field : shows) {
            String v = c.fields().get(field);
            if (v != null && !v.isBlank()) parts.add(field + " " + cut(v, MAX_FIELD));
        }
        return parts.isEmpty() ? "case " + c.id() : String.join(", ", parts);
    }

    /** What the person said about each case, by case id, from the latest response to it. */
    private static Map<String, String> reasons(Ledger ledger, String decision) {
        Map<String, String> out = new HashMap<>();
        Map<String, Integer> generation = new HashMap<>();
        for (Rec r : ledger.recordsOfKind(decision, Rec.RESPONDED)) {
            String why = r.str("because");
            if (why == null || why.isBlank()) continue;
            Integer seen = generation.get(r.caseId());
            if (seen != null && seen > r.generation()) continue;
            generation.put(r.caseId(), r.generation());
            out.put(r.caseId(), why);
        }
        return out;
    }

    /** What the person noted when they marked a case reversed, by case id. */
    private static Map<String, String> notes(Ledger ledger, String decision) {
        Map<String, String> out = new HashMap<>();
        for (Rec r : ledger.recordsOfKind(decision, Rec.OUTCOME)) {
            String note = r.str("note");
            if ("reversed".equals(r.str("result")) && note != null && !note.isBlank())
                out.put(r.caseId(), note);
        }
        return out;
    }

    private static String one(String s) {
        return s == null ? "nothing" : cut(s, MAX_FIELD);
    }

    static String cut(String text, int max) {
        String one = RunTravel.neutralise(text).replaceAll("\\s+", " ").strip();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }
}
