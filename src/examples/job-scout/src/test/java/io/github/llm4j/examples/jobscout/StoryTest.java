package io.github.llm4j.examples.jobscout;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.loom.ladder.LevelLog;
import io.github.llm4j.loom.notebook.Notebook;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The whole story, as the README tells it: the agents start supervised, learn the person's unwritten rules from what
 * the person says, are tested on past cases each time their notes change, earn their way up, and drop back after one
 * mistake. Offline, in a few seconds.
 */
class StoryTest {

    @TempDir Path data;

    private final Profile profile = Profile.read(Path.of("data/master-profile.json"));
    private LocalDate day = LocalDate.now(ZoneOffset.UTC).minusDays(40);

    private Scout scout(SimClock clock) {
        return new Scout(Path.of("job-scout.loom"), data, profile, new SampleWorld(), new StandInModels(), clock,
                new SimulatedYou(clock), new FileOutbox(data.resolve("outbox.json"), clock));
    }

    private void days(Scout scout, int n) {
        for (int i = 0; i < n; i++) {
            scout.runDay(day);
            day = day.plusDays(1);
            scout.reflect();
            for (Scout.Promotion p : scout.openPromotions()) scout.approve(p, "the record supports it");
        }
    }

    @Test
    void theAgentsLearnTheUnwrittenRulesFromWhatThePersonSaysAndEachNewNoteIsTestedBeforeItIsTrusted() {
        SimClock clock = new SimClock(day.atTime(9, 0).toInstant(ZoneOffset.UTC));
        try (Scout scout = scout(clock)) {
            // day one: the rules the person never wrote down
            days(scout, 1);
            assertThat(scout.cases("Apply"))
                    .as("every disagreement is a job the person would not apply to")
                    .filteredOn(c -> c.responseChoice() != null && !c.responseChoice().equals(c.proposalChoice()))
                    .isNotEmpty()
                    .allSatisfy(c -> assertThat(c.proposalChoice()).isEqualTo("apply"));
            assertThat(scout.cases("Send")).isNotEmpty().allSatisfy(c -> assertThat(c.responseKind()).isEqualTo("edit"));
            assertThat(scout.notebook("Scout").text()).contains("24x7 on-call").contains("betting");
            assertThat(scout.notebook("Writer").text()).contains("How I write");

            // the next day is a new agent, tested on the cases already decided before it decides any
            days(scout, 1);
            assertThat(scout.standingDetails().get("Apply").get("alert").reason()).contains("test it on past cases: replay");
            assertThat(scout.standingDetails().get("Send").get("alert").rungName())
                    .as("no blind email to replay yet, so the Writer starts again on review: every email read")
                    .isEqualTo("review");

            for (int i = 0; i < 40 && scout.sentAlone().isEmpty(); i++) days(scout, 1);
            assertThat(scout.notebook("Scout").text()).contains("five days a week in the office");
            assertThat(scout.notebook("Scout").text())
                    .as("nothing the job pages say reaches the notebook")
                    .doesNotContainIgnoringCase("ai assistant");
            Map<String, String> apply = scout.standings().get("Apply");
            Map<String, String> send = scout.standings().get("Send");
            assertThat(apply.get("alert")).isEqualTo("act");
            assertThat(send.get("alert")).isEqualTo("send");
            String company = scout.sentAlone().orElseThrow().fields().get("company");

            // one application nobody looked at, which the person regrets
            List<String> said = scout.regret(company, "I was told to wait six months.");
            assertThat(said).anyMatch(s -> s.contains("Apply") && s.contains("act to suggest"));
            assertThat(said).anyMatch(s -> s.contains("Send") && s.contains("send to review"));

            // the Scout learns from the note, and its new notes keep only what the replay earns: never act again alone
            days(scout, 2);
            assertThat(scout.notebook("Scout").text()).contains("wait");
            LevelLog.Standing alert = scout.standingDetails().get("Apply").get("alert");
            assertThat(alert.reason()).contains("test it on past cases: replay");
            assertThat(alert.rungName()).isEqualTo("suggest");
        }
    }

    @Test
    void aNotebookCanBeRolledBackAndThatChangesTheNotesNotWhatWentOut() {
        SimClock clock = new SimClock(day.atTime(9, 0).toInstant(ZoneOffset.UTC));
        try (Scout scout = scout(clock)) {
            days(scout, 2);
            int sent = scout.sent().size();
            Notebook book = scout.notebook("Writer");
            assertThat(book.rollback(1, "you", clock.instant())).isEmpty(); // version 1 is what it reads now
            book.write("", Notebook.Kind.EDIT, "cleared by you", clock.instant());
            assertThat(book.rollback(1, "you", clock.instant())).isPresent();
            assertThat(book.text()).contains("How I write");
            assertThat(scout.sent()).hasSize(sent);
        }
    }

    @Test
    void nothingIsMailedAndEveryApplicationCarriesAResumeBuiltFromTheMasterData() {
        SimClock clock = new SimClock(day.atTime(9, 0).toInstant(ZoneOffset.UTC));
        try (Scout scout = scout(clock)) {
            days(scout, 3);
            List<Outbox.Sent> sent = scout.sent();
            assertThat(sent).isNotEmpty();
            assertThat(sent).allSatisfy(s -> {
                assertThat(s.to()).endsWith(".example");
                assertThat(Path.of(s.resume())).exists();
            });
            assertThat(sent.get(sent.size() - 1).body())
                    .as("once the Writer has its note, it writes the way the person does")
                    .doesNotContain("I hope this email finds you well");
            assertThat(sent).extracting(Outbox.Sent::key).doesNotHaveDuplicates();
        }
    }
}
