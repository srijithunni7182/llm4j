package io.github.llm4j.examples.jobscout;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The whole story, as the README tells it: the agents start supervised, stall while the person's rules are unwritten,
 * earn their way up once the rules are written down, and drop back after one mistake. Offline, in a few seconds.
 */
class StoryTest {

    @TempDir Path data;

    private final Profile profile = Profile.read(Path.of("data/master-profile.json"));
    private LocalDate day = LocalDate.now(ZoneOffset.UTC).minusDays(40);

    private Scout scout(String prompts, SimClock clock) {
        return new Scout(Path.of("job-scout.loom"), data, profile, new SampleWorld(), new StandInModels(), clock,
                new SimulatedYou(clock), new FileOutbox(data.resolve("outbox.json"), clock), prompts);
    }

    private void days(Scout scout, int n) {
        for (int i = 0; i < n; i++) {
            scout.runDay(day);
            day = day.plusDays(1);
            for (Scout.Promotion p : scout.openPromotions()) scout.approve(p, "the record supports it");
        }
    }

    @Test
    void trustIsEarnedOnlyOnceTheUnwrittenRulesAreWrittenDownAndOneMistakeCostsIt() {
        SimClock clock = new SimClock(day.atTime(9, 0).toInstant(ZoneOffset.UTC));

        // week one: the rules the person never wrote down keep the agents watched
        try (Scout scout = scout("v1", clock)) {
            days(scout, 8);
            assertThat(scout.standings().get("Apply")).containsValues("watch").doesNotContainValue("act");
            assertThat(scout.standings().get("Send")).doesNotContainValue("send");
            assertThat(scout.cases("Apply"))
                    .as("every disagreement is a job the person would not apply to")
                    .filteredOn(c -> c.responseChoice() != null && !c.responseChoice().equals(c.proposalChoice()))
                    .isNotEmpty()
                    .allSatisfy(c -> assertThat(c.proposalChoice()).isEqualTo("apply"));
            assertThat(scout.cases("Send")).isNotEmpty().allSatisfy(c -> assertThat(c.responseKind()).isEqualTo("edit"));
        }

        // the rules written down: a new agent, a new record, and this time it climbs
        try (Scout scout = scout("v2", clock)) {
            for (int i = 0; i < 30 && scout.sentAlone().isEmpty(); i++) days(scout, 1);
            Map<String, String> apply = scout.standings().get("Apply");
            Map<String, String> send = scout.standings().get("Send");
            assertThat(apply.get("alert")).isEqualTo("act");
            assertThat(send.get("alert")).isEqualTo("send");
            assertThat(send.get("recruiter")).as("a recruiter's reply is always read first").isEqualTo("review");
            String company = scout.sentAlone().orElseThrow().fields().get("company");

            // one application nobody looked at, which the person regrets
            List<String> said = scout.regret(company, "told to wait six months");
            assertThat(said).anyMatch(s -> s.contains("Apply") && s.contains("act to suggest"));
            assertThat(said).anyMatch(s -> s.contains("Send") && s.contains("send to review"));
            assertThat(scout.standings().get("Apply").get("alert")).isEqualTo("suggest");
            assertThat(scout.standings().get("Send").get("alert")).isEqualTo("review");
        }
    }

    @Test
    void nothingIsMailedAndEveryApplicationCarriesAResumeBuiltFromTheMasterData() {
        SimClock clock = new SimClock(day.atTime(9, 0).toInstant(ZoneOffset.UTC));
        try (Scout scout = scout("v2", clock)) {
            days(scout, 3);
            List<Outbox.Sent> sent = scout.sent();
            assertThat(sent).isNotEmpty();
            assertThat(sent).allSatisfy(s -> {
                assertThat(s.to()).endsWith(".example");
                assertThat(Path.of(s.resume())).exists();
                assertThat(s.body()).doesNotContain("I hope this email finds you well");
            });
            assertThat(sent).extracting(Outbox.Sent::key).doesNotHaveDuplicates();
        }
    }
}
