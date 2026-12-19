package io.github.llm4j.loom.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.loom.execution.LoomLoader;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.doctor.Doctor;
import io.github.llm4j.loom.execution.BatchReadiness;
import io.github.llm4j.loom.execution.BatchReadiness.Support;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R19 of spec 38: weave doctor says what batching each model a script could batch can do. */
class DoctorBatchTest {

    @TempDir Path dir;

    private static final String DEFINITIONS =
            """
            agent Lead {
                model: "gemini-2.5-flash"
                system: "You are Lead."
                output_schema: { docs: list<{ id: string, text: string }> }
            }
            extractor Invoice {
                model: "xai/grok-4-fast"
                instructions: "Read the invoice."
                fields { vendor: string }
            }
            extractor Receipt {
                model: "gemini-2.5-flash"
                instructions: "Read the receipt."
                fields { vendor: string }
            }
            intentclassifier Kind {
                model: "pplx-decider-latest"
                choose kind: refund | other
            }
            """;

    private static final String BATCHING =
            DEFINITIONS
                    + """
            workflow Main() {
                delegate "List" to Lead -> inbox
                batch for each doc in inbox.docs max 10 {
                    extract Invoice from doc.text -> invoices[doc.id]
                }
            }
            """;

    private static final String PLAIN =
            DEFINITIONS
                    + """
            workflow Main() {
                delegate "List" to Lead -> inbox
            }
            """;

    private LoomScript load(String source) throws Exception {
        Path file = dir.resolve("main.loom");
        Files.writeString(file, source);
        return new LoomLoader().load(file.toString());
    }

    @Test
    void eachModelAnExtractOrClassifyStepUsesIsNativeFallbackOrNotPossible() throws Exception {
        List<BatchReadiness.Model> models = BatchReadiness.of(load(PLAIN));

        assertThat(models)
                .extracting(BatchReadiness.Model::model, BatchReadiness.Model::support)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("xai/grok-4-fast", Support.NATIVE),
                        org.assertj.core.groups.Tuple.tuple("gemini-2.5-flash", Support.FALLBACK),
                        org.assertj.core.groups.Tuple.tuple(
                                "pplx-decider-latest", Support.NOT_POSSIBLE));
        assertThat(models.get(0).kind()).isEqualTo("xai");
    }

    @Test
    void knowsWhetherTheScriptBatches() throws Exception {
        assertThat(BatchReadiness.batches(load(BATCHING))).isTrue();
        assertThat(BatchReadiness.batches(load(PLAIN))).isFalse();
    }

    @Test
    void reportsEachModelAndWhetherItHasABatchPrice() throws Exception {
        PriceTable prices =
                PriceTable.parse("grok-4-fast = 0.2 / 0.5\ngrok-4-fast@batch = 0.1 / 0.25\n")
                        .table();

        Doctor.Check k = Doctor.batch(BatchReadiness.of(load(BATCHING)), true, prices);

        assertThat(k.status()).isEqualTo(Doctor.Status.OK);
        assertThat(k.reason())
                .contains("xai/grok-4-fast: native batch (xai), batch price set")
                .contains("gemini-2.5-flash: fallback only (ordinary calls at the standard price)")
                .contains("pplx-decider-latest: batch not possible");
        assertThat(k.action()).isEmpty();
    }

    @Test
    void warnsWhenAScriptThatBatchesHasAPriceFileWithoutTheBatchLine() throws Exception {
        PriceTable prices = PriceTable.parse("grok-4-fast = 0.2 / 0.5\n").table();

        Doctor.Check k = Doctor.batch(BatchReadiness.of(load(BATCHING)), true, prices);

        assertThat(k.status()).isEqualTo(Doctor.Status.WARN);
        assertThat(k.reason())
                .contains("no batch price line")
                .contains("costed at the standard price");
        assertThat(k.action()).contains("xai/grok-4-fast@batch = <input> / <output>");
    }

    @Test
    void staysQuietWithoutAPriceFileOrWithoutABatchLoop() throws Exception {
        PriceTable noBatchLine = PriceTable.parse("grok-4-fast = 0.2 / 0.5\n").table();

        assertThat(Doctor.batch(BatchReadiness.of(load(BATCHING)), true, null).status())
                .isEqualTo(Doctor.Status.OK);
        assertThat(Doctor.batch(BatchReadiness.of(load(PLAIN)), false, noBatchLine).status())
                .isEqualTo(Doctor.Status.OK);
    }

    @Test
    void skipsAScriptWithNothingToBatch() {
        Doctor.Check k = Doctor.batch(List.of(), false, null);

        assertThat(k.status()).isEqualTo(Doctor.Status.SKIPPED);
        assertThat(k.reason()).contains("extract or intentclassify");
    }

    @Test
    void theCommandPrintsTheReportWithThePriceFileBesideTheScript() throws Exception {
        LoomScript loaded = load(BATCHING);
        Files.writeString(dir.resolve("prices.properties"), "grok-4-fast@batch = 0.1 / 0.25\n");

        Doctor.Check k = DoctorCommand.batchCheck(loaded, dir.resolve("main.loom"), dir);

        assertThat(k.name()).isEqualTo("Batch");
        assertThat(k.reason()).contains("batch price set");
    }
}
