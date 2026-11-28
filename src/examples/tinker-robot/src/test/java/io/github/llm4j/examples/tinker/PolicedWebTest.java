package io.github.llm4j.examples.tinker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PolicedWebTest {

    private final PolicedWeb web = new PolicedWeb(Set.of("api.wheretheiss.at"));

    @Test
    void allowsHttpsToAListedHost() {
        assertThat(web.checked("https://api.wheretheiss.at/v1/satellites/25544").getHost())
                .isEqualTo("api.wheretheiss.at");
    }

    @Test
    void refusesPlainHttp() {
        assertThatThrownBy(() -> web.get("http://api.wheretheiss.at/v1", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("only uses HTTPS");
    }

    @Test
    void refusesAHostThatIsNotListed() {
        assertThatThrownBy(() -> web.get("https://169.254.169.254/latest/meta-data", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not on the allow-list");
    }

    @Test
    void refusesALookalikeHost() {
        assertThatThrownBy(() -> web.checked("https://api.wheretheiss.at.evil.example/v1"))
                .hasMessageContaining("not on the allow-list");
    }

    @Test
    void refusesAnExplicitPortOrUserInfo() {
        assertThatThrownBy(() -> web.checked("https://api.wheretheiss.at:8443/v1"))
                .hasMessageContaining("not on the allow-list");
        assertThatThrownBy(() -> web.checked("https://user@api.wheretheiss.at/v1"))
                .hasMessageContaining("not on the allow-list");
    }

    @Test
    void theDefaultListHoldsEverySenseHost() {
        assertThat(PolicedWeb.hostList())
                .contains("api.x.ai", "wttr.in", "earthquake.usgs.gov", "mcp.deepwiki.com")
                .isSorted();
    }
}
