package io.github.llm4j.businessdrive.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.businessdrive.BusinessDrive;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.Signer;
import io.github.llm4j.businessdrive.offline.Demo;
import io.github.llm4j.businessdrive.offline.OfflineModels;
import io.github.llm4j.businessdrive.offline.RecordingConnectors;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.ContactBook;
import io.github.llm4j.businessdrive.store.LinkBook;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.businessdrive.workspace.Workspaces;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DriveServerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ASHA = "bd_asha-test-token";
    private static final String RAVI = "bd_ravi-test-token";
    private static final String LEADS = "bd_lead-test-token";

    @TempDir Path dir;
    private Drive drive;
    private BusinessDrive app;
    private DriveServer server;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void open() throws Exception {
        Workspace d = Demo.workspace();
        Workspace w = new Workspace(d.id(), d.name(), d.productUrl(), d.publicBaseUrl(), d.owner(), d.sender(), d.postalAddress(), d.mailSecret(),
                d.sources(), d.channels(), d.credits(), List.of(
                        new Workspace.Person("Asha", "asha@ledgerline.example", Set.of(Workspace.Role.ADMIN, Workspace.Role.BRAND_APPROVER, Workspace.Role.COMPLIANCE), AuditLog.sha256(ASHA)),
                        new Workspace.Person("Ravi", "ravi@ledgerline.example", Set.of(Workspace.Role.MARKETER), AuditLog.sha256(RAVI))),
                AuditLog.sha256(LEADS));
        byte[] key = new byte[Signer.MIN_KEY_BYTES];
        new SecureRandom().nextBytes(key);
        drive = new Drive(new Workspaces(List.of(w)), dir.resolve("ws"), new RecordingConnectors(RecordingConnectors.cannedWeb(Demo.pages())),
                Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC), "test", new Signer(key));
        app = new BusinessDrive(Path.of("businessdrive.loom"), dir.resolve("runs"), drive, new OfflineModels(), null, b -> b.runner(Runnable::run));
        server = new DriveServer(app, new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        server.start();
    }

    @AfterEach
    void close() {
        server.close();
        app.close();
    }

    private HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> r) throws Exception {
        return JSON.readTree(r.body());
    }

    @Test
    void theApiAnswersNobodyWithoutAToken() throws Exception {
        assertThat(call("GET", "/api/workspaces", null, null).statusCode()).isEqualTo(403);
        assertThat(call("GET", "/api/workspaces/default/overview", "bd_wrong", null).statusCode()).isEqualTo(403);
        assertThat(call("GET", "/api/workspaces/default/overview", ASHA, null).statusCode()).isEqualTo(200);
    }

    @Test
    void listsTheWorkspacesAPersonWorksOnWithTheirRoles() throws Exception {
        JsonNode mine = json(call("GET", "/api/workspaces", RAVI, null));
        assertThat(mine.get(0).path("id").asText()).isEqualTo("default");
        assertThat(mine.get(0).path("roles").toString()).isEqualTo("[\"marketer\"]");
    }

    @Test
    void aMarketerStartsARunAndOnlyABrandApproverApprovesItsPost() throws Exception {
        HttpResponse<String> started = call("POST", "/api/workspaces/default/runs", RAVI, "{\"workflow\":\"Campaign\"}");
        assertThat(started.statusCode()).isEqualTo(202);
        JsonNode approval = json(call("GET", "/api/workspaces/default/approvals", RAVI, null)).get(0);
        assertThat(approval.path("kind").asText()).isEqualTo("post");
        assertThat(approval.path("role").asText()).isEqualTo("brand_approver");
        String answer = "{\"runId\":\"" + approval.path("runId").asText() + "\",\"stepId\":\"" + approval.path("stepId").asText() + "\",\"decision\":\"approve\"}";
        assertThat(call("POST", "/api/workspaces/default/approvals", RAVI, answer).statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/workspaces/default/approvals", ASHA, answer).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/workspaces/default/approvals", ASHA, answer.replace("approve", "maybe")).statusCode()).isEqualTo(400);
    }

    @Test
    void aTrackedLinkCountsTheClickAndSendsTheReaderOnWithTags() throws Exception {
        LinkBook.Link link = drive.data("default").links().create("linkedin", "Automatic reminders", Instant.now());
        HttpResponse<String> r = call("GET", "/go/" + link.code(), null, null);
        assertThat(r.statusCode()).isEqualTo(302);
        assertThat(r.headers().firstValue("Location")).get().asString()
                .startsWith("https://ledgerline.example/?utm_source=businessdrive&utm_medium=linkedin&utm_campaign=Automatic+reminders&utm_content=" + link.code());
        assertThat(drive.data("default").links().find(link.code()).get().clicks()).isEqualTo(1);
        assertThat(call("GET", "/go/nope", null, null).statusCode()).isEqualTo(404);
    }

    @Test
    void anUnsubscribeLinkOptsOutExactlyItsAddressWithOneClick() throws Exception {
        String token = drive.signer().token("default", "ana@example.com");
        HttpResponse<String> page = call("GET", "/u/default/" + token, null, null);
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("<form method=\"post\">");
        assertThat(drive.data("default").contacts().isSuppressed("ana@example.com")).isFalse();
        assertThat(call("POST", "/u/default/" + token, null, "List-Unsubscribe=One-Click").statusCode()).isEqualTo(200);
        assertThat(drive.data("default").contacts().isSuppressed("ana@example.com")).isTrue();
        assertThat(call("POST", "/u/default/" + token.substring(0, token.length() - 2) + "xx", null, "").statusCode()).isEqualTo(404);
    }

    @Test
    void aLeadNeedsTheWorkspacesLeadTokenAndIsAttributedToItsLink() throws Exception {
        LinkBook.Link link = drive.data("default").links().create("x", "Multi-currency invoices", Instant.now());
        String lead = "{\"email\":\"cy@example.com\",\"code\":\"" + link.code() + "\",\"source\":\"signup form\"}";
        assertThat(call("POST", "/leads/default", "bd_wrong", lead).statusCode()).isEqualTo(403);
        HttpResponse<String> r = call("POST", "/leads/default", LEADS, lead);
        assertThat(r.statusCode()).isEqualTo(201);
        assertThat(json(r).path("channel").asText()).isEqualTo("x");
        assertThat(call("POST", "/leads/default", LEADS, "{\"email\":\"not an address\"}").statusCode()).isEqualTo(400);
    }

    @Test
    void contactsAreForComplianceAndAnEraseSuppressesTheAddress() throws Exception {
        String contact = "{\"email\":\"ana@example.com\",\"name\":\"Ana\",\"consentSource\":\"webinar form\",\"consentAt\":\"2026-11-01T00:00:00Z\",\"confirmed\":true}";
        assertThat(call("POST", "/api/workspaces/default/contacts", RAVI, contact).statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/workspaces/default/contacts", ASHA, contact).statusCode()).isEqualTo(201);
        assertThat(call("POST", "/api/workspaces/default/contacts", ASHA, contact.replace(",\"consentSource\":\"webinar form\"", "")).statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/workspaces/default/contacts/erase", ASHA, "{\"email\":\"ana@example.com\"}").statusCode()).isEqualTo(200);
        assertThat(drive.data("default").contacts().isSuppressed("ana@example.com")).isTrue();
        assertThat(call("POST", "/api/workspaces/default/contacts", ASHA, contact).statusCode()).isEqualTo(409);
        assertThat(drive.data("default").contacts().find("ana@example.com")).isEmpty();
    }

    @Test
    void onlyAnAdminFreezesTheWorkspace() throws Exception {
        assertThat(call("POST", "/api/workspaces/default/freeze", RAVI, "{\"on\":true}").statusCode()).isEqualTo(403);
        assertThat(json(call("POST", "/api/workspaces/default/freeze", ASHA, "{\"on\":true}")).path("frozen").asBoolean()).isTrue();
        assertThat(json(call("GET", "/api/workspaces/default/overview", RAVI, null)).path("frozen").asBoolean()).isTrue();
    }

    @Test
    void resumingSendsNeedsAReason() throws Exception {
        call("POST", "/api/workspaces/default/freeze", ASHA, "{\"on\":true}");
        assertThat(call("POST", "/api/workspaces/default/freeze", ASHA, "{\"on\":false}").statusCode()).isEqualTo(400);
        assertThat(json(call("POST", "/api/workspaces/default/freeze", ASHA, "{\"on\":false,\"reason\":\"queue checked\"}")).path("frozen").asBoolean()).isFalse();
    }

    @Test
    void theStateDocumentCarriesWhatTheConsoleShowsAndTheExactDraft() throws Exception {
        call("POST", "/api/workspaces/default/runs", RAVI, "{\"workflow\":\"Campaign\"}");
        JsonNode state = json(call("GET", "/api/workspaces/default/state", RAVI, null));
        assertThat(state.path("workspace").path("user").path("name").asText()).isEqualTo("Ravi");
        assertThat(state.path("workspace").path("sendState").asText()).isEqualTo("live");
        assertThat(state.path("agents")).hasSize(5);
        assertThat(state.path("value").path("crmConnected").asBoolean()).isFalse();
        assertThat(state.path("decide").get(0).path("canAnswer").asBoolean()).isFalse();
        JsonNode decision = json(call("GET", "/api/workspaces/default/state", ASHA, null)).path("decide").get(0);
        assertThat(decision.path("expectedValue").isNull()).isTrue();
        assertThat(decision.path("draft").path("text").asText()).startsWith("# ").contains("/go/");
        assertThat(decision.path("draft").path("evidence").asText()).contains("30 currencies");
        // the step's exact arguments, unmasked, straight from Loom: the tracked link is there, not [URL]
        assertThat(decision.path("arguments").path("channel").asText()).isEqualTo("blog");
        assertThat(decision.path("arguments").path("text").asText()).contains("https://drive.ledgerline.example/go/").doesNotContain("[URL]");
        assertThat(decision.path("question").asText()).doesNotContain("https://drive.ledgerline.example/go/");
        assertThat(json(call("GET", "/api/workspaces/default/state", ASHA, null)).path("decide").get(0).path("canAnswer").asBoolean()).isTrue();
    }

    @Test
    void someoneWhoMayNotApproveSeesOnlyTheMaskedQuestion() throws Exception {
        call("POST", "/api/workspaces/default/runs", RAVI, "{\"workflow\":\"Campaign\"}");
        JsonNode decision = json(call("GET", "/api/workspaces/default/state", RAVI, null)).path("decide").get(0);
        assertThat(decision.path("canAnswer").asBoolean()).isFalse();
        assertThat(decision.path("arguments").size()).isZero();
        assertThat(decision.path("draft").isNull()).isTrue();
        assertThat(decision.path("question").asText()).doesNotContain("https://drive.ledgerline.example/go/");
    }

    @Test
    void aLeadsAddressIsStoredAsContactsAreCompared() throws Exception {
        call("POST", "/leads/default", LEADS, "{\"email\":\" Jane@Acme.COM \",\"source\":\"form\"}");
        assertThat(drive.data("default").links().leadsSince(java.time.Instant.EPOCH)).singleElement()
                .satisfies(l -> assertThat(l.email()).isEqualTo("jane@acme.com"));
    }

    @Test
    void theConsoleIsServedUnderAStrictPolicy() throws Exception {
        HttpResponse<String> page = call("GET", "/", null, null);
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("/console/console.js");
        assertThat(page.headers().firstValue("Content-Security-Policy")).get().asString().contains("script-src 'self'").contains("frame-ancestors 'none'");
        assertThat(call("GET", "/console/console.js", null, null).headers().firstValue("Content-Type")).get().asString().startsWith("text/javascript");
        assertThat(call("GET", "/console/tokens.css", null, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/console/..%2F..%2Fpom.xml", null, null).statusCode()).isEqualTo(404);
        assertThat(call("GET", "/console/missing.js", null, null).statusCode()).isEqualTo(404);
    }

    @Test
    void anOversizedOrMalformedBodyIsRefused() throws Exception {
        assertThat(call("POST", "/api/workspaces/default/runs", RAVI, "x".repeat(DriveServer.MAX_BODY + 10)).statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/workspaces/default/runs", RAVI, "[1,2]").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/workspaces/default/runs", RAVI, "{\"workflow\":\"DeleteEverything\"}").statusCode()).isEqualTo(400);
        assertThat(call("GET", "/api/workspaces/default/nothing", RAVI, null).statusCode()).isEqualTo(404);
    }

    @Test
    void errorsNeverEchoAToken() throws Exception {
        HttpResponse<String> r = call("GET", "/api/workspaces/default/overview", "bd_secret-looking-value", null);
        assertThat(r.body()).doesNotContain("bd_secret-looking-value");
        assertThat(ContactBook.normalise("A@B.example")).isEqualTo("a@b.example");
    }
}
