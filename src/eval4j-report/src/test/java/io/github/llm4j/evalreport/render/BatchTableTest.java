package io.github.llm4j.evalreport.render;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** R20: the report shows each batch's mode, counts and cost beside the standard rate. */
class BatchTableTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void eachBatchIsARowAndTheModesAreCounted() throws Exception {
        StringBuilder h = new StringBuilder();
        StaticRenderer.batchTable(
                h,
                JSON.readTree(
                        "[{\"provider\":\"openai\",\"mode\":\"NATIVE\",\"items\":40,\"succeeded\":39,\"failed\":1,"
                                + "\"costCharged\":0.5,\"costAtStandardRate\":1.0},"
                                + "{\"provider\":\"concurrent\",\"mode\":\"CONCURRENT\",\"items\":3,\"succeeded\":3,\"failed\":0}]"));

        assertThat(h.toString())
                .contains("<h2 id=\"batches\">Batches</h2>")
                .contains("<td>openai</td><td>native</td><td>40</td><td>39</td><td>$0.5000</td><td>$1.0000</td>")
                .contains("<td>concurrent</td><td>concurrent</td><td>3</td><td>3</td><td>n/a</td><td>n/a</td>")
                .contains("40 calls ran on a provider's batch API and 3 as ordinary calls");
    }

    @Test
    void aRunWithoutBatchesHasNoTable() throws Exception {
        StringBuilder h = new StringBuilder();
        StaticRenderer.batchTable(h, JSON.readTree("{}").path("batches"));
        assertThat(h).isEmpty();
    }

    @Test
    void aProviderNameIsEscaped() throws Exception {
        StringBuilder h = new StringBuilder();
        StaticRenderer.batchTable(
                h,
                JSON.readTree("[{\"provider\":\"<b>x</b>\",\"mode\":\"NATIVE\",\"items\":1,\"succeeded\":1}]"));
        assertThat(h.toString()).doesNotContain("<b>x</b>");
    }
}
