package io.github.llm4j.loom.execution;

import io.github.llm4j.loom.ast.AgentDef;
import io.github.llm4j.loom.ast.DecideStmt;
import io.github.llm4j.loom.ast.DecisionDef;
import io.github.llm4j.loom.ast.RungDef;
import io.github.llm4j.loom.autonomy.Rec;
import io.github.llm4j.loom.autonomy.expr.V;
import io.github.llm4j.loom.ladder.HistoryBuilder;
import io.github.llm4j.loom.ladder.LCase;
import io.github.llm4j.loom.ladder.LadderEngine;
import io.github.llm4j.loom.ladder.LadderPolicy;
import io.github.llm4j.loom.ladder.LevelLog;
import io.github.llm4j.loom.runtime.RunJournal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Runs a {@code decide} statement whose decision binds a ladder. The agent proposes; the rung says
 * whether a person answers without seeing the proposal, answers with it, or is not asked; the
 * answer (accepted, edited, rejected) and everything that follows is written to the ledger, and the
 * ladder moves on what the record then says. Everything is journaled under the decide step so a
 * resumed run repeats nothing.
 */
final class LadderDecider {

    private static final Logger log = Logger.getLogger(LadderDecider.class.getName());

    private final HarnessExecutor run;
    private final Decider d;
    private final Map<String, LadderEngine> engines = new ConcurrentHashMap<>();

    LadderDecider(HarnessExecutor run, Decider decider) {
        this.run = run;
        this.d = decider;
    }

    /**
     * The engine of a decision, created once; rules that changed since the last run are applied the
     * first time it is built.
     */
    LadderEngine engine(DecisionDef def) {
        return engines.computeIfAbsent(
                def.getName(),
                n -> {
                    LadderPolicy policy = LadderPolicy.of(run.script(), def);
                    LadderEngine engine = new LadderEngine(policy, d.ledger(), run.clock());
                    // "when the agent changes: test it on past cases": the new agent starts on the
                    // rung the replay of the old one's cases under it supports
                    engine.inheritWith(
                            new LadderEngine.Inheritance() {
                                @Override
                                public int rungFor(
                                        String scope, LevelLog.Standing old, String identity) {
                                    return earned(scope, old, identity).rung();
                                }

                                @Override
                                public LadderEngine.Earned earned(
                                        String scope, LevelLog.Standing old, String identity) {
                                    HarnessExecutor.Inherited inherited =
                                            run.inheritedRung(
                                                    def,
                                                    scope,
                                                    old.rungName(),
                                                    old.epoch(),
                                                    identity);
                                    log.info(
                                            "Decision "
                                                    + def.getName()
                                                    + ", scope "
                                                    + scope
                                                    + ": "
                                                    + inherited.reason());
                                    return new LadderEngine.Earned(
                                            inherited.rung() == null
                                                    ? 0
                                                    : Math.max(0, policy.indexOf(inherited.rung())),
                                            inherited.reason());
                                }
                            });
                    try {
                        for (LadderEngine.Change change : engine.reevaluate())
                            announce(def, change);
                    } catch (RuntimeException e) {
                        log.warning(
                                "Decision "
                                        + def.getName()
                                        + ": could not check the ladder against its rules ("
                                        + e.getMessage()
                                        + ")");
                    }
                    return engine;
                });
    }

    /**
     * The level a case is said to have run at. A ladder says its rung. A trust block keeps the
     * words it always used: the level the case actually ran at, so a case audited blind at suggest
     * ran at watch, and one a person was asked about at act ran at suggest.
     */
    static String level(DecisionDef def, Map<String, Object> plan) {
        if (!def.isLadderFromTrust()) return Decider.text(plan.get("rung"));
        RungDef.Mode mode = RungDef.Mode.of(Decider.text(plan.get("mode")));
        return mode == RungDef.Mode.BLIND
                ? "watch"
                : mode == RungDef.Mode.CONFIRM ? "suggest" : "act";
    }

    /**
     * Why the case ran there. A trust block calls a blind sample an audit and a case a person is
     * asked about a limit.
     */
    static String how(DecisionDef def, Map<String, Object> plan) {
        String how = Decider.text(plan.get("how"));
        if (!def.isLadderFromTrust()) return how;
        return how.equals("sample") ? "audit" : how.equals("escalate") ? "limit" : how;
    }

