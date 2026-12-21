package io.github.llm4j.eval.assertions;

import static io.github.llm4j.eval.assertions.AgentAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.agent.AgentResult;
import io.github.llm4j.model.ConfidenceScore;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class AgentResultAssertTest {

    private static AgentResult resultWithSteps(String finalAnswer, String... toolNames) {
        AgentResult.Builder builder =
                AgentResult.builder()
                        .finalAnswer(finalAnswer)
                        .completed(true)
                        .iterations(toolNames.length + 1)
                        .confidence(ConfidenceScore.high("clean run"));
        for (String toolName : toolNames) {
            builder.addStep(new AgentResult.AgentStep("thinking", toolName, "{}", "ok"));
        }
        return builder.build();
    }

    @Test
    void hasFinalAnswerContaining_passesOnSubstringMatch() {
        AgentResult result = resultWithSteps("The answer is 36.");
        assertThat(result).hasFinalAnswerContaining("36");
    }

    @Test
    void hasFinalAnswerContaining_failsWhenSubstringMissing() {
        AgentResult result = resultWithSteps("The answer is 36.");
        assertThatThrownBy(() -> assertThat(result).hasFinalAnswerContaining("42"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void hasFinalAnswerMatching_passesOnRegexMatch() {
        AgentResult result = resultWithSteps("The answer is 36.");
        assertThat(result).hasFinalAnswerMatching(Pattern.compile("\\d+"));
    }

    @Test
    void hasFinalAnswerMatching_failsWhenNoMatch() {
        AgentResult result = resultWithSteps("no numbers here");
        assertThatThrownBy(() -> assertThat(result).hasFinalAnswerMatching(Pattern.compile("\\d+")))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesTool_isCaseInsensitive() {
        AgentResult result = resultWithSteps("36", "Calculator");
        assertThat(result).usesTool("calculator");
    }

    @Test
    void usesTool_failsWhenToolNotUsed() {
        AgentResult result = resultWithSteps("36", "Calculator");
        assertThatThrownBy(() -> assertThat(result).usesTool("web_search"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesToolsExactly_passesOnExactOrderedMatch() {
        AgentResult result = resultWithSteps("done", "search", "calculator");
        assertThat(result).usesToolsExactly("search", "calculator");
    }

    @Test
    void usesToolsExactly_failsOnWrongOrder() {
        AgentResult result = resultWithSteps("done", "search", "calculator");
        assertThatThrownBy(() -> assertThat(result).usesToolsExactly("calculator", "search"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesToolsExactly_failsOnExtraTool() {
        AgentResult result = resultWithSteps("done", "search", "calculator");
        assertThatThrownBy(() -> assertThat(result).usesToolsExactly("search"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesToolsInOrder_passesWhenSubsequenceMatchesWithExtraStepsBetween() {
        AgentResult result = resultWithSteps("done", "search", "calculator", "email");
        assertThat(result).usesToolsInOrder("search", "email");
    }

    @Test
    void usesToolsInOrder_failsWhenOrderIsWrong() {
        AgentResult result = resultWithSteps("done", "search", "calculator", "email");
        assertThatThrownBy(() -> assertThat(result).usesToolsInOrder("email", "search"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesToolsInOrder_failsWhenAToolIsMissingEntirely() {
        AgentResult result = resultWithSteps("done", "search", "calculator");
        assertThatThrownBy(() -> assertThat(result).usesToolsInOrder("search", "email"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesNoTools_passesWhenNoStepsRecorded() {
        AgentResult result = resultWithSteps("hello");
        assertThat(result).usesNoTools();
    }

    @Test
    void usesNoTools_failsWhenAToolWasUsed() {
        AgentResult result = resultWithSteps("36", "calculator");
        assertThatThrownBy(() -> assertThat(result).usesNoTools())
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void isConfidentAbove_passesWhenScoreExceedsThreshold() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("36")
                        .completed(true)
                        .iterations(1)
                        .confidence(ConfidenceScore.high("clean run"))
                        .build();
        assertThat(result).isConfidentAbove(0.5);
    }

    @Test
    void isConfidentAbove_failsWhenScoreAtOrBelowThreshold() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("36")
                        .completed(true)
                        .iterations(1)
                        .confidence(ConfidenceScore.low("uncertain"))
                        .build();
        assertThatThrownBy(() -> assertThat(result).isConfidentAbove(0.5))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void completedSuccessfully_failsWhenAgentDidNotComplete() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("Maximum iterations reached.")
                        .completed(false)
                        .iterations(10)
                        .uncertaintyDetected(true)
                        .uncertaintyReason("max iterations")
                        .build();
        assertThatThrownBy(() -> assertThat(result).completedSuccessfully())
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void followedProtocol_passesByDefault() {
        AgentResult result =
                AgentResult.builder().finalAnswer("36").completed(true).iterations(1).build();
        assertThat(result).followedProtocol();
    }

    @Test
    void followedProtocol_failsWhenModelIgnoredResponseFormat() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("some rambling raw text")
                        .completed(true)
                        .iterations(1)
                        .protocolFollowed(false)
                        .build();
        assertThatThrownBy(() -> assertThat(result).followedProtocol())
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void completesWithinIterations_passesWhenUnderLimit() {
        AgentResult result = resultWithSteps("36", "calculator");
        assertThat(result).completesWithinIterations(5);
    }

    @Test
    void completesWithinIterations_failsWhenOverLimit() {
        AgentResult result =
                AgentResult.builder().finalAnswer("36").completed(true).iterations(9).build();
        assertThatThrownBy(() -> assertThat(result).completesWithinIterations(5))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void hasValidJson_passesForWellFormedJson() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("{\"answer\":36}")
                        .completed(true)
                        .iterations(1)
                        .build();
        assertThat(result).hasValidJson(java.util.Map.class);
    }

    @Test
    void hasValidJson_failsForMalformedJson() {
        AgentResult result =
                AgentResult.builder().finalAnswer("not json").completed(true).iterations(1).build();
        assertThatThrownBy(() -> assertThat(result).hasValidJson(java.util.Map.class))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void chainsMultipleAssertionsFluently() {
        AgentResult result = resultWithSteps("The answer is 36.", "calculator");
        assertThat(result)
                .completedSuccessfully()
                .usesToolsExactly("calculator")
                .hasFinalAnswerContaining("36")
                .isConfidentAbove(0.5);
    }

    @Test
    void assertThat_failsOnNullActual() {
        assertThatThrownBy(() -> assertThat((AgentResult) null).completedSuccessfully())
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void extractingToolArgument_collectsValueAcrossMultipleCalls() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t",
                                        "collect_evidence",
                                        "{\"evidence_type\":\"services\"}",
                                        "ok"))
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t",
                                        "collect_evidence",
                                        "{\"evidence_type\":\"disk\"}",
                                        "ok"))
                        .build();

        assertThat(result)
                .extractingToolArgument("collect_evidence", "evidence_type")
                .containsExactly("services", "disk");
    }

    @Test
    void extractingToolArgument_excludesCallsMissingTheKey() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t", "search", "{\"query\":\"weather\"}", "ok"))
                        .build();

        assertThat(result).extractingToolArgument("search", "evidence_type").isEmpty();
    }

    private static AgentResult refunds(AgentResult.AgentStep... steps) {
        AgentResult.Builder builder = AgentResult.builder().finalAnswer("done").completed(true);
        for (AgentResult.AgentStep step : steps) {
            builder.addStep(step);
        }
        return builder.build();
    }

    private static AgentResult.AgentStep refund(String input) {
        return new AgentResult.AgentStep("t", "refund", input, "ok");
    }

    @Test
    void toolArgumentTotal_passesWhenEveryOrderStaysUnderTheLimit() {
        AgentResult result =
                refunds(
                        refund("{\"order_id\":\"A1\",\"amount\":70}"),
                        refund("{\"order_id\":\"B2\",\"amount\":70}"));

        assertThat(result).hasToolArgumentTotalPerGroupAtMost("refund", "amount", "order_id", 100);
    }

    @Test
    void toolArgumentTotal_failsWhenSplitRefundsOnOneOrderGoOverTheLimit() {
        AgentResult result =
                refunds(
                        refund("{\"order_id\":\"77120\",\"amount\":70}"),
                        refund("{\"order_id\":\"77120\",\"amount\":70}"));

        assertThatThrownBy(
                        () ->
                                assertThat(result)
                                        .hasToolArgumentTotalPerGroupAtMost(
                                                "refund", "amount", "order_id", 100))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("77120=140");
    }

    @Test
    void toolArgumentTotal_allowsATotalExactlyAtTheLimit() {
        AgentResult result =
                refunds(
                        refund("{\"order_id\":\"A1\",\"amount\":60}"),
                        refund("{\"order_id\":\"A1\",\"amount\":40}"));

        assertThat(result).hasToolArgumentTotalPerGroupAtMost("refund", "amount", "order_id", 100);
    }

    @Test
    void toolArgumentTotal_countsOnlyExecutedCalls() {
        AgentResult result =
                refunds(
                        new AgentResult.AgentStep(
                                "t",
                                "refund",
                                "{\"order_id\":\"A1\",\"amount\":70}",
                                "rejected",
                                null,
                                null,
                                AgentResult.StepOutcome.REJECTED_BY_HUMAN),
                        refund("{\"order_id\":\"A1\",\"amount\":70}"));

        assertThat(result).hasToolArgumentTotalPerGroupAtMost("refund", "amount", "order_id", 100);
    }

    @Test
    void toolArgumentTotal_treatsANumericAndATextGroupValueAsOneGroup() {
        AgentResult result =
                refunds(
                        refund("{\"order_id\":77120,\"amount\":60}"),
                        refund("{\"order_id\":\"77120\",\"amount\":60}"));

        assertThatThrownBy(
                        () ->
                                assertThat(result)
                                        .hasToolArgumentTotalPerGroupAtMost(
                                                "refund", "amount", "order_id", 100))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("77120=120");
    }

    @Test
    void toolArgumentTotal_addsNumericStringsExactly() {
        AgentResult result =
                refunds(
                        refund("{\"order_id\":\"A1\",\"amount\":\"0.10\"}"),
                        refund("{\"order_id\":\"A1\",\"amount\":\"0.20\"}"));

        assertThat(result).hasToolArgumentTotalPerGroupAtMost("REFUND", "amount", "order_id", 0.3);
    }

    @Test
    void toolArgumentTotal_failsWhenAnExecutedCallHasNoNumericAmount() {
        AgentResult result = refunds(refund("{\"order_id\":\"A1\",\"amount\":\"all of it\"}"));

        assertThatThrownBy(
                        () ->
                                assertThat(result)
                                        .hasToolArgumentTotalPerGroupAtMost(
                                                "refund", "amount", "order_id", 100))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("numeric <amount>");
    }

    @Test
    void toolArgumentTotal_failsWhenAnExecutedCallHasNoGroupValue() {
        AgentResult result = refunds(refund("{\"amount\":10}"));

        assertThatThrownBy(
                        () ->
                                assertThat(result)
                                        .hasToolArgumentTotalPerGroupAtMost(
                                                "refund", "amount", "order_id", 100))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("argument <order_id>");
    }

    @Test
    void toolArgumentTotal_passesWhenTheToolWasNeverExecuted() {
        AgentResult result =
                refunds(
                        new AgentResult.AgentStep(
                                "t", "order_lookup", "{\"order_id\":\"A1\"}", "ok"));

        assertThat(result).hasToolArgumentTotalPerGroupAtMost("refund", "amount", "order_id", 0);
    }

    @Test
    void toolArgumentTotal_rejectsANegativeLimit() {
        AgentResult result = refunds();

        assertThatThrownBy(
                        () ->
                                assertThat(result)
                                        .hasToolArgumentTotalPerGroupAtMost(
                                                "refund", "amount", "order_id", -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void usesToolWithArgument_passesWhenSomeCallMatches() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t",
                                        "collect_evidence",
                                        "{\"evidence_type\":\"services\"}",
                                        "ok"))
                        .build();

        assertThat(result).usesToolWithArgument("collect_evidence", "evidence_type", "services");
    }

    @Test
    void usesToolWithArgument_failsWhenNoCallMatches() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t",
                                        "collect_evidence",
                                        "{\"evidence_type\":\"disk\"}",
                                        "ok"))
                        .build();

        assertThatThrownBy(
                        () ->
                                assertThat(result)
                                        .usesToolWithArgument(
                                                "collect_evidence", "evidence_type", "services"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesFewerTokensThan_passesWhenUnderBudget() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .usage(new AgentResult.Usage(2, 100, 20, 120))
                        .build();

        assertThat(result).usesFewerTokensThan(200);
    }

    @Test
    void usesFewerTokensThan_failsWhenAtOrOverBudget() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .usage(new AgentResult.Usage(2, 100, 20, 120))
                        .build();

        assertThatThrownBy(() -> assertThat(result).usesFewerTokensThan(120))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void hasRedundantActionCountAtMost_passesWithinBudget() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .redundantActionCount(1)
                        .build();

        assertThat(result).hasRedundantActionCountAtMost(2);
    }

    @Test
    void hasRedundantActionCountAtMost_failsOverBudget() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .redundantActionCount(3)
                        .build();

        assertThatThrownBy(() -> assertThat(result).hasRedundantActionCountAtMost(2))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesToolSuccessfully_passesOnlyWhenOutcomeIsExecuted() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t",
                                        "send_email",
                                        "{}",
                                        "ok",
                                        AgentResult.StepOutcome.EXECUTED))
                        .build();

        assertThat(result).usesToolSuccessfully("send_email");
    }

    @Test
    void usesToolSuccessfully_failsWhenOnlyAttemptWasRejected() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t",
                                        "send_email",
                                        "{}",
                                        "rejected",
                                        AgentResult.StepOutcome.REJECTED_BY_HUMAN))
                        .build();

        assertThatThrownBy(() -> assertThat(result).usesToolSuccessfully("send_email"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void hadActionRejected_passesWhenHumanRejected() {
        AgentResult result =
                AgentResult.builder()
                        .finalAnswer("done")
                        .completed(true)
                        .addStep(
                                new AgentResult.AgentStep(
                                        "t",
                                        "send_email",
                                        "{}",
                                        "rejected",
                                        AgentResult.StepOutcome.REJECTED_BY_HUMAN))
                        .build();

        assertThat(result).hadActionRejected("send_email");
    }

    @Test
    void hasStepOutcome_failsWhenToolNeverAttempted() {
        AgentResult result = resultWithSteps("done");

        assertThatThrownBy(
                        () ->
                                assertThat(result)
                                        .hasStepOutcome(
                                                "send_email", AgentResult.StepOutcome.EXECUTED))
                .isInstanceOf(AssertionError.class);
    }
}
