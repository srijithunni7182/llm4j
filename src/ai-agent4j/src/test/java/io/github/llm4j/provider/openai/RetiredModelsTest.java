package io.github.llm4j.provider.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.provider.LLMProvider;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.function.Function;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A model the vendor has shut down fails with a sentence naming its replacement, instead of the
 * vendor's bare 404: refused before sending on the vendor's own server, explained after a 404 from
 * a gateway, and never for a model still served.
 */
class RetiredModelsTest {

    private static final String NOT_FOUND =
            "{\"error\":{\"message\":\"The model does not exist or you do not have access to"
                    + " it.\",\"type\":\"invalid_request_error\",\"code\":\"model_not_found\"}}";

    @ParameterizedTest
    @CsvSource({
        "gpt-5,2026-12-11,gpt-6.2-sol",
        "gpt-5-2025-08-07,2026-12-11,gpt-6.2-sol",
        "gpt-5-mini,2026-12-11,gpt-6.1-terra",
        "GPT-5-Mini,2026-12-11,gpt-6.1-terra",
        "gpt-5-mini-2025-08-07,2026-12-11,gpt-6.1-terra",
        "gpt-5-nano,2026-12-11,gpt-6-luna",
        "gpt-5-pro,2026-12-11,gpt-6.2-sol",
        "o3,2026-12-11,gpt-6.2-sol",
        "o3-pro,2026-12-11,gpt-6.2-sol",
        "o3-mini,2026-10-23,gpt-5.6-sol",
        "o4-mini,2026-10-23,gpt-5.6-terra",
        "gpt-4,2026-10-23,gpt-5.6-sol",
        "gpt-4.1-nano,2026-10-23,gpt-5.6-luna",
        "gpt-5-chat-latest,2026-07-23,gpt-5.6-sol",
        // OpenAI named gpt-5 and gpt-5.1-chat-latest for these; both were shut down since
        "gpt-4-0314,2026-03-26,gpt-6.2-sol",
        "chatgpt-4o-latest,2026-02-17,gpt-5.6-sol"
    })
    void openAisRetiredModelsNameACurrentReplacement(
            String model, String shutdown, String replacement) {
        RetiredModel retired = RetiredModels.OPENAI.find(model).orElseThrow();
        assertThat(retired.shutdown()).isEqualTo(LocalDate.parse(shutdown));
        assertThat(retired.replacement()).isEqualTo(replacement);
        assertThat(RetiredModels.OPENAI.find(retired.replacement())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "gpt-6.3-astra",
                "gpt-6.2-sol",
                "gpt-6.1-terra",
                "gpt-6-luna",
                "gpt-5.6-sol",
                "gpt-5.6-terra",
                "gpt-4o",
                "gpt-4o-mini",
                "gpt-4.1",
                "gpt-4.1-mini",
                "gpt-5-mini-tts",
                ""
            })
    void aModelStillServedIsNotRetired(String model) {
        assertThat(RetiredModels.OPENAI.find(model)).isEmpty();
    }

    @Test
    void theMessageSaysWhatHappenedAndWhatToUse() {
        assertThat(RetiredModels.OPENAI.find("gpt-5-mini").orElseThrow().message())
                .isEqualTo(
                        "OpenAI shut down gpt-5-mini on 2026-12-11; use gpt-6.1-terra instead (see"
                                + " https://developers.openai.com/api/docs/deprecations)");
        assertThat(RetiredModels.OPENAI.find("o3-pro").orElseThrow().message())
                .contains("use gpt-6.2-sol (reasoning.mode: pro, on the Responses API) instead");
    }

    @Test
    void noModelIsRetiredWhenNoneWereDeclared() {
        assertThat(RetiredModels.NONE.isEmpty()).isTrue();
        assertThat(RetiredModels.NONE.find("gpt-5-mini")).isEmpty();
        assertThat(RetiredModels.OPENAI.find(null)).isEmpty();
        assertThat(Dialect.GENERIC.retirement("gpt-5-mini")).isEmpty();
        assertThat(Dialect.XAI.retirement("gpt-5-mini")).isEmpty();
    }

    @Test
    void replacementsThatGoRoundInALoopAreRefused() {
        RetiredModels.Builder loop =
                RetiredModels.builder("Acme", "https://acme.example/deprecations")
                        .shutDown("2026-01-01", "b", null, "a")
                        .shutDown("2026-01-01", "a", null, "b");
        assertThatThrownBy(loop::build)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("go round in a loop");
        assertThatThrownBy(
                        () ->
                                RetiredModels.builder("Acme", "https://acme.example")
                                        .shutDown("next week", "b", null, "a"))
                .isInstanceOf(DateTimeParseException.class);
    }

