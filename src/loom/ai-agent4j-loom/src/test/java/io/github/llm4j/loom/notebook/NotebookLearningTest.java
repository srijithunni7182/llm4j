package io.github.llm4j.loom.notebook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.LLMClient;
import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskRegistry;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.autonomy.FileLedger;
import io.github.llm4j.loom.autonomy.MutableClock;
import io.github.llm4j.loom.autonomy.Rec;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.loom.execution.LoomLoader;
import io.github.llm4j.loom.execution.ToolRegistry;
import io.github.llm4j.loom.host.LoomHost;
import io.github.llm4j.loom.host.Persistence;
import io.github.llm4j.loom.host.RunOutcome;
import io.github.llm4j.loom.host.RunRequest;
import io.github.llm4j.loom.ladder.LadderEngine;
import io.github.llm4j.loom.ladder.LadderPolicy;
import io.github.llm4j.loom.ladder.LevelLog;
import io.github.llm4j.loom.runtime.HumanInterface;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An agent learns from what a person says when they decide differently, keeps the lesson in its own
 * notebook, and is tested on recorded cases before any case is decided under new notes. A refund
 * that has been paid stays paid, so the test is on the payments: a replay never pays again, and
 * notes that would get past decisions wrong lose the agent its rung before it pays anything alone.
 */
class NotebookLearningTest {

    static final String SCRIPT =
            """
            agent Triager {
                model: "m"
                system: "You are Triager."
                output_schema: { choice: string, reasoning: string, confidence: number }
                notebook { file: "notes/triager.md"  shows: "tier" }
            }
            measure agrees(c) = c.response.choice == c.proposal.choice
            ladder L {
                rung watch { mode: blind }
                rung act { mode: autonomous  climb when history.count >= 4 and history.rate(agrees) >= 0.9 }
                climbing is automatic
            }
            decision Refund {
                proposed by: Triager
                choices: approve, reject
                group cases by: tier
                remember: amount, tier
                ask: lead
                ladder: L
                when the agent changes: test it on past cases
            }
            workflow Triage(amount, tier) {
                decide Refund -> verdict
                alt (verdict == "approve") {
                    run Pay(amount = amount) -> paid
                }
                return { verdict: verdict }
            }
            """;

    @TempDir Path dir;

    final MutableClock clock = new MutableClock(Instant.parse("2026-12-01T09:00:00Z"));
    final AtomicInteger paid = new AtomicInteger();
    final List<String> asked = Collections.synchronizedList(new ArrayList<>());
    final List<String> prompts = Collections.synchronizedList(new ArrayList<>());

    /** What the notebook model answers when the agent rewrites its notes. */
    volatile String rewrite = "";

    LoomScript script;
    Path scriptFile;
    LoomHost host;
    int runs;

    @BeforeEach
    void setUp() throws Exception {
        scriptFile = Files.writeString(dir.resolve("refunds.loom"), SCRIPT);
        script = new LoomLoader().load(scriptFile.toString());
        host =
                LoomHost.builder(script, new ToolRegistry(), models())
                        .persistence(Persistence.file(dir.resolve("store")))
                        .scriptFile(scriptFile)
                        .clock(clock)
                        .notebooks(dir.resolve("store"))
                        .replayPastCases(true)
                        .humanInterface(person())
                        .taskRegistry(new TaskRegistry().register(new Pay()))
                        .build();
    }

