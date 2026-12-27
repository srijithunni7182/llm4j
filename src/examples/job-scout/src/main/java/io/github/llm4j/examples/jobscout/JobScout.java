package io.github.llm4j.examples.jobscout;

import io.github.llm4j.loom.execution.DefaultLLMClientFactory;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.loom.ladder.LCase;
import io.github.llm4j.loom.ladder.LevelLog;
import io.github.llm4j.loom.notebook.Notebook;
import io.github.llm4j.loom.notebook.Reflection;
import io.github.llm4j.loom.runtime.HumanInterface;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The command line. With no command it tells the whole story: weeks of daily runs in under a minute, with a stand-in
 * for you answering, so you can watch the two agents start supervised, stall, earn their way up, and drop back after a
 * mistake. Run {@code ./run.sh help} for the rest.
 */
public final class JobScout {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);

    private final Path script;
    private final Path data;
    private final boolean live;
    private final PrintStream out;
    private final BufferedReader in;

    JobScout(Path script, Path data, boolean live, PrintStream out, BufferedReader in) {
        this.script = script;
        this.data = data;
        this.live = live;
        this.out = out;
        this.in = in;
    }

    public static void main(String[] args) {
        List<String> rest = new ArrayList<>();
        Path data = Path.of("var/job-scout");
        boolean live = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--data" -> data = Path.of(args[++i]);
                case "--live" -> live = true;
                default -> rest.add(args[i]);
            }
        }
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        JobScout app = new JobScout(Path.of("job-scout.loom"), data, live, out, in);
        String command = rest.isEmpty() ? "story" : rest.get(0);
        switch (command) {
            case "story" -> app.story();
            case "days" -> app.days(rest.size() > 1 ? Integer.parseInt(rest.get(1)) : 7);
            case "today" -> app.today();
            case "status" -> app.status();
            case "notebook" -> app.notebook(rest.subList(1, rest.size()));
            case "outbox" -> app.outbox();
            case "regret" -> app.regret(String.join(" ", rest.subList(1, rest.size())));
            case "reset" -> app.reset();
            default -> app.help();
        }
    }

    // ---- the story ----------------------------------------------------------------------------------------------------

    void story() {
        reset();
        heading("Week 1: the agents are watched, and learn from what you tell them");
        out.println("Scout proposes apply or skip for every opening, but you never see its proposal: you decide blind, so");
        out.println("the ledger can tell whether it would have got it right. Writer drafts every email; you read each one.");
        out.println("When you decide differently, you are asked why, in one line. After each day both agents rewrite their");
        out.println("own notebooks from their record. Nobody approves the notes: they are tested instead (see below).");
        simulate(8, true);
        status();
        disagreements();
        notebooks();

        heading("New notes are tested before they are trusted");
        out.println("Every rewritten notebook is a new agent to Loom: a new record (an epoch). Before the first case under");
        out.println("new notes, Loom replays the cases you already decided under them, reading each run from its journal and");
        out.println("stopping as soon as the agent has proposed: nothing is sent again. The agent keeps only the rung that");
        out.println("replay earns. A sent email can't be taken back, so no email goes out on notes that haven't passed.");
        simulate(30, true, sc -> sc.sentAlone().isPresent());
        status();

        heading("A mistake costs the trust it earned");
        String company = lastSentByAgent();
        out.println("Scout chose a job at " + company + " and Writer sent the application, with nobody looking. Then you remember you interviewed");
        out.println("there six weeks ago and were told to wait six months: one more rule nobody wrote down. You mark it");
        out.println("a mistake (./run.sh regret " + company + "), and the rules in the script do the rest. Rolling a notebook back");
        out.println("would change the notes, not the email: it has gone.");
        regret(company);
        out.println("You also wrote down why, so after the next run the Scout has something to learn from. Its new note is");
        out.println("a new agent at suggest, and it is tested on your past cases before it decides anything: it keeps the");
        out.println("rung the replay earns, never more than it had. Going back to act waits for you, as it always does.");
        simulate(3, false);
        status();
        out.println();
        out.println("Everything is in " + data + ": the outbox (outbox.json, nothing was mailed), the notebooks and every version");
        out.println("of them, the resumes, the run journals and the ledger. Try: ./run.sh notebook | ./run.sh status |");
        out.println("./run.sh outbox | ./run.sh today | weave autonomy status " + data);
    }

    // ---- commands -----------------------------------------------------------------------------------------------------

    void days(int n) {
        simulate(n, true);
        status();
    }

    void today() {
        SimClock clock = new SimClock(start());
        LocalDate day = nextDay();
        out.println("Today is " + DAY.format(day) + " in the example.");
        try (Scout scout = new Scout(script, data, profile(), new SampleWorld(), models(), clock,
                new TerminalYou(in, out, clock), outboxOf(clock))) {
            report(day, scout.runDay(day));
            saveNextDay(day.plusDays(1));
            reflections(scout.reflect());
            for (Scout.Promotion p : scout.openPromotions()) {
                out.print("\n" + p.decision() + " has earned " + p.to() + " for " + p.scope() + " (" + p.why() + "). Approve? (yes/no): ");
                String answer = line();
                out.println("  " + (answer.toLowerCase(Locale.ROOT).startsWith("y")
                        ? scout.approve(p, "approved at the terminal")
                        : scout.reject(p, "not yet")));
            }
        }
    }

    void status() {
        try (Scout scout = scout(new SimulatedYou(new SimClock(start())))) {
            out.println();
            out.println("Where trust stands:");
            for (Map.Entry<String, Map<String, String>> d : scout.standings().entrySet()) {
                for (Map.Entry<String, String> s : d.getValue().entrySet()) {
                    out.printf("  %-6s %-10s %s%n", d.getKey(), s.getKey(), describe(d.getKey(), s.getValue()));
                }
            }
            for (Scout.Promotion p : scout.openPromotions())
                out.println("  waiting for you: " + p.decision() + " " + p.scope() + " to " + p.to());
        }
    }

    void outbox() {
        List<Outbox.Sent> sent = outboxOf().sent();
        if (sent.isEmpty()) out.println("Nothing has gone out yet.");
        for (Outbox.Sent s : sent) {
            out.println();
            out.println(s.reference() + "  " + s.at() + "  to " + s.to());
            out.println("Subject: " + s.subject());
            out.println(s.body().indent(2).stripTrailing());
            out.println("  [attached: " + s.resume() + "]");
        }
    }

    void regret(String company) {
        if (company.isBlank()) {
            out.println("Say which company: ./run.sh regret Ledgerly");
            return;
        }
        try (Scout scout = scout(new SimulatedYou(new SimClock(start())))) {
            for (String line : scout.regret(company, "I interviewed there six weeks ago and was told to wait six months."))
                out.println("  " + line);
        }
    }

    /** {@code notebook}: both notebooks and their versions; {@code notebook rollback Scout 2}: brings a version back. */
    void notebook(List<String> args) {
        if (args.size() == 3 && args.get(0).equals("rollback")) {
            try (Scout scout = scout(new SimulatedYou(new SimClock(start())))) {
                Notebook book = scout.notebook(args.get(1));
                int version = Integer.parseInt(args.get(2));
                String before = book.text();
                book.rollback(version, "you", new SimClock(start()).instant()).ifPresentOrElse(
                        v -> {
                            out.println(args.get(1) + "'s notebook is back to version " + version + " (now version " + v.number() + "):");
                            Notebook.diff(before, book.text()).forEach(l -> out.println("  " + l));
                            out.println("The notes changed, nothing else did: whatever went out under the later notes has gone.");
                            out.println("The next run tests these notes on your past cases before they decide anything.");
                        },
                        () -> out.println(args.get(1) + "'s notebook already reads as version " + version + "."));
            }
            return;
        }
        if (!args.isEmpty()) {
            out.println("./run.sh notebook                     both notebooks and their versions");
            out.println("./run.sh notebook rollback Scout 2    bring version 2 of Scout's notebook back");
            return;
        }
        notebooks();
    }

    void reset() {
        if (Files.exists(data)) {
            try (Stream<Path> all = Files.walk(data)) {
                all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            } catch (IOException e) {
                throw new UncheckedIOException("could not clear " + data, e);
            }
        }
        saveNextDay(firstDay());
    }

    void help() {
        out.println("""
                Job Scout: a daily job-application workflow on llm4j where choosing jobs and sending applications are earned.

                ./run.sh                  the whole story in under a minute: weeks of days with a stand-in for you
                ./run.sh days 7           seven more days, the stand-in answering
                ./run.sh today            one day where you answer every question yourself, at the terminal
                ./run.sh status           where each ladder stands
                ./run.sh notebook         what each agent has written in its notebook, and every version
                ./run.sh notebook rollback Scout 2   bring back an earlier version of a notebook
                ./run.sh outbox           every application that went out (to a file: nothing is ever mailed)
                ./run.sh regret Ledgerly  mark the last application to a company as a mistake
                ./run.sh reset            start again

                --data DIR   where everything is kept (default var/job-scout)
                --live       use the script's real models (Ollama by default) instead of the stand-ins
                """);
    }

    // ---- helpers ------------------------------------------------------------------------------------------------------

    private void simulate(int n, boolean approve) {
        simulate(n, approve, null);
    }

    /**
     * Runs days with the stand-in answering, until {@code n} days have passed or {@code until} says stop. Prints each
     * day, every change of a ladder with the reason the ledger gives, and what each agent changed in its notebook.
     */
    private void simulate(int n, boolean approve, java.util.function.Predicate<Scout> until) {
        SimClock clock = new SimClock(start());
        SimulatedYou you = new SimulatedYou(clock);
        try (Scout scout = new Scout(script, data, profile(), new SampleWorld(), models(), clock, you, outboxOf(clock))) {
            for (int i = 0; i < n; i++) {
                LocalDate day = nextDay();
                Map<String, Map<String, LevelLog.Standing>> before = scout.standingDetails();
                report(day, scout.runDay(day));
                you.drain();
                saveNextDay(day.plusDays(1));
                changes(before, scout.standingDetails());
                reflections(scout.reflect());
                if (approve) {
                    for (Scout.Promotion p : scout.openPromotions()) {
                        Map<String, Map<String, LevelLog.Standing>> was = scout.standingDetails();
                        out.println("    ? " + p.decision() + " (" + p.scope() + ") has earned " + p.to() + ": " + p.why());
                        out.println("      You look at the record and approve it.");
                        scout.approve(p, "the record supports it");
                        changes(was, scout.standingDetails());
                    }
                }
                if (until != null && until.test(scout)) return;
            }
        }
    }

    private void changes(Map<String, Map<String, LevelLog.Standing>> before, Map<String, Map<String, LevelLog.Standing>> after) {
        for (Map.Entry<String, Map<String, LevelLog.Standing>> d : after.entrySet()) {
            for (Map.Entry<String, LevelLog.Standing> e : d.getValue().entrySet()) {
                LevelLog.Standing was = before.getOrDefault(d.getKey(), Map.of()).get(e.getKey());
                LevelLog.Standing now = e.getValue();
                if (was == null || was.version() == now.version()) continue;
                String arrow = was.rungName().equals(now.rungName()) ? now.rungName() : was.rungName() + " -> " + now.rungName();
                String epoch = was.epoch() == now.epoch() ? "" : " (a new record: epoch " + now.epoch() + ")";
                out.println("    * " + d.getKey() + " (" + e.getKey() + "): " + arrow + epoch + ". " + now.reason());
            }
        }
    }

    private void reflections(Map<String, Reflection.Result> results) {
        for (Map.Entry<String, Reflection.Result> r : results.entrySet()) {
            Reflection.Result result = r.getValue();
            if (result.refused() != null) out.println("    ✎ " + r.getKey() + "'s rewrite was not kept: " + result.refused());
            if (!result.changed()) continue;
            out.println("    ✎ " + r.getKey() + " rewrote its notebook (version " + result.version().orElseThrow().number()
                    + "); from the next run it is a new agent, tested first on your past cases:");
            for (String line : result.diff()) if (!line.equals("+ ") && !line.equals("- ")) out.println("        " + line);
        }
    }

    private void notebooks() {
        try (Scout scout = scout(new SimulatedYou(new SimClock(start())))) {
            for (String agent : Scout.LEARNERS) {
                Notebook book = scout.notebook(agent);
                out.println();
                out.println(agent + "'s notebook (" + book.history().size() + " versions, in " + book.file() + "):");
                String text = book.text();
                out.println(text.isBlank() ? "  (empty)" : text.strip().indent(2).stripTrailing());
            }
        }
    }

    private void report(LocalDate day, List<Scout.Line> lines) {
        out.println();
        out.println(DAY.format(day) + ": " + lines.size() + " openings");
        for (Scout.Line l : lines) {
            String who;
            if (l.you() == null) who = "agent decided " + l.agent();
            else if (l.rung().equals("watch") || l.rung().equals("blind check")) who = "agent would say " + l.agent() + ", you said " + l.you()
                    + (l.agent().equals(l.you()) ? "" : "   ✗ disagree");
            else who = "agent proposed " + l.agent() + ", you said " + l.you();
            out.printf("  %-14s %-36s [%s, %s] %s%s%n", l.company(), l.title(), l.source(), l.rung(), who,
                    l.send().isEmpty() ? "" : "; " + l.send());
        }
    }

    private void disagreements() {
        try (Scout scout = scout(new SimulatedYou(new SimClock(start())))) {
            out.println();
            out.println("Where Scout and you disagreed (from the ledger):");
            for (LCase c : scout.cases("Apply")) {
                if (c.responseChoice() == null || c.proposalChoice() == null || c.proposalChoice().equals(c.responseChoice())) continue;
                out.printf("  %-14s %-36s it said %-5s you said %-5s  (%s)%n", c.fields().get("company"), c.fields().get("title"),
                        c.proposalChoice(), c.responseChoice(), shorten(c.fields().getOrDefault("details", "")));
            }
            long edited = scout.cases("Send").stream().filter(c -> "edit".equals(c.responseKind())).count();
            out.println("  and you rewrote " + edited + " of " + scout.cases("Send").size() + " emails before they went.");
        }
    }

    private String describe(String decision, String rung) {
        return switch (rung) {
            case "watch" -> "watch    (it proposes in silence; you decide every case blind)";
            case "suggest" -> "suggest  (you see its proposal and confirm or overrule; some cases still go to you blind)";
            case "act" -> "act      (it decides on its own; a sample still goes to you blind)";
            case "review" -> "review   (you read every email before it goes)";
            case "send" -> "send     (it sends on its own; recruiter replies still come to you)";
            default -> rung;
        };
    }

    /** The company of the last application that went out with nobody looking. */
    private String lastSentByAgent() {
        try (Scout scout = scout(new SimulatedYou(new SimClock(start())))) {
            return scout.sentAlone().map(c -> c.fields().get("company")).orElse("Ledgerly");
        }
    }

    private static String shorten(String s) {
        return s.length() > 60 ? s.substring(0, 57) + "..." : s;
    }

    private static String companyOf(Outbox.Sent s) {
        String subject = s.subject();
        int at = subject.lastIndexOf(" at ");
        return at < 0 ? subject : subject.substring(at + 4);
    }

    private void heading(String text) {
        out.println();
        out.println("═".repeat(Math.min(110, text.length() + 4)));
        out.println("  " + text);
        out.println("═".repeat(Math.min(110, text.length() + 4)));
    }

    private Scout scout(HumanInterface you) {
        SimClock clock = new SimClock(start());
        return new Scout(script, data, profile(), new SampleWorld(), models(), clock, you, outboxOf(clock));
    }

    private Outbox outboxOf() {
        return outboxOf(new SimClock(start()));
    }

    private Outbox outboxOf(SimClock clock) {
        return new FileOutbox(data.resolve("outbox.json"), clock);
    }

    private LLMClientFactory models() {
        return live ? new DefaultLLMClientFactory() : new StandInModels();
    }

    private Profile profile() {
        return Profile.read(Path.of("data/master-profile.json"));
    }

    /** The example's first day: 40 days ago, so a whole story stays in the past of the real clock. */
    static LocalDate firstDay() {
        return LocalDate.now(ZoneOffset.UTC).minusDays(40);
    }

    private java.time.Instant start() {
        return nextDay().atTime(9, 0).toInstant(ZoneOffset.UTC);
    }

    private LocalDate nextDay() {
        Path f = data.resolve("next-day.txt");
        try {
            return Files.exists(f) ? LocalDate.parse(Files.readString(f).strip()) : firstDay();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void saveNextDay(LocalDate day) {
        try {
            Files.createDirectories(data);
            Files.writeString(data.resolve("next-day.txt"), day.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String line() {
        try {
            String l = in.readLine();
            return l == null ? "" : l.strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
