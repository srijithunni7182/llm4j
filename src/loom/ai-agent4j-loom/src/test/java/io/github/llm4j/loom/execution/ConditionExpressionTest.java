package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.loom.ast.AltStmt;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.ast.LoopStmt;
import io.github.llm4j.loom.ast.RewindStmt;
import io.github.llm4j.loom.ast.Statement;
import io.github.llm4j.loom.ast.StatementWalker;
import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.parser.LoomParser;
import io.github.llm4j.loom.runtime.ConditionEvaluator;
import io.github.llm4j.loom.runtime.DefaultVariableContext;
import io.github.llm4j.loom.runtime.VariableContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Conditions beyond one comparison: a variable on the right as {@code {name}}, {@code and}, {@code
 * or}, {@code not} and brackets, {@code contains}, {@code in [...]} and {@code size(...)}; and a
 * condition the grammar does not have is a load error, never a branch that silently goes the
 * wrong way (FRAMEWORK_GAPS G1 to G4 of the Injection Weather example).
 */
class ConditionExpressionTest {

    private static LoomScript parse(String condition) {
        return new LoomParser(new Lexer("workflow Main(a, b) {\n    alt (" + condition + ") { note \"yes\" } else { note \"no\" }\n}\n").tokenize())
                .parseScript();
    }

    private static String stored(String condition) {
        return ((AltStmt) parse(condition).getWorkflows().get(0).getStatements().get(0)).getCondition();
    }

    private static VariableContext vars(Map<String, Object> values) {
        VariableContext c = new DefaultVariableContext();
        values.forEach(c::setVariable);
        return c;
    }

    private static boolean holds(String condition, Map<String, Object> values) {
        return ConditionEvaluator.evaluate(stored(condition), vars(values));
    }

    // ---------------------------------------------------------------- G1: two variables

    @Test
    void aVariableInBracesOnTheRightIsTheVariable() {
        Map<String, Object> v = Map.of("x", 5, "y", 12);

        assertThat(holds("x < {y}", v)).isTrue();
        assertThat(holds("{y} > {x}", v)).isTrue();
        assertThat(holds("{y} > x", v)).as("a bare word on the right is a word").isFalse();
        assertThat(holds("x == {y}", v)).isFalse();
        assertThat(holds("x >= {y}", Map.of("x", "12", "y", 12))).isTrue();
    }

    @Test
    void aVariableComparesAsTextWhenEitherSideIsNotANumber() {
        assertThat(holds("a == {b}", Map.of("a", "done", "b", "done"))).isTrue();
        assertThat(holds("a != {b}", Map.of("a", "done", "b", "open"))).isTrue();
        assertThat(holds("a < {b}", Map.of("a", "x", "b", "y"))).isFalse();
    }

    @Test
    void aBareWordOnTheRightIsStillAWordSoNoScriptChangesMeaning() {
        assertThat(holds("a == BILLING", Map.of("a", "BILLING"))).isTrue();
        assertThat(stored("label.kind == BILLING")).isEqualTo("label.kind==BILLING");
    }

    @Test
    void aKeywordOfTheLanguageIsAnOrdinaryNameInACondition() {
        assertThat(stored("note == \"x\"")).isEqualTo("note==x");
        assertThat(holds("note contains \"wor\" and type == \"a\"", Map.of("note", "world", "type", "a"))).isTrue();
    }

    @Test
    void simpleConditionsKeepTheTextTheyAlwaysHad() {
        assertThat(stored("score < 7")).isEqualTo("score<7");
        assertThat(stored("intent.urgent == \"yes\"")).isEqualTo("intent.urgent==yes");
        assertThat(stored("done")).isEqualTo("done");
        assertThat(stored("r is not ok")).isEqualTo("r is not ok");
        assertThat(stored("x == missing")).isEqualTo("x==missing");
    }

    // ---------------------------------------------------------------- G4: and, or, not

