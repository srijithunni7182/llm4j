package io.github.llm4j.examples.jobscout;

import io.github.llm4j.agent.prompt.MarkdownFolderPromptRegistry;
import io.github.llm4j.agent.task.TaskRegistry;
import io.github.llm4j.loom.ast.DecisionDef;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.autonomy.FileLedger;
import io.github.llm4j.loom.autonomy.FileLevelStore;
import io.github.llm4j.loom.autonomy.Ledger;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.loom.execution.LoomLoader;
import io.github.llm4j.loom.execution.ToolRegistry;
import io.github.llm4j.loom.host.LoomHost;
import io.github.llm4j.loom.host.Persistence;
import io.github.llm4j.loom.host.RunOutcome;
import io.github.llm4j.loom.host.RunRequest;
import io.github.llm4j.loom.ladder.LCase;
import io.github.llm4j.loom.ladder.LadderEngine;
import io.github.llm4j.loom.ladder.LadderPolicy;
import io.github.llm4j.loom.ladder.LevelLog;
import io.github.llm4j.loom.notebook.Notebook;
import io.github.llm4j.loom.notebook.Reflection;
import io.github.llm4j.loom.runtime.HumanInterface;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The daily run, on a {@link LoomHost}: each day it runs the {@code Daily} workflow, then reads back from the ledger
 * what happened (which jobs each side chose, which emails you fixed, what went out) and where each ladder stands.
 * After a day, each agent may rewrite its notebook from its record ({@link #reflect()}); the new notes are tested on
 * the recorded cases before the next day decides anything with them. The rules for earning trust live in the script;
 * this class owns none of them.
 */
public final class Scout implements AutoCloseable {

    /** The two decisions the script declares. */
    public static final List<String> DECISIONS = List.of("Apply", "Send");

    /** The agents that keep a notebook: the one that chooses jobs and the one that writes the emails. */
    public static final List<String> LEARNERS = List.of("Scout", "Writer");

    /** What happened to one opening on one day, read from the ledger. */
    public record Line(String company, String title, String source, String rung, String agent, String you, String send) {}

    /** A promotion an agent has earned, waiting for you. */
    public record Promotion(String decision, String scope, String to, String why) {}

    private final LoomScript script;
    private final LoomHost host;
    private final Ledger ledger;
    private final SimClock clock;
    private final Outbox outbox;

    /**
     * @param script the Loom script
     * @param dataDir where run journals, the ledger, the notebooks, resumes and the outbox are kept
     * @param you who answers the questions: {@link SimulatedYou} or {@link TerminalYou}
     */
    public Scout(Path script, Path dataDir, Profile profile, SampleWorld world, LLMClientFactory models,
            SimClock clock, HumanInterface you, Outbox outbox) {
        Objects.requireNonNull(script, "script");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        try {
            this.script = new LoomLoader().load(script.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("the script " + script + " could not be read", e);
        }
        Path store = dataDir.resolve("autonomy");
        this.ledger = new FileLedger(store);
        TaskRegistry tasks = new TaskRegistry()
                .register(new CollectOpenings(world, profile))
                .register(new BuildResume(profile, dataDir.resolve("resumes")))
                .register(new CheckEmail(profile))
                .register(new SendApplication(outbox));
        this.host = LoomHost.builder(this.script, new ToolRegistry(), models)
                .persistence(Persistence.file(dataDir))
                .scriptFile(script)
                .clock(clock)
                .autonomy(ledger, new FileLevelStore(store))
                .notebooks(dataDir)
                .replayPastCases(true)
                .humanInterface(you)
                .promptRegistry(new MarkdownFolderPromptRegistry(script.toAbsolutePath().getParent().resolve("prompts")))
                .taskRegistry(tasks)
                .build();
        host.validate();
    }

    /** The most openings considered in a day. */
    static final int MAX_OPENINGS = 30;

    /**
     * Runs one day: reads the mail, then considers every opening in a run of its own, and returns what happened to
     * each. A run per opening is what a replay needs: it forks a past run at its decision.
     */
    @SuppressWarnings("unchecked")
    public List<Line> runDay(LocalDate day) {
        clock.set(day.atTime(9, 0).toInstant(ZoneOffset.UTC));
        String stamp = day + "-" + Long.toHexString(System.nanoTime());
        Map<String, Object> found = (Map<String, Object>) completed(host.run(RunRequest.of("Daily", Map.of("day", day.toString()))
                .withRunId("day-" + stamp)), "the run for " + day).get("found");
        List<Map<String, Object>> openings = (List<Map<String, Object>>) found.get("openings");
        String catalogue = String.valueOf(found.get("catalogue"));
        int n = 0;
        for (Map<String, Object> opening : openings.subList(0, Math.min(MAX_OPENINGS, openings.size()))) {
            Map<String, String> inputs = new LinkedHashMap<>();
            for (String key : List.of("id", "title", "company", "location", "level", "source", "contact", "greet", "fit",
                    "details", "requirements")) inputs.put(key, String.valueOf(opening.get(key)));
            inputs.put("catalogue", catalogue);
            completed(host.run(RunRequest.of("Consider", inputs).withRunId("job-" + stamp + "-" + n++)),
                    "considering " + inputs.get("company"));
        }
        return linesOf(day);
    }

    private static Map<String, Object> completed(RunOutcome outcome, String what) {
        if (outcome instanceof RunOutcome.Completed done) return done.variables();
        throw new IllegalStateException(what + " did not finish: " + outcome);
    }

    /** What the ledger holds for one day: one line per opening considered. */
    public List<Line> linesOf(LocalDate day) {
        List<LCase> apply = casesOn("Apply", day);
        List<LCase> send = casesOn("Send", day);
        List<Line> lines = new ArrayList<>();
        for (LCase a : apply) {
            String company = a.fields().getOrDefault("company", "?");
            String title = a.fields().getOrDefault("title", "?");
            Optional<LCase> s = send.stream()
                    .filter(c -> company.equals(c.fields().get("company")) && title.equals(c.fields().get("title")))
                    .findFirst();
            send.removeIf(c -> s.isPresent() && c == s.get());
            String rung = "audit".equals(a.how()) ? "blind check" : a.level();
            lines.add(new Line(company, title, a.scope(), rung, a.proposalChoice(),
                    a.responder() == null || "agent".equals(a.responder()) ? null : a.responseChoice(),
                    s.map(Scout::sendStory).orElse("")));
        }
        return lines;
    }

    private static String sendStory(LCase s) {
        if ("agent".equals(s.responder()) || s.responder() == null) return "the agent sent it on its own";
        return switch (String.valueOf(s.responseKind())) {
            case "accept" -> "you accepted the email as written";
            case "edit" -> "you fixed the email before it went";
            case "reject" -> "you stopped the email";
            default -> "you answered " + s.responseKind();
        };
    }

    private List<LCase> casesOn(String decision, LocalDate day) {
        List<LCase> out = new ArrayList<>();
        for (LCase c : engine(decision).cases()) {
            if (c.superseded() || c.at() == null) continue;
            if (LocalDate.ofInstant(c.at(), ZoneOffset.UTC).equals(day)) out.add(c);
        }
        out.sort(Comparator.comparing(LCase::at));
        return out;
    }

    /**
     * Each agent rewrites its notebook from its record since it last did. The new notes take effect from the next day,
     * after a replay of recorded cases has decided which rung they keep.
     */
    public Map<String, Reflection.Result> reflect() {
        Map<String, Reflection.Result> out = new LinkedHashMap<>();
        for (String agent : LEARNERS) out.put(agent, host.reflect(agent));
        return out;
    }

    /** The notebook of one agent: its notes, their versions, and rollback. */
    public Notebook notebook(String agent) {
        return host.notebook(agent);
    }

    /** Where every ladder stands: decision, then scope, then the rung it is on. */
    public Map<String, Map<String, String>> standings() {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (String d : DECISIONS) {
            Map<String, String> scopes = new LinkedHashMap<>();
            for (Map.Entry<String, LevelLog.Standing> e : engine(d).log().all().entrySet())
                scopes.put(e.getKey(), e.getValue().rungName());
            out.put(d, scopes);
        }
        return out;
    }

    /** Where every ladder stands, with how it got there: decision, then scope. */
    public Map<String, Map<String, LevelLog.Standing>> standingDetails() {
        Map<String, Map<String, LevelLog.Standing>> out = new LinkedHashMap<>();
        for (String d : DECISIONS) out.put(d, new LinkedHashMap<>(engine(d).log().all()));
        return out;
    }

    /** Promotions earned and waiting for you. */
    public List<Promotion> openPromotions() {
        List<Promotion> out = new ArrayList<>();
        for (String d : DECISIONS) {
            LadderEngine engine = engine(d);
            for (String scope : engine.log().all().keySet())
                engine.openProposal(scope).ifPresent(p -> out.add(new Promotion(d, scope, p.to(), p.why())));
        }
        return out;
    }

    /** Your yes to a promotion. */
    public String approve(Promotion p, String reason) {
        clock.advance(Duration.ofMinutes(5));
        return engine(p.decision()).approve(p.scope(), "you", reason).sentence();
    }

    /** Your no to a promotion. */
    public String reject(Promotion p, String reason) {
        clock.advance(Duration.ofMinutes(5));
        return engine(p.decision()).reject(p.scope(), "you", reason).sentence();
    }

    /**
     * You regret an application that went out: the latest one to this company is recorded as reversed, on both
     * decisions that led to it. What the ladders do about it is the script's rules.
     */
    public List<String> regret(String company, String note) {
        List<String> said = new ArrayList<>();
        for (String d : DECISIONS) {
            LadderEngine engine = engine(d);
            Optional<LCase> latest = engine.cases().stream()
                    .filter(c -> !c.superseded() && company.equalsIgnoreCase(c.fields().get("company")))
                    .max(Comparator.comparing(LCase::at));
            if (latest.isEmpty()) continue;
            said.add(d + ": the case for " + latest.get().fields().get("title") + " at " + company + " is marked reversed");
            engine.outcome(latest.get().id(), "reversed", true, note).forEach(c -> said.add(d + ": " + c.sentence()));
        }
        if (said.isEmpty()) said.add("nothing was ever decided for " + company);
        return said;
    }

    /**
     * The latest application that went out with no person involved at all: the agent chose the job and the agent sent
     * the email. Empty until both have earned it.
     */
    public Optional<LCase> sentAlone() {
        List<LCase> chosen = engine("Apply").cases().stream().filter(c -> "agent".equals(c.responder())).toList();
        return engine("Send").cases().stream()
                .filter(c -> "agent".equals(c.responder()))
                .filter(s -> chosen.stream().anyMatch(a -> Objects.equals(a.fields().get("company"), s.fields().get("company"))
                        && Objects.equals(a.fields().get("title"), s.fields().get("title"))))
                .max(Comparator.comparing(LCase::at));
    }

    /** Everything that went out, oldest first. */
    public List<Outbox.Sent> sent() {
        return outbox.sent();
    }

    /** The cases of a decision, for reports. */
    public List<LCase> cases(String decision) {
        return engine(decision).cases();
    }

    private LadderEngine engine(String decision) {
        DecisionDef def = script.getDecisions().stream()
                .filter(d -> d.getName().equals(decision))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("the script declares no decision " + decision));
        return new LadderEngine(LadderPolicy.of(script, def), ledger, clock);
    }

    @Override
    public void close() {
        host.shutdown(Duration.ofSeconds(5));
        host.close();
    }
}