    private static boolean artifact(DecisionDef def) {
        return def.getProposes() != null;
    }

    private static String proposed(Map<String, Object> proposal) {
        Object v = proposal.get("choice") != null ? proposal.get("choice") : proposal.get("value");
        return Decider.text(v);
    }

    // ---- the statement
    // -------------------------------------------------------------------------------------------------------

    void decide(DecideStmt stmt, DecisionDef def, AgentDef agent) {
        String step = run.currentStep();
        RunJournal journal = run.journal();
        String free = run.identityStep();
        String caseId = Decider.text(run.getRunId()) + "/" + free;
        Map<String, String> fields = d.fields(def);
        String scope = d.scopeOf(def);
        LadderEngine engine = engine(def);

        Map<String, Object> plan = planFor(def, engine, caseId, step, scope, fields, null);

        var done = journal.get(step + "#decide-result");
        if (done.isPresent() && done.get().value() instanceof Map<?, ?> m) {
            // a resumed run: the case is decided; make sure the ledger has all of it (a crash may
            // have come between the journal and the ledger)
            Map<String, Object> result = Decider.castMap(m);
            Map<String, Object> proposal =
                    journal.get(step + "#decide-proposal")
                            .filter(e -> e.value() instanceof Map<?, ?>)
                            .map(e -> Decider.castMap((Map<?, ?>) e.value()))
                            .orElse(Map.of());
            openCase(def, caseId, step, free, scope, fields, plan, proposal);
            appendProposed(def, caseId, step, proposal);
            bind(stmt, result);
            appendResponded(def, caseId, step, result);
            afterResponse(def, engine, scope);
            return;
        }

        // 1. the proposal
        Map<String, Object> proposal =
                journal.get(step + "#decide-proposal")
                        .filter(e -> e.value() instanceof Map<?, ?>)
                        .map(e -> Decider.castMap((Map<?, ?>) e.value()))
                        .orElse(null);
        Decider.Proposing p = null;
        if (proposal == null) {
            boolean hide = RungDef.Mode.of(Decider.text(plan.get("mode"))) == RungDef.Mode.BLIND;
            p = new Decider.Proposing(journal, step, hide);
            run.forgetServedModel(agent.getName());
            proposal =
                    d.propose(
                            def, agent, step, fields, p, io.github.llm4j.loom.autonomy.Level.WATCH);
            String served = run.servedModel(agent.getName());
            proposal.put("servedModel", served == null ? "unreported" : served);
            journal.put(step + "#decide-proposal", new RunJournal.Entry("proposal", proposal));
            // the provider's reply may show the model changed behind an unchanged script: a new
            // epoch starts, and this case is run under it
            plan =
                    planFor(
                            def,
                            engine,
                            caseId,
                            step,
                            scope,
                            fields,
                            Decider.text(proposal.get("servedModel")));
        }
        boolean malformed = Boolean.TRUE.equals(proposal.get("malformed"));
        RungDef.Mode mode = RungDef.Mode.of(Decider.text(plan.get("mode")));
        if (mode == RungDef.Mode.AUTONOMOUS && malformed) {
            plan = new LinkedHashMap<>(plan);
            plan.put("mode", RungDef.Mode.CONFIRM.word());
            plan.put("how", "unusable proposal");
            journal.put(step + "#level", new RunJournal.Entry("level", plan));
            mode = RungDef.Mode.CONFIRM;
        }
        openCase(def, caseId, step, free, scope, fields, plan, proposal);
        appendProposed(def, caseId, step, proposal);
        announceProposal(def, caseId, plan, mode == RungDef.Mode.BLIND, proposal);
        run.stopPoint(step + "#decide-proposal");

        // 2. who decides
        Map<String, Object> result = new LinkedHashMap<>();
        String proposedText = proposed(proposal);
        if (mode == RungDef.Mode.AUTONOMOUS) {
            result.put("kind", "accept");
            result.put("verdict", proposedText);
            result.put("choice", proposal.get("choice"));
            result.put("decider", "agent");
            result.put("shown", false);
            result.put("millis", 0L);
        } else {
            boolean shown = mode == RungDef.Mode.CONFIRM;
            long askedAt =
                    journal.get(step + "#decide-asked-at")
                            .map(e -> ((Number) e.value()).longValue())
                            .orElseGet(
                                    () -> {
                                        long now = run.clock().millis();
                                        journal.put(
                                                step + "#decide-asked-at",
                                                new RunJournal.Entry("time", now));
                                        return now;
                                    });
            if (artifact(def))
                answerArtifact(def, step, fields, shown ? proposal : null, proposedText, result);
            else answerChoice(def, step, fields, shown ? proposal : null, proposedText, result);
            result.put("decider", def.getAsk());
            result.put("shown", shown);
            result.put("millis", Math.max(0, run.clock().millis() - askedAt));
        }
        if (p != null) p.flush();
        if (mode != RungDef.Mode.AUTONOMOUS) askWhy(def, agent, step, fields, proposedText, result);
        if (artifact(def))
            result.put(
                    "final",
                    Decider.text(
                            result.get("verdict"))); // what took effect: for an accept it is the
        // proposal, so the edit is 0
        result.put("proposal", proposedText);
        result.put("level", level(def, plan));
        journal.put(step + "#decide-result", new RunJournal.Entry("decision", result));
        bind(stmt, result);
        appendResponded(def, caseId, step, result);
        afterResponse(def, engine, scope);
    }