    @Test
    void theVendorAnswersForItsOwnNamesWithOrWithoutItsPrefix() {
        assertThat(Vendor.OPENAI.retirement("gpt-5-mini").orElseThrow().replacement())
                .isEqualTo("gpt-6.1-terra");
        assertThat(Vendor.OPENAI.retirement("openai/gpt-5-mini")).isPresent();
        assertThat(Vendor.OPENAI.retirement("gpt-6.1-terra")).isEmpty();
        assertThat(Vendor.OPENAI.retirement(null)).isEmpty();
        assertThat(Vendor.XAI.retirement("grok-4")).isEmpty();
        assertThat(Vendor.OPENAI_COMPATIBLE.retirement("gpt-5-mini")).isEmpty();
        assertThat(Vendor.PERPLEXITY.retirement("openai/gpt-5-mini")).isEmpty();
        assertThat(ResponsesDialect.OPENAI.retirement("gpt-5-mini")).isPresent();
        assertThat(Dialect.OPENAI.toBuilder().build().retirement("gpt-5-mini")).isPresent();
    }

    @Test
    void onOpenAisOwnServerARetiredModelIsRefusedBeforeAnythingIsSent() {
        LLMConfig cfg = LLMConfig.builder().apiKey("test-key").defaultModel("gpt-5-mini").build();
        for (LLMProvider provider :
                new LLMProvider[] {
                    OpenAiCompatibleProvider.openai(cfg), OpenAiResponsesProvider.openai(cfg)
                }) {
            assertThatThrownBy(() -> provider.chat(ask(null)))
                    .isInstanceOf(InvalidRequestException.class)
                    .hasMessage(RetiredModels.OPENAI.find("gpt-5-mini").orElseThrow().message());
            assertThatThrownBy(() -> provider.chatStream(ask("o3")))
                    .isInstanceOf(InvalidRequestException.class)
                    .hasMessageStartingWith("OpenAI shut down o3 on 2026-12-11; use gpt-6.2-sol");
        }
    }

    @Test
    void aGatewaysNotFoundForARetiredModelIsExplained() throws Exception {
        for (Function<String, LLMProvider> provider : providersAt()) {
            try (MockWebServer server = new MockWebServer()) {
                server.start();
                server.enqueue(new MockResponse().setResponseCode(404).setBody(NOT_FOUND));
                server.enqueue(new MockResponse().setResponseCode(404).setBody(NOT_FOUND));
                LLMProvider p = provider.apply(server.url("/v1").toString());
                assertThatThrownBy(() -> p.chat(ask("gpt-5-mini")))
                        .isInstanceOf(InvalidRequestException.class)
                        .hasMessageStartingWith("OpenAI shut down gpt-5-mini on 2026-12-11")
                        .hasCauseInstanceOf(InvalidRequestException.class);
                assertThatThrownBy(() -> p.chatStream(ask("gpt-5-nano")))
                        .isInstanceOf(InvalidRequestException.class)
                        .hasMessageStartingWith("OpenAI shut down gpt-5-nano");
                assertThat(server.getRequestCount()).isEqualTo(2);
            }
        }
    }

    @Test
    void anyOtherFailureIsLeftAsTheServerSaidIt() throws Exception {
        for (Function<String, LLMProvider> provider : providersAt()) {
            try (MockWebServer server = new MockWebServer()) {
                server.start();
                server.enqueue(new MockResponse().setResponseCode(404).setBody(NOT_FOUND));
                server.enqueue(new MockResponse().setResponseCode(400).setBody(NOT_FOUND));
                LLMProvider p = provider.apply(server.url("/v1").toString());
                assertThatThrownBy(() -> p.chat(ask("gpt-6.1-terra")))
                        .isInstanceOf(InvalidRequestException.class)
                        .satisfies(e -> assertThat(e.getMessage()).doesNotContain("shut down"));
                assertThatThrownBy(() -> p.chat(ask("gpt-5-mini")))
                        .isInstanceOf(InvalidRequestException.class)
                        .satisfies(e -> assertThat(e.getMessage()).doesNotContain("shut down"));
            }
        }
    }

    private static Function<String, LLMProvider>[] providersAt() {
        @SuppressWarnings("unchecked")
        Function<String, LLMProvider>[] providers =
                new Function[] {
                    url -> OpenAiCompatibleProvider.openai(config((String) url)),
                    url -> OpenAiResponsesProvider.openai(config((String) url))
                };
        return providers;
    }

    private static LLMConfig config(String baseUrl) {
        return LLMConfig.builder().apiKey("test-key").baseUrl(baseUrl).build();
    }

    private static LLMRequest ask(String model) {
        LLMRequest.Builder b = LLMRequest.builder().addUserMessage("hi");
        return model == null ? b.build() : b.model(model).build();
    }
}
