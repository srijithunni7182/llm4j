package io.github.llm4j.examples.jobscout;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The plain-code steps: what they guarantee whatever a model says. */
class TasksTest {

    @TempDir Path dir;

    private final Profile profile = Profile.read(Path.of("data/master-profile.json"));

    @Test
    void aResumeIsBuiltOnlyFromFactsInTheMasterData() throws Exception {
        BuildResume build = new BuildResume(profile, dir);
        TaskResult ok = build.run(TaskContext.of(Map.of("job_id", "j-1", "title", "Senior Java Engineer", "company", "Ledgerly",
                "fact_ids", "ach-latency, ach-kafka, skill-java, ach-api"), Map.of()));
        assertThat(ok.outcome()).isEqualTo("ok");
        String resume = Files.readString(Path.of(String.valueOf(ok.data().get("path"))));
        assertThat(resume).contains("Cut checkout API latency from 900 ms to 180 ms")
                .contains("Senior Software Engineer, Lumen Retail") // roles always go in
                .contains("B.Tech in Computer Science")
                .doesNotContain("Mentored six engineers"); // not picked
        for (String line : resume.lines().filter(l -> l.startsWith("- ")).toList()) {
            assertThat(profile.facts()).anyMatch(f -> f.text().equals(line.substring(2)));
        }
    }

    @Test
    void aFactThatIsNotInTheMasterDataRefusesTheWholeResume() {
        TaskResult refused = new BuildResume(profile, dir).run(TaskContext.of(Map.of("job_id", "j-2", "title", "t", "company", "c",
                "fact_ids", "ach-latency, ach-kafka, ach-ten-years-of-rust"), Map.of()));
        assertThat(refused.outcome()).isEqualTo("rejected");
        assertThat(refused.reason()).contains("ach-ten-years-of-rust");
        assertThat(dir.resolve("j-2.md")).doesNotExist();
    }

    @Test
    void anEmailMustNameTheJobAndClaimNoNumberTheMasterDataLacks() {
        CheckEmail check = new CheckEmail(profile);
        String good = "Hello,\n\nI am applying for the Staff Engineer role at Ledgerly. I cut checkout latency from 900 ms to 180 ms.\n\nAsha";
        assertThat(check.run(args("Ledgerly", "Staff Engineer", good)).outcome()).isEqualTo("ok");
        assertThat(check.run(args("Kitepay", "Staff Engineer", good)).reason()).contains("does not name Kitepay");
        String inflated = good.replace("about", "").replace("180 ms", "18 ms");
        assertThat(check.run(args("Ledgerly", "Staff Engineer", inflated)).reason()).contains("\"18\"");
    }

    private static TaskContext args(String company, String title, String body) {
        return TaskContext.of(Map.of("company", company, "title", title, "body", body, "job_id", "j"), Map.of());
    }

    @Test
    void theDaysMailIsReadByCodeAndOnlyJobLinksAreFollowed() {
        SampleWorld world = new SampleWorld();
        LocalDate day = LocalDate.of(2026, 12, 3); // the 3rd: a newsletter arrives too
        TaskResult found = new CollectOpenings(world, profile).run(TaskContext.of(Map.of("day", day.toString()), Map.of()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> openings = (List<Map<String, Object>>) found.data().get("openings");
        assertThat(openings).hasSize(world.openings(day).size());
        assertThat(world.arrivedOn(day)).anyMatch(m -> m.subject().equals("This week in Java"));
        assertThat(openings).allSatisfy(o -> assertThat((Integer) o.get("fit")).isBetween(0, 100));
    }

    @Test
    void theOutboxSendsOncePerKey() {
        FileOutbox outbox = new FileOutbox(dir.resolve("outbox.json"), java.time.Clock.systemUTC());
        Outbox.Sent first = outbox.send("k1", "careers@ledgerly.example", "s", "b", "r.md");
        Outbox.Sent again = outbox.send("k1", "careers@ledgerly.example", "s", "b", "r.md");
        assertThat(again).isEqualTo(first);
        assertThat(outbox.sent()).hasSize(1);
    }
}