    private void bind(DecideStmt stmt, Map<String, Object> result) {
        run.bind(stmt.getVariable(), Decider.text(result.get("verdict")), Provenance.NOT_MODEL);
        run.bind(
                stmt.getVariable() + "_proposal",
                Decider.text(result.get("proposal")),
                Provenance.UNCHECKED);
        run.bind(stmt.getVariable() + "_level", Decider.text(result.get("level")), Provenance.NOT_MODEL);
    }

    // ---- the plan
    // ------------------------------------------------------------------------------------------------------------

    /**
     * The rung and mode this case runs at, read once and journaled so a run resumed after a change
     * finishes the case as it began. Asked again when the proposal reveals a new served model: the
     * epoch it opens may put the case on a lower rung.
     */
    private Map<String, Object> planFor(
            DecisionDef def,
            LadderEngine engine,
            String caseId,
            String step,
            String scope,
            Map<String, String> fields,
            String served) {
        RunJournal journal = run.journal();
        var known = journal.get(step + "#level");
        if (known.isPresent() && known.get().value() instanceof Map<?, ?> m) {
            Map<String, Object> prior = Decider.castMap(m);
            if (served == null || Decider.text(prior.get("served")).equals(served)) return prior;
        }
        Map<String, Object> pick = new LinkedHashMap<>();
        pick.put("scope", scope);
        try {
            String identity = d.identityOf(def);
            LevelLog.Standing st = engine.standing(scope, identity, served);
            if (known.isPresent()
                    && known.get().value() instanceof Map<?, ?> began
                    && served != null
                    && Decider.text(Decider.castMap(began).get("epoch"))
                            .equals(String.valueOf(st.epoch()))) {
                // the reply named the model, and it is the same epoch: the case finishes as it
                // began (a freeze that came since waits for the next case)
                Map<String, Object> same = new LinkedHashMap<>(Decider.castMap(began));
                same.put("served", served);
                journal.put(step + "#level", new RunJournal.Entry("level", same));
                return same;
            }
            V.Rec current =
                    HistoryBuilder.record(
                            new LCase(
                                    caseId,
                                    def.getName(),
                                    scope,
                                    run.clock().instant(),
                                    st.rungName(),
                                    "",
                                    identity,
                                    st.epoch(),
                                    1,
                                    false,
                                    fields,
                                    served,
                                    null,
                                    null,
                                    null,
                                    null,
                                    false,
                                    null,
                                    List.of(),
                                    false,
                                    null,
                                    null,
                                    null,
                                    null,
                                    false,
                                    null,
                                    null,
                                    List.of()),
                            def.getRememberTypes());
            LadderEngine.Plan plan =
                    engine.plan(
                            scope,
                            caseId,
                            st,
                            current,
                            engine.history(scope, st.epoch()),
                            run.clock().millis());
            pick.put("rung", plan.rung());
            pick.put("mode", plan.mode().word());
            pick.put("how", plan.how());
            pick.put("earned", st.rungName());
            pick.put("epoch", st.epoch());
            pick.put("identity", st.identity());
            if (st.forced()) pick.put("forced", true);
            if (served != null) pick.put("served", served);
        } catch (RuntimeException e) {
            // fail closed: a ledger that cannot be read never means a higher rung, and never means
            // the agent acts alone
            log.warning(
                    "Decision "
                            + def.getName()
                            + ": the ledger failed ("
                            + e.getMessage()
                            + "); asking a person");
            run.audit(
                    "autonomy_degraded",
                    Map.of(
                            "decision",
                            def.getName(),
                            "case",
                            caseId,
                            "reason",
                            Decider.text(e.getMessage())));
            if (e instanceof io.github.llm4j.loom.autonomy.LedgerTampered)
                run.audit(
                        "ledger_tampered",
                        Map.of(
                                "decision",
                                def.getName(),
                                "case",
                                caseId,
                                "reason",
                                Decider.text(e.getMessage())));
            pick.put("rung", engine.policy().nameOf(0));
            pick.put("mode", RungDef.Mode.BLIND.word());
            pick.put("how", "degraded");
            pick.put("epoch", 1);
            pick.put("identity", d.identityOf(def));
        }
        journal.put(step + "#level", new RunJournal.Entry("level", pick));
        return pick;
    }

