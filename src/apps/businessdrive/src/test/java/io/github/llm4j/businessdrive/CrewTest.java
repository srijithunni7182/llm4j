package io.github.llm4j.businessdrive;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CrewTest {

    @ParameterizedTest
    @CsvSource({
        "Copywriter, WRITER", "run Publish, PUBLISHER", "extract ProductFacts, SCOUT", "evaluator Compliance, CHECKER",
        "ProspectScout, PROSPECTOR", "run ProspectCheck, PROSPECTOR", "run CreditCheck, DRIVE", "run PresentDraft, PUBLISHER"
    })
    void eachStepBelongsToOneCrewMember(String step, Crew crew) {
        assertThat(Crew.of(step)).contains(crew);
    }

    @ParameterizedTest
    @CsvSource({"Unknown", "run Nothing", "''"})
    void aStepNobodyClaimsBelongsToNobody(String step) {
        assertThat(Crew.of(step)).isEmpty();
    }
}