    @Test
    void theAgentLearnsWhyAndKeepsItsRungOnlyAsFarAsTheReplayOfRecordedCasesEarns() {
        // the person rejects every refund over 100 and says why; the agent approves everything
        for (int amount : new int[] {50, 150, 60, 250}) refund(amount);
        assertThat(asked).anyMatch(q -> q.contains("Why?"));
        assertThat(becauses())
                .containsExactly(
                        "Refunds over 100 need a manager.", "Refunds over 100 need a manager.");

        Meter meter =
                Meter.of(
                        script,
                        triager(),
                        new FileLedger(dir.resolve("store/autonomy")),
                        clock,
                        null);
        assertThat(meter.text())
                .contains("rung watch")
                .contains("tier gold: you proposed approve; the person chose reject.")
                .contains("They said: \"Refunds over 100 need a manager.\"")
                .doesNotContain("amount");

        rewrite = "# Notes\n- Reject refunds over 100: they need a manager.\n";
        Reflection.Result first = host.reflect("Triager");
        assertThat(first.changed()).isTrue();
        assertThat(first.diff()).contains("+ - Reject refunds over 100: they need a manager.");
        assertThat(host.notebook("Triager").history()).hasSize(1);

        // the next run is a new agent: replayed on the recorded cases before its first case
        refund(70);
        assertThat(prompts.get(prompts.size() - 1))
                .contains("## Your notebook")
                .contains("Reject refunds over 100");
        LevelLog.Standing afterNotes = standing();
        assertThat(afterNotes.epoch()).isEqualTo(2);
        assertThat(afterNotes.reason()).contains("test it on past cases: replay");

        for (int amount : new int[] {30, 300, 40, 400}) refund(amount);
        assertThat(standing().rungName()).isEqualTo("act");

        // a rewrite that would get past decisions wrong: tested before it decides anything alone
        rewrite = "# Notes\n- Approve everything.\n";
        assertThat(host.reflect("Triager").changed()).isTrue();
        int paidBefore = paid.get();
        int askedBefore = asked.size();
        refund(500);
        LevelLog.Standing afterBadNotes = standing();
        assertThat(afterBadNotes.epoch()).isEqualTo(3);
        assertThat(afterBadNotes.rungName())
                .as(
                        "the replay shows the new notes disagree with recorded decisions: "
                                + afterBadNotes.reason())
                .isEqualTo("watch");
        assertThat(asked.size())
                .as("the person decides the refund, not the agent")
                .isGreaterThan(askedBefore);
        assertThat(paid.get())
                .as("the person rejected it, and the replay paid nothing")
                .isEqualTo(paidBefore);

        // rolling back changes the notes, not what was paid: it is a new version, tested like any
        // other
        Notebook book = host.notebook("Triager");
        assertThat(book.rollback(1, "lead", clock.instant())).isPresent();
        assertThat(book.text()).contains("Reject refunds over 100");
        assertThat(book.history())
                .extracting(Notebook.Version::kind)
                .containsExactly(
                        Notebook.Kind.REFLECTION, Notebook.Kind.REFLECTION, Notebook.Kind.ROLLBACK);
        int paidAtRollback = paid.get();
        refund(20);
        assertThat(standing().epoch()).isEqualTo(4);
        assertThat(standing().rungName())
                .as("never more than the agent before it had")
                .isEqualTo("watch");
        assertThat(paid.get()).isEqualTo(paidAtRollback + 1);
    }

    @Test
    void anAgreeingAnswerIsNotAskedWhyAndAnEmptyWhyIsNotKept() {
        refund(50); // the person agrees: nothing more is asked
        assertThat(asked).noneMatch(q -> q.contains("Why?"));
        silentPerson = true;
        refund(150); // they disagree and say nothing
        assertThat(asked).anyMatch(q -> q.contains("Why?"));
        assertThat(becauses()).isEmpty();
    }

    @Test
    void aRewriteOverTheBoundIsRefusedAndAnUnchangedOneWritesNoVersion() {
        refund(150);
        rewrite = "x".repeat(4 * 3000 + 8);
        Reflection.Result tooLong = host.reflect("Triager");
        assertThat(tooLong.changed()).isFalse();
        assertThat(tooLong.refused()).contains("over the bound of 3000");
        rewrite = "";
        assertThat(host.reflect("Triager").refused()).isEqualTo("the reply held no notes");
        assertThat(host.notebook("Triager").history()).isEmpty();
    }

