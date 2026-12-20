package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.Message;
import io.github.llm4j.model.ResponseFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The batch's work key must change with every request field {@code toString} leaves out. */
class BatchLoopFingerprintTest {

    private static LLMRequest.Builder base() {
        return LLMRequest.builder().model("m").messages(List.of(Message.user("read it")));
    }

    private static Map<String, Object> schema(String field) {
        return Map.of(
                "type", "object", "properties", Map.of(field, Map.of("type", "string")));
    }

    @Test
    void aChangedResponseSchemaChangesTheFingerprint() {
        LLMRequest one =
                base().responseFormat(ResponseFormat.jsonSchema("r", schema("vendor"))).build();
        LLMRequest other =
                base().responseFormat(ResponseFormat.jsonSchema("r", schema("total"))).build();

        assertThat(one.toString()).isEqualTo(other.toString());
        assertThat(BatchLoop.fingerprint(one)).isNotEqualTo(BatchLoop.fingerprint(other));
    }

    @Test
    void theSameRequestHasTheSameFingerprint() {
        assertThat(BatchLoop.fingerprint(base().build())).isEqualTo(BatchLoop.fingerprint(base().build()));
    }
}