    // ---- the person
    // ----------------------------------------------------------------------------------------------------------

    private void answerChoice(
            DecisionDef def,
            String step,
            Map<String, String> fields,
            Map<String, Object> shown,
            String proposedText,
            Map<String, Object> result) {
        String choice = d.ask(def, step, fields, shown);
        result.put("choice", choice);
        result.put("verdict", choice);
        result.put("kind", choice.equals(proposedText) ? "accept" : "reject");
    }

    /** The longest reason kept from a person's answer to "why?". */
    static final int MAX_BECAUSE = 500;

    /**
     * When the agent keeps a notebook and the person decided differently from its proposal (another
     * choice, an edited or stopped draft), one optional question: why? It is asked after the answer
     * is in, so a case decided blind stays blind, and the reason goes into the ledger with the
     * response, where the agent's meter reads it. It counts in no statistic.
     */
    private void askWhy(
            DecisionDef def,
            AgentDef agent,
            String step,
            Map<String, String> fields,
            String proposedText,
            Map<String, Object> result) {
        if (agent.getNotebook() == null || run.humanInterface() == null) return;
        String kind = Decider.text(result.get("kind"));
        if (!kind.equals("reject") && !kind.equals("edit")) return;
        StringBuilder q = new StringBuilder();
        q.append(def.getAsk())
                .append(", one more question about ")
                .append(def.getName())
                .append('\n');
        fields.forEach(
                (k, v) ->
                        q.append(Decider.neutralise(k))
                                .append(" = ")
                                .append(Decider.neutralise(v))
                                .append('\n'));
        if (artifact(def))
            q.append(
                    kind.equals("edit")
                            ? "\nYou changed the agent's " + def.getProposes() + "."
                            : "\nYou stopped the agent's " + def.getProposes() + ".");
        else
            q.append("\nThe agent would have chosen ")
                    .append(Decider.neutralise(proposedText))
                    .append("; you chose ")
                    .append(Decider.neutralise(Decider.text(result.get("choice"))))
                    .append('.');
        q.append(
                " Why? One line helps the agent learn; leave it empty to skip. Your answer is"
                        + " already recorded and this does not change it.\n");
        String question = q.toString();
        String key = step + "#decide-why";
        String answer =
                run.atStep(
                        key,
                        () -> {
                            String recorded = run.recordedAnswer(question);
                            if (recorded != null) return recorded;
                            String got =
                                    run.humanInterface()
                                            .promptHuman(
                                                    key,
                                                    question,
                                                    new io.github.llm4j.loom.runtime.HumanInterface
                                                            .Hints(
                                                            io.github.llm4j.loom.runtime
                                                                    .HumanInterface.Hints.Kind
                                                                    .PROMPT,
                                                            List.of(),
                                                            def.getAsk()));
                            run.recordAnswer(question, got == null ? "" : got);
                            return got;
                        });
        String because = answer == null ? "" : answer.strip();
        if (because.isEmpty()) return;
        if (because.length() > MAX_BECAUSE) because = because.substring(0, MAX_BECAUSE);
        result.put("because", d.mask(def, because));
    }

