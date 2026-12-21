package io.github.llm4j.compat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.agent.tool.Outcome;
import io.github.llm4j.telemetry.ErrorCategory;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Phase 36, D2 and D16 (G92): what stays for existing code. The core OpenAPI classes, deprecated
 * for removal since 6.2.0, left the core in 6.3.0 with {@code swagger-parser}; the {@code
 * ai-agent4j-tools-openapi} module replaces them. {@code credential_rejected} is added to the end
 * of the public enums, so no existing value moves.
 */
class IntegrationsCompatTest {

    @Test
    void theCoreOpenapiClassesAreGoneAndTheExtrasModuleReplacesThem() {
        for (String name :
                List.of(
                        "OpenAPITool",
                        "OpenAPIParser",
                        "OpenAPISpec",
                        "OpenAPIEndpoint",
                        "OpenAPIParameter",
                        "RequestAuth")) {
            assertThatThrownBy(() -> Class.forName("io.github.llm4j.agent.tools.openapi." + name))
                    .as(name)
                    .isInstanceOf(ClassNotFoundException.class);
        }
    }

    @Test
    void theOldErrorCategoriesKeepTheirPositionsAndTheNewOneIsLast() {
        List<String> before =
                List.of(
                        "INVALID_ARGUMENTS",
                        "TIMEOUT",
                        "NETWORK",
                        "RATE_LIMITED",
                        "AUTHENTICATION",
                        "PERMISSION_DENIED",
                        "NOT_FOUND",
                        "CLIENT_ERROR",
                        "SERVER_ERROR",
                        "CONTENT_BLOCKED",
                        "CONTEXT_OVERFLOW",
                        "BUDGET",
                        "REJECTED_BY_HUMAN",
                        "REPEAT_BLOCKED",
                        "UNKNOWN_TOOL",
                        "APPROVAL_UNAVAILABLE",
                        "OTHER");

        List<String> now = Arrays.stream(ErrorCategory.values()).map(Enum::name).toList();

        assertThat(now.subList(0, before.size())).isEqualTo(before);
        assertThat(now).endsWith("CREDENTIAL_REJECTED");
    }

    @Test
    void theOldOutcomeStatusesKeepTheirPositionsAndTheNewOneIsLast() {
        List<String> now = Arrays.stream(Outcome.Status.values()).map(Enum::name).toList();

        assertThat(now).containsExactly("OK", "FAILED", "UNKNOWN", "CREDENTIAL_REJECTED");
    }

    @Test
    void aCredentialRejectionIsTextTheCallerCanTellApart() {
        Outcome rejected = Outcome.credentialRejected("the server refused it");

        assertThat(rejected.status()).isEqualTo(Outcome.Status.CREDENTIAL_REJECTED);
        assertThat(rejected.text()).startsWith("Error: credential_rejected: ");
    }
}
