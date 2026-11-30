package io.github.llm4j.businessdrive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.businessdrive.offline.Demo;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.businessdrive.workspace.Workspaces;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceTest {

    private static Workspace with(String productUrl, Map<String, Workspace.ChannelSettings> channels, List<Workspace.Person> people) {
        Workspace d = Demo.workspace();
        return new Workspace(d.id(), d.name(), productUrl, d.publicBaseUrl(), d.owner(), d.sender(), d.postalAddress(), d.mailSecret(),
                d.sources(), channels, d.credits(), people, "");
    }

    @Test
    void theDemoWorkspaceIsValid() {
        assertThat(Demo.workspace().channels()).containsOnlyKeys("linkedin", "x", "blog");
    }

    @Test
    void refusesAProductAddressThatIsNotHttps() {
        Workspace d = Demo.workspace();
        assertThatThrownBy(() -> with("http://ledgerline.example/", d.channels(), d.people()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("https");
    }

    @Test
    void refusesInstagramAsAPublishingChannelAndSaysWhy() {
        Workspace d = Demo.workspace();
        assertThatThrownBy(() -> with(d.productUrl(), Map.of("instagram", new Workspace.ChannelSettings("1", "s", Workspace.Ceiling.ASKS)), d.people()))
                .hasMessageContaining("needs an image");
    }

    @Test
    void refusesAWorkspaceWithNoAdmin() {
        Workspace d = Demo.workspace();
        assertThatThrownBy(() -> with(d.productUrl(), d.channels(),
                List.of(new Workspace.Person("Ravi", "ravi@ledgerline.example", Set.of(Workspace.Role.MARKETER), ""))))
                .hasMessageContaining("no admin");
    }

    @Test
    void aFacebookSourceNeedsTheNameOfItsToken() {
        assertThatThrownBy(() -> new Workspace.Source(Workspace.Source.Kind.FACEBOOK, "1234", ""))
                .hasMessageContaining("access token");
    }

    @Test
    void aReserveLargerThanTheAllowanceIsRefused() {
        assertThatThrownBy(() -> new Workspace.Credits(BigDecimal.ONE, BigDecimal.TEN, 80)).hasMessageContaining("reserve");
    }

    @Test
    void aTokenIsStoredOnlyAsItsHash() {
        assertThatThrownBy(() -> new Workspace.Person("Ravi", "ravi@ledgerline.example", Set.of(Workspace.Role.ADMIN), "bd_plain-token"))
                .hasMessageContaining("SHA-256");
    }

    @Test
    void loadsAWorkspaceFileAndChecksItsNameIsItsId(@TempDir Path dir) throws Exception {
        String json = """
                { "id": "acme", "name": "Acme", "productUrl": "https://acme.example/", "publicBaseUrl": "https://drive.acme.example",
                  "owner": "owner@acme.example", "sender": "news@acme.example", "postalAddress": "1 Road, Town", "mailSecret": "acme-sendgrid",
                  "sources": [ { "kind": "github", "location": "acme/widget" } ],
                  "channels": { "linkedin": { "target": "42", "secret": "acme-linkedin", "ceiling": "acts" } },
                  "credits": { "monthlyAllowance": 100, "perRunReserve": 3, "alertPercent": 80 },
                  "people": [ { "name": "Asha", "email": "asha@acme.example", "roles": ["admin"] } ] }
                """;
        Files.writeString(dir.resolve("acme.json"), json);
        assertThat(Workspaces.load(dir).require("acme").channels().get("linkedin").ceiling()).isEqualTo(Workspace.Ceiling.ACTS);

        Files.writeString(dir.resolve("other.json"), json);
        assertThatThrownBy(() -> Workspaces.load(dir)).hasMessageContaining("name the file acme.json");
    }

    @Test
    void theSampleWorkspaceInTheReadmeLoads() {
        Workspace acme = Workspaces.load(Path.of("workspaces.example")).require("acme");
        assertThat(acme.channels()).containsOnlyKeys("linkedin", "x", "facebook", "blog");
        assertThat(acme.sources()).hasSize(4);
    }

    @Test
    void aSecretIsNamedNeverGiven() {
        assertThatThrownBy(() -> new Workspace.ChannelSettings("1", "sk-live abc/def", Workspace.Ceiling.ASKS)).hasMessageContaining("names a secret");
    }

    @Test
    void aWorkspaceFileWithAnUnknownSettingIsRefused(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("acme.json"), "{ \"id\": \"acme\", \"autoApproveEverything\": true }");
        assertThatThrownBy(() -> Workspaces.load(dir)).hasMessageContaining("acme.json");
    }
}