    private void answerArtifact(
            DecisionDef def,
            String step,
            Map<String, String> fields,
            Map<String, Object> shown,
            String proposedText,
            Map<String, Object> result) {
        if (run.humanInterface() == null) {
            throw new IllegalStateException(
                    "decision "
                            + def.getName()
                            + " needs a person to ask ("
                            + def.getAsk()
                            + "), but no human interface is configured");
        }
        StringBuilder q = new StringBuilder();
        q.append(def.getAsk())
                .append(", please ")
                .append(
                        shown == null
                                ? "write the " + def.getProposes() + " for "
                                : "review the " + def.getProposes() + " for ")
                .append(def.getName())
                .append('\n');
        fields.forEach(
                (k, v) ->
                        q.append(Decider.neutralise(k))
                                .append(" = ")
                                .append(Decider.neutralise(v))
                                .append('\n'));
        if (shown != null) {
            q.append("\nThe agent proposes:\n")
                    .append(quoted(proposedText))
                    .append("\nIts reasoning: ")
                    .append(Decider.neutralise(Decider.text(shown.get("reasoning"))))
                    .append("\n\nAnswer accept, reject, or send the corrected ")
                    .append(def.getProposes())
                    .append(".\n");
        }
        String question = q.toString();
        String key = step + "#decide-ask";
        String answer =
                run.atStep(
                        key,
                        () -> {
                            String recorded = run.recordedAnswer(question);
                            if (recorded != null) return recorded;
                            String got =
                                    run.humanInterface()
                                            .promptHuman(
                                                    key,
                                                    question,
                                                    new io.github.llm4j.loom.runtime.HumanInterface
                                                            .Hints(
                                                            io.github.llm4j.loom.runtime
                                                                    .HumanInterface.Hints.Kind
                                                                    .DECIDE,
                                                            List.of(),
                                                            def.getAsk()));
                            run.recordAnswer(question, got);
                            return got;
                        });
        String a = answer == null ? "" : answer.strip();
        String word = a.toLowerCase(Locale.ROOT);
        if (shown != null
                && (word.equals("accept")
                        || word.equals("ok")
                        || word.equals("yes")
                        || word.equals("approve"))) {
            result.put("kind", "accept");
            result.put("verdict", proposedText);
        } else if (shown != null && (word.equals("reject") || word.equals("no"))) {
            result.put("kind", "reject");
            result.put("verdict", "");
        } else if (a.equals(proposedText.strip())) {
            result.put("kind", "accept");
            result.put("verdict", proposedText);
        } else {
            String masked = d.mask(def, a);
            result.put("kind", "edit");
            result.put("final", masked);
            result.put("verdict", masked);
        }
    }