    @Test
    void aHostThatReplaysNeedsFilePersistenceAndTheScriptFile() {
        assertThatThrownBy(
                        () ->
                                LoomHost.builder(script, new ToolRegistry(), models())
                                        .replayPastCases(true)
                                        .build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("replayPastCases needs file persistence");
        assertThatThrownBy(
                        () ->
                                LoomHost.builder(script, new ToolRegistry(), models())
                                        .persistence(Persistence.file(dir.resolve("other")))
                                        .replayPastCases(true)
                                        .build())
                .hasMessageContaining("the script file (scriptFile)");
        assertThatThrownBy(() -> host.notebook("Nobody"))
                .hasMessageContaining("no agent named Nobody");
    }

    @Test
    void notesAreKeptBesideTheScriptWhenTheHostNamesNoNotebookFolder() throws Exception {
        LoomHost beside =
                LoomHost.builder(script, new ToolRegistry(), models())
                        .persistence(Persistence.file(dir.resolve("beside")))
                        .baseDir(dir)
                        .build();
        beside.notebook("Triager")
                .write("- a note\n", Notebook.Kind.EDIT, "by hand", clock.instant());
        assertThat(Files.readString(dir.resolve("notes/triager.md"))).isEqualTo("- a note\n");

        LoomHost here =
                LoomHost.builder(script, new ToolRegistry(), models())
                        .persistence(Persistence.file(dir.resolve("here")))
                        .build();
        assertThat(here.notebook("Triager").history()).isNotNull();
    }

    @Test
    void anAgentRewritesItsNotesWithTheModelItsNotebookNames() throws Exception {
        Path file = Files.writeString(dir.resolve("small.loom"), SCRIPT.replace(
                "shows: \"tier\" }", "shows: \"tier\"  reflect_with: \"small\" }"));
        LoomScript withSmall = new LoomLoader().load(file.toString());
        List<String> created = Collections.synchronizedList(new ArrayList<>());
        LLMClientFactory counting =
                model -> {
                    created.add(model);
                    return models().createClient(model);
                };
        LoomHost small =
                LoomHost.builder(withSmall, new ToolRegistry(), counting)
                        .persistence(Persistence.file(dir.resolve("small-store")))
                        .notebooks(dir.resolve("small-store"))
                        .clock(clock)
                        .build();
        rewrite = "- Be careful.\n";
        assertThat(small.reflect("Triager").changed()).isTrue();
        assertThat(created).contains("small");
    }

    // ---- the world
    // ----------------------------------------------------------------------------------------------

    volatile boolean silentPerson;

    private void refund(int amount) {
        clock.advance(Duration.ofHours(1));
        RunOutcome outcome =
                host.run(
                        RunRequest.of(
                                        "Triage",
                                        Map.of("amount", String.valueOf(amount), "tier", "gold"))
                                .withRunId("refund-" + runs++));
        assertThat(outcome).isInstanceOf(RunOutcome.Completed.class);
    }

    private io.github.llm4j.loom.ast.AgentDef triager() {
        return script.getAgents().get(0);
    }

    private LevelLog.Standing standing() {
        return new LadderEngine(
                        LadderPolicy.of(script, script.getDecisions().get(0)),
                        new FileLedger(dir.resolve("store/autonomy")),
                        clock)
                .log()
                .current("gold")
                .orElseThrow();
    }

    private List<String> becauses() {
        return new FileLedger(dir.resolve("store/autonomy"))
                .recordsOfKind("Refund", Rec.RESPONDED).stream()
                        .map(r -> r.str("because"))
                        .filter(b -> b != null)
                        .toList();
    }

    private static final Pattern AMOUNT = Pattern.compile("(?m)^amount = (\\d+)$");

    private static int amountIn(String text) {
        Matcher m = AMOUNT.matcher(text);
        int found = -1;
        while (m.find()) found = Integer.parseInt(m.group(1));
        return found;
    }

    private HumanInterface person() {
        return new HumanInterface() {
            @Override
            public String promptHuman(String message) {
                return promptHuman("", message, Hints.none());
            }

            @Override
            public String promptHuman(String stepId, String message, Hints hints) {
                asked.add(message);
                clock.advance(Duration.ofMinutes(1));
                if (message.contains("Why?"))
                    return silentPerson ? "" : "Refunds over 100 need a manager.";
                return amountIn(message) > 100 ? "reject" : "approve";
            }
        };
    }

    private LLMClientFactory models() {
        return model ->
                new LLMClient() {
                    @Override
                    public LLMResponse chat(LLMRequest request) {
                        String system = request.getMessages().get(0).getContent();
                        if (system.startsWith("You keep this notebook for the agent Triager."))
                            return LLMResponse.builder().content(rewrite).model("m").build();
                        prompts.add(system);
                        String task =
                                request.getMessages()
                                        .get(request.getMessages().size() - 1)
                                        .getContent();
                        boolean strict = system.contains("Reject refunds over 100");
                        String choice = strict && amountIn(task) > 100 ? "reject" : "approve";
                        return LLMResponse.builder()
                                .content(
                                        "```json\n{\"choice\": \""
                                                + choice
                                                + "\", \"reasoning\": \"r\", \"confidence\": 0.9}\n```")
                                .model("m")
                                .build();
                    }

                    @Override
                    public Stream<LLMResponse> chatStream(LLMRequest request) {
                        return Stream.of(chat(request));
                    }
                };
    }

    /** Pays a refund: an effect that can't be taken back, counted. */
    final class Pay implements Task {
        @Override
        public String getName() {
            return "Pay";
        }

        @Override
        public String getDescription() {
            return "Pays a refund.";
        }

        @Override
        public TaskResult run(TaskContext context) {
            paid.incrementAndGet();
            return TaskResult.ok().withValue("paid");
        }
    }
}