    @Test
    void andOrAndNotCombineTests() {
        Map<String, Object> v = Map.of("a", 5, "b", 3);

        assertThat(holds("a > 4 and b > 4", v)).isFalse();
        assertThat(holds("a > 4 or b > 4", v)).isTrue();
        assertThat(holds("not (a > 4)", v)).isFalse();
        assertThat(holds("not a == 2", v)).isTrue();
    }

    @Test
    void andBindsTighterThanOrAndBracketsChangeThat() {
        Map<String, Object> v = Map.of("a", 1, "b", 0);

        assertThat(holds("a == 1 or b == 1 and b == 2", v)).isTrue();
        assertThat(holds("(a == 1 or b == 1) and b == 2", v)).isFalse();
    }

    @Test
    void anExpressionIsKeptAsItsCanonicalTextInBrackets() {
        assertThat(stored("a > 4 and not (b == \"x\" or b == y)")).isEqualTo("(a > 4 and not (b == \"x\" or b == y))");
        assertThat(ConditionEvaluator.display(stored("a > 4 and b < {a}"))).isEqualTo("a > 4 and b < {a}");
        assertThat(ConditionEvaluator.operands(stored("a > 4 and size(b) < {limit}"))).containsExactly("a", "b", "limit");
    }

    // ---------------------------------------------------------------- G2, G3: contains, in

    @Test
    void containsLooksInATextAListOrTheKeysOfAMap() {
        assertThat(holds("s contains \"world\"", Map.of("s", "hello world"))).isTrue();
        assertThat(holds("s contains \"zzz\"", Map.of("s", "hello world"))).isFalse();
        assertThat(holds("xs contains \"b\"", Map.of("xs", List.of("a", "b")))).isTrue();
        assertThat(holds("xs contains 2", Map.of("xs", List.of(1.0, 2.0)))).isTrue();
        assertThat(holds("m contains \"k\"", Map.of("m", Map.of("k", 1)))).isTrue();
        assertThat(holds("unset contains \"x\"", Map.of())).isFalse();
        assertThat(holds("s contains {needle}", Map.of("s", "abc", "needle", "b"))).isTrue();
    }

    @Test
    void inIsEqualToOneOfTheChoices() {
        assertThat(holds("x in [5, 6]", Map.of("x", 5))).isTrue();
        assertThat(holds("x in [7]", Map.of("x", 5))).isFalse();
        assertThat(holds("kind in [\"refund\", \"order\"]", Map.of("kind", "order"))).isTrue();
        assertThat(holds("kind in [\"refund\", {other}]", Map.of("kind", "order", "other", "order"))).isTrue();
    }

    @Test
    void sizeIsTheLengthOfAListAMapOrATextAndZeroWhenUnset() {
        assertThat(holds("size(xs) > 2", Map.of("xs", List.of(1, 2, 3)))).isTrue();
        assertThat(holds("size(m) == 1", Map.of("m", Map.of("k", 1)))).isTrue();
        assertThat(holds("size(s) == 5", Map.of("s", "hello"))).isTrue();
        assertThat(holds("size(unset) == 0", Map.of())).isTrue();
    }

    @Test
    void aFlagAndIsOkStillWorkInsideAnExpression() {
        assertThat(holds("done and n > 1", Map.of("done", "true", "n", 2))).isTrue();
        VariableContext c = vars(Map.of("r", Map.of("outcome", "ok")));
        c.setVariable("_ok:r", true);
        assertThat(ConditionEvaluator.evaluate(stored("r is ok and not (r is not ok)"), c)).isTrue();
    }

    @Test
    void missingStillMeansAnOptionalFieldTheTextDidNotState() {
        assertThat(holds("x == missing or x == \"\"", Map.of())).isTrue();
        assertThat(holds("x != missing and size(x) > 0", Map.of())).isFalse();
    }