    /**
     * A proposed artifact as a person reads it: every line kept, each made safe on its own and
     * marked with {@code | }, so a draft of several lines (an email, a script) reads as it was
     * written, and no line of it can pass for a line of the question.
     */
    static String quoted(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : (text == null ? "" : text).split("\\r?\\n", -1))
            out.append(line.isEmpty() ? "|" : "| " + Decider.neutralise(line)).append('\n');
        return out.toString().stripTrailing();
    }

    // ---- the ledger
    // ----------------------------------------------------------------------------------------------------------

    private void openCase(
            DecisionDef def,
            String caseId,
            String step,
            String free,
            String scope,
            Map<String, String> fields,
            Map<String, Object> plan,
            Map<String, Object> proposal) {
        int gen = Decider.generationOf(step);
        d.write(
                def,
                new Rec(
                        caseId + "#case#" + gen,
                        def.getName(),
                        Rec.CASE,
                        run.clock().instant(),
                        caseId,
                        gen,
                        Rec.map(
                                "scope",
                                scope,
                                "locator",
                                run.runLocator(),
                                "step",
                                free,
                                "journalStep",
                                step,
                                "fields",
                                fields,
                                "level",
                                level(def, plan),
                                "how",
                                how(def, plan),
                                "identity",
                                plan.get("identity"),
                                "epoch",
                                plan.get("epoch"),
                                "forced",
                                plan.get("forced"),
                                "servedModel",
                                proposal == null ? null : proposal.get("servedModel"))));
    }

    private void appendProposed(
            DecisionDef def, String caseId, String step, Map<String, Object> proposal) {
        int gen = Decider.generationOf(step);
        java.time.Instant now = run.clock().instant();
        Map<String, Object> body =
                Rec.map(
                        "choice",
                        proposal.get("choice"),
                        "reasoning",
                        proposal.get("reasoning"),
                        "confidence",
                        proposal.get("confidence"),
                        "malformed",
                        Boolean.TRUE.equals(proposal.get("malformed")) ? true : null,
                        "flags",
                        proposal.get("flags"));
        // a large artifact is kept once, apart, and the record says where
        body.putAll(
                io.github.llm4j.loom.ladder.Blobs.keep(
                        rec -> d.write(def, rec),
                        def.getName(),
                        "value",
                        proposal.get("value") == null ? null : Decider.text(proposal.get("value")),
                        now));
        d.write(
                def,
                new Rec(
                        caseId + "#proposed#" + gen,
                        def.getName(),
                        Rec.PROPOSED,
                        now,
                        caseId,
                        gen,
                        body));
    }

    private void appendResponded(
            DecisionDef def, String caseId, String step, Map<String, Object> result) {
        int gen = Decider.generationOf(step);
        java.time.Instant now = run.clock().instant();
        Map<String, Object> body =
                Rec.map(
                        "kind",
                        result.get("kind"),
                        "choice",
                        result.get("choice"),
                        "by",
                        result.get("decider"),
                        "shown",
                        Boolean.TRUE.equals(result.get("shown")),
                        "millis",
                        result.get("millis"),
                        "because",
                        result.get("because"));
        body.putAll(
                io.github.llm4j.loom.ladder.Blobs.keep(
                        rec -> d.write(def, rec),
                        def.getName(),
                        "final",
                        result.get("final") == null ? null : Decider.text(result.get("final")),
                        now));
        d.write(
                def,
                new Rec(
                        caseId + "#responded#" + gen,
                        def.getName(),
                        Rec.RESPONDED,
                        now,
                        caseId,
                        gen,
                        body));
    }

    private void afterResponse(DecisionDef def, LadderEngine engine, String scope) {
        try {
            for (LadderEngine.Change change : engine.afterResponse(scope)) announce(def, change);
        } catch (RuntimeException e) {
            log.warning(
                    "Decision "
                            + def.getName()
                            + ": could not apply the ladder ("
                            + e.getMessage()
                            + ")");
        }
    }

    // ---- telling people
    // ------------------------------------------------------------------------------------------------------

    private void announceProposal(
            DecisionDef def,
            String caseId,
            Map<String, Object> plan,
            boolean blind,
            Map<String, Object> proposal) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("decision", def.getName());
        data.put("case", caseId);
        data.put("level", level(def, plan));
        if (blind) {
            run.trace(TraceEvent.DECISION, def.getAgent(), "proposal recorded (hidden)", data);
        } else {
            data.put(artifact(def) ? "value" : "choice", proposed(proposal));
            run.trace(
                    TraceEvent.DECISION,
                    def.getAgent(),
                    "proposes " + (artifact(def) ? def.getProposes() : proposed(proposal)),
                    data);
            run.audit("decision_proposed", data);
        }
    }

    private void announce(DecisionDef def, LadderEngine.Change change) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("decision", def.getName());
        data.put("scope", change.scope());
        data.put("kind", change.kind());
        data.put("from", change.from());
        data.put("to", change.to());
        data.put("reason", change.reason());
        if (change.forced()) data.put("forced", true);
        run.audit("proposed".equals(change.kind()) ? "promotion_proposed" : "level_changed", data);
        run.trace(TraceEvent.DECISION, def.getAgent(), change.sentence(), data);
        if (def.getTellTool() != null) tell(def, change);
    }

    private void tell(DecisionDef def, LadderEngine.Change change) {
        try {
            io.github.llm4j.agent.Tool tool = run.toolNamed(def.getTellTool());
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("title", "Trust in " + def.getName() + " changed");
            args.put("text", change.sentence());
            run.atStep(
                    run.currentStep()
                            + "#tell:"
                            + change.scope()
                            + ":"
                            + change.kind()
                            + ":"
                            + change.to(),
                    () -> {
                        try {
                            return tool.execute(args);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });
        } catch (RuntimeException e) {
            log.warning(
                    "Decision "
                            + def.getName()
                            + ": could not tell "
                            + def.getTellTool()
                            + " ("
                            + e.getMessage()
                            + ")");
            run.audit(
                    "autonomy_notification_failed",
                    Map.of(
                            "decision",
                            def.getName(),
                            "tool",
                            def.getTellTool(),
                            "reason",
                            Decider.text(e.getMessage())));
        }
    }
}
