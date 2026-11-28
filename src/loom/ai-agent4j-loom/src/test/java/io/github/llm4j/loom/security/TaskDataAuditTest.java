package io.github.llm4j.loom.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.parser.LoomParser;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Content a task fetched from outside is untrusted to the agent it is written into, as a tool's
 * result is: an agent given it that also reaches private data and can send is the lethal trifecta
 * (FRAMEWORK_GAPS G14 of the Injection Weather example). A task can say its result is the program's
 * own; a task the audit cannot see counts as outside.
 */
class TaskDataAuditTest {

    private static String script(String task, String payload) {
        return """
                tool Notes { use: file  root: "notes"  mode: read }
                tool Post { use: webhook  url: env.HOOK  format: json }
                agent Helper { model: "gemini-2.5-flash"  system: "Summarise and post."  tools: [Notes, Post] }
                workflow Main() {
                    run %s() -> feed
                    %s
                    return r
                }
                """.formatted(task, payload);
    }

    private static AuditReport audit(String source) {
        return SecurityAudit.audit(new LoomParser(new Lexer(source).tokenize()).parseScript(), "w.loom");
    }

    private static SecurityAudit.AgentProfile helper(AuditReport r) {
        return r.agents().stream().filter(p -> p.agent().equals("Helper")).findFirst().orElseThrow();
    }

    @Test
    void anUnknownTasksResultInAnAgentsTaskCompletesTheTrifecta() {
        AuditReport r = audit(script("FetchFeeds", "delegate \"Summarise {feed.items} and post it\" to Helper -> r"));

        assertThat(helper(r).untrusted()).containsExactly("data from task FetchFeeds");
        assertThat(helper(r).trifecta()).isTrue();
        assertThat(r.findings()).anySatisfy(f -> {
            assertThat(f.rule()).isEqualTo("LA01");
            assertThat(f.severity()).isEqualTo(Severity.HIGH);
        });
    }

    @Test
    void aTaskThatChangesThingsHandsOnOutsideContentToo() {
        assertThat(helper(audit(script("IssueRefund", "delegate \"Report {feed}\" to Helper -> r"))).untrusted())
                .containsExactly("data from task IssueRefund");
    }

    @Test
    void aPureTasksResultIsTheProgramsOwn() {
        assertThat(helper(audit(script("RefundPolicy", "delegate \"Explain {feed.reason}\" to Helper -> r"))).untrusted()).isEmpty();
    }

    @Test
    void aResultTheAgentIsNeverGivenDoesNotCount() {
        assertThat(helper(audit(script("FetchFeeds", "delegate \"Write the summary\" to Helper -> r"))).untrusted()).isEmpty();
    }

    @Test
    void aHandoffAndABroadcastHandTheDataOnLikeADelegate() {
        assertThat(helper(audit(script("FetchFeeds", "handoff \"Summarise {feed}\" to Helper\n    set r = \"x\""))).untrusted()).isNotEmpty();
        assertThat(helper(audit(script("FetchFeeds", "broadcast \"Summarise {feed}\" to [Helper] -> r"))).untrusted()).isNotEmpty();
    }

    /** Reads, but only the program's own rules. */
    public static final class LocalRules implements Task {
        @Override
        public String getName() {
            return "LocalRules";
        }

        @Override
        public TaskEffect effect() {
            return TaskEffect.READS;
        }

        @Override
        public boolean returnsOutsideContent() {
            return false;
        }

        @Override
        public TaskResult run(TaskContext context) {
            return TaskResult.ok();
        }
    }

    @Test
    void aTaskOnTheClassPathCanSayItsResultIsTheProgramsOwn(@TempDir Path dir) throws Exception {
        Path services = Files.createDirectories(dir.resolve("META-INF/services"));
        Files.writeString(services.resolve(Task.class.getName()), LocalRules.class.getName() + "\n");
        ClassLoader before = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.toUri().toURL()}, getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(loader);
            assertThat(helper(audit(script("LocalRules", "delegate \"Apply {feed}\" to Helper -> r"))).untrusted()).isEmpty();
        } finally {
            Thread.currentThread().setContextClassLoader(before);
        }
    }

    @Test
    void byDefaultOnlyAPureTaskReturnsNoOutsideContent() {
        Task reads = Task.reads("R", c -> TaskResult.ok());
        Task pure = Task.pure("P", c -> TaskResult.ok());

        assertThat(reads.returnsOutsideContent()).isTrue();
        assertThat(pure.returnsOutsideContent()).isFalse();
    }

    @Test
    void anItemOfAListATaskReturnedCarriesItsContent() {
        String loop = "for each item in feed.items max 5 {\n        delegate \"Summarise {item.text}\" to Helper -> r\n    }";

        assertThat(helper(audit(script("FetchFeeds", loop))).untrusted()).containsExactly("data from task FetchFeeds");
        assertThat(helper(audit(script("RefundPolicy", loop))).untrusted()).isEmpty();
    }

    @Test
    void aCopyOfATasksResultCarriesItsContent() {
        assertThat(helper(audit(script("FetchFeeds", "set body = feed.items\n    delegate \"Summarise {body}\" to Helper -> r"))).untrusted())
                .containsExactly("data from task FetchFeeds");
        assertThat(helper(audit(script("FetchFeeds", "set note = \"From {feed.title}\"\n    set again = note\n    delegate \"{again}\" to Helper -> r"))).untrusted())
                .containsExactly("data from task FetchFeeds");
        assertThat(helper(audit(script("FetchFeeds", "set fixed = \"feed\"\n    delegate \"{fixed}\" to Helper -> r"))).untrusted()).as("the word feed is not the variable").isEmpty();
        assertThat(helper(audit(script("FetchFeeds", "set wrapped = { body: feed.items }\n    delegate \"{wrapped}\" to Helper -> r"))).untrusted()).isNotEmpty();
    }
}