    // ---------------------------------------------------------------- load errors

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "x < y + 1|can't do arithmetic",
                "s contains|ends too soon",
                "a > 4 b > 4|left over",
                "len(x) > 1|the one function is size(name)",
                "(a > 4|not closed",
                "x in [1, 2|close the choices",
                "x in 1|square brackets",
                "\"word\"|not a test",
                "and a|needs something before it",
                "r is fine|is not ok",
            })
    void aConditionTheGrammarDoesNotHaveIsALoadErrorThatSaysWhatToWrite(String condition, String message) {
        assertThatThrownBy(() -> parse(condition)).hasMessageContaining(message);
    }

    // ---------------------------------------------------------------- weave check

    private static List<ScriptValidator.Problem> check(String workflow) {
        var script = new LoomParser(new Lexer(workflow).tokenize()).parseScript();
        var executor = new HarnessExecutor(script, new ToolRegistry(), new io.github.llm4j.loom.eval.MockModels());
        return new ScriptValidator().validate(script, executor.validationContext()).stream()
                .filter(p -> p.severity() == ScriptValidator.Severity.ERROR)
                .toList();
    }

    @Test
    void aBareWordThatIsAlsoAVariableIsAnErrorNamingBothWaysToWriteIt() {
        var problems = check("workflow Main() {\n    set x = 5\n    set y = 12\n    alt (x < y) { note \"yes\" }\n}\n");

        assertThat(problems).singleElement().satisfies(p -> {
            assertThat(p.line()).isEqualTo(4);
            assertThat(p.message()).contains("compared as the word \"y\"").contains("Write {y}").contains("or \"y\"");
        });
    }

    @Test
    void aBareWordThatIsNoVariableAndAQuotedOrBracedOneAreFine() {
        assertThat(check("workflow Main(kind) {\n    set y = 1\n    alt (kind == BILLING) { note \"b\" }\n    alt (kind == \"y\") { note \"q\" }\n    alt (kind == {y}) { note \"v\" }\n}\n")).isEmpty();
    }

    @Test
    void theWordCheckCoversLoopsAndRewindsToo() {
        var script = new LoomParser(new Lexer(
                "workflow Main() {\n    checkpoint start\n    set n = 1\n    loop until (n == done or n in [stop]) max 3 { set n = 2 }\n    rewind to start when (n == ready) at most 1 times\n}\n").tokenize())
                .parseScript();
        List<Statement> all = new ArrayList<>();
        StatementWalker.walk(script.getWorkflows().get(0).getStatements(), all::add);

        assertThat(all).filteredOn(s -> s instanceof LoopStmt).singleElement()
                .satisfies(s -> assertThat(((LoopStmt) s).getConditionWords()).containsExactly("done", "stop"));
        assertThat(all).filteredOn(s -> s instanceof RewindStmt).singleElement()
                .satisfies(s -> assertThat(((RewindStmt) s).getConditionWords()).containsExactly("ready"));
    }

    @Test
    void isOkInsideAnExpressionIsCheckedLikeASimpleOne() {
        var problems = check("workflow Main() {\n    set answer = \"x\"\n    alt (answer is ok and 1 == 1) { note \"y\" }\n}\n");

        assertThat(problems).anySatisfy(p -> assertThat(p.message()).contains("\"is ok\" asks about the result of a run step"));
    }

    // ---------------------------------------------------------------- review of PR 133

    @Test
    void missingKeepsItsMeaningInsideACompoundCondition() {
        Map<String, Object> invoice = Map.of("invoice", Map.of("total", 10));
        assertThat(holds("invoice.po == missing and invoice.total > 5", invoice)).isTrue();
        assertThat(holds("invoice.po != missing or invoice.total > 100", invoice)).isFalse();
        assertThat(holds("flag == true and n == 1", Map.of("flag", "true", "n", 1))).isTrue();
    }

    @Test
    void aBracedVariableAloneIsATrueFalseVariable() {
        assertThat(holds("{ready}", Map.of("ready", "true"))).isTrue();
        assertThat(holds("{ready}", Map.of("ready", "false"))).isFalse();
    }
}
