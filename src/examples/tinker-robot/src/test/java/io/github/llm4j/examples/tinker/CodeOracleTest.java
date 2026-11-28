package io.github.llm4j.examples.tinker;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class CodeOracleTest {

    private final FakeWeb web = new FakeWeb();
    private final CodeOracle oracle = new CodeOracle(web);

    @Test
    void describesItselfInItsOwnWordsWithARequiredRepoAndQuestion() {
        assertThat(oracle.getName()).isEqualTo("ask_about_open_source_code");
        assertThat(oracle.getDescription()).contains("owner/name");
        assertThat(oracle.getParametersSchema().toString()).contains("repoName", "question");
    }

    @Test
    void refusesARepoNameThatIsNotOwnerSlashNameWithoutCallingOut() throws Exception {
        assertThat(oracle.execute(Map.of("repoName", "../../etc", "question", "q"))).startsWith("Error:");
        assertThat(oracle.execute(Map.of("repoName", "react", "question", "q"))).startsWith("Error:");
        assertThat(web.calls).isEmpty();
    }
}
