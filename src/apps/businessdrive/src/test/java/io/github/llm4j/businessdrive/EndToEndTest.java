package io.github.llm4j.businessdrive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.LLMClient;
import io.github.llm4j.businessdrive.offline.Demo;
import io.github.llm4j.businessdrive.offline.OfflineModels;
import io.github.llm4j.businessdrive.offline.RecordingConnectors;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.ContactBook;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.businessdrive.workspace.Workspaces;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.loom.host.RunRecord;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A whole campaign on the real Loom host, with stand-in models and channels that record: no key, no network. */
class EndToEndTest {

    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final int TOKENS_PER_CALL = 550;

    @TempDir Path dir;
    private RecordingConnectors connectors;
    private Drive drive;
    private BusinessDrive app;
    private final AtomicInteger modelCalls = new AtomicInteger();

    @BeforeEach
    void open() {
        connectors = new RecordingConnectors(RecordingConnectors.cannedWeb(Demo.pages()));
        Workspace d = Demo.workspace();
        Workspace w = new Workspace(d.id(), d.name(), d.productUrl(), d.publicBaseUrl(), d.owner(), d.sender(), d.postalAddress(), d.mailSecret(),
                d.sources(), d.channels(), d.credits(), List.of(d.people().get(0),
                        new Workspace.Person("Ravi", "ravi@ledgerline.example", Set.of(Workspace.Role.MARKETER), "")), "");
        byte[] key = new byte[Signer.MIN_KEY_BYTES];
        new SecureRandom().nextBytes(key);
        drive = new Drive(new Workspaces(List.of(w)), dir.resolve("workspaces"), connectors, Clock.fixed(NOW, ZoneOffset.UTC), "test", new Signer(key));
        app = new BusinessDrive(Path.of("businessdrive.loom"), dir.resolve("runs"), drive, counting(new OfflineModels()), null, b -> b.runner(Runnable::run));
    }

    @AfterEach
    void close() {
        app.close();
    }

    private LLMClientFactory counting(LLMClientFactory inner) {
        return model -> {
            LLMClient client = inner.createClient(model);
            return new LLMClient() {
                @Override
                public LLMResponse chat(LLMRequest request) {
                    modelCalls.incrementAndGet();
                    return client.chat(request);
                }

                @Override
                public Stream<LLMResponse> chatStream(LLMRequest request) {
                    return Stream.of(chat(request));
                }
            };
        };
    }

    private void approveEverything(String person) {
        for (int guard = 0; guard < 20 && !app.pending(Demo.WORKSPACE).isEmpty(); guard++) {
            Approval a = app.pending(Demo.WORKSPACE).get(0);
            app.answer(Demo.WORKSPACE, a.runId(), a.stepId(), true, person);
        }
    }

    @Test
    void aCampaignReadsTheSiteAsksForEachPostAndPublishesWhatIsApproved() {
        String run = app.start(Demo.WORKSPACE, "Campaign", "Ravi");

        List<Approval> waiting = app.pending(Demo.WORKSPACE);
        assertThat(waiting).singleElement().satisfies(a -> {
            assertThat(a.runId()).isEqualTo(run);
            assertThat(a.kind()).isEqualTo(Approval.Kind.POST);
            assertThat(a.prompt()).startsWith("Publish this post?").contains("Multi-currency invoices");
        });
        assertThat(connectors.posts()).isEmpty();

        approveEverything("Asha");

        assertThat(app.run(Demo.WORKSPACE, run)).get().extracting(RunRecord::status).isEqualTo(RunRecord.Status.COMPLETED);
        assertThat(connectors.posts()).extracting(RecordingConnectors.Post::channel).containsExactly("blog", "linkedin", "x");
        assertThat(connectors.posts()).allSatisfy(p -> assertThat(p.text()).contains("https://drive.ledgerline.example/go/"));
        WorkspaceData data = drive.data(Demo.WORKSPACE);
        assertThat(data.trust().standing("x").streak()).isEqualTo(1);
        assertThat(data.audit().entries()).filteredOn(e -> e.kind() == AuditLog.Kind.PUBLISHED).hasSize(3)
                .allSatisfy(e -> assertThat(e.run()).isEqualTo(run));
    }

    @Test
    void everyModelCallIsChargedToTheMonthOnceAcrossAPauseAndAResume() {
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        approveEverything("Asha");
        WorkspaceData data = drive.data(Demo.WORKSPACE);
        assertThat(data.credits().runs(drive.month())).isEqualTo(1);
        assertThat(data.credits().tokens(drive.month())).isEqualTo((long) modelCalls.get() * TOKENS_PER_CALL);
    }

    @Test
    void theNextCampaignAnnouncesTheNextFeature() {
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        approveEverything("Asha");
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        assertThat(app.pending(Demo.WORKSPACE).get(0).prompt()).contains("Automatic reminders");
    }

    @Test
    void onlyABrandApproverMayApproveAPostAndOnlyAMarketerOrAdminMayStartARun() {
        assertThatThrownBy(() -> app.start(Demo.WORKSPACE, "Campaign", "Nobody")).isInstanceOf(SecurityException.class);
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        Approval a = app.pending(Demo.WORKSPACE).get(0);
        assertThatThrownBy(() -> app.answer(Demo.WORKSPACE, a.runId(), a.stepId(), true, "Ravi"))
                .isInstanceOf(SecurityException.class).hasMessageContaining("BRAND_APPROVER");
        assertThat(connectors.posts()).isEmpty();
    }

    @Test
    void aDeclinedPostIsNotPublishedAndTheChannelStartsAgainFromZero() {
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        Approval first = app.pending(Demo.WORKSPACE).get(0);
        app.answer(Demo.WORKSPACE, first.runId(), first.stepId(), false, "Asha");
        approveEverything("Asha");
        assertThat(connectors.posts()).extracting(RecordingConnectors.Post::channel).containsExactly("linkedin", "x");
        assertThat(drive.data(Demo.WORKSPACE).trust().standing("blog").declines()).isEqualTo(1);
    }

    @Test
    void whileFrozenNothingCanBeApprovedButADeclineStillWorks() {
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        assertThatThrownBy(() -> app.freeze(Demo.WORKSPACE, "Ravi")).isInstanceOf(SecurityException.class);
        app.freeze(Demo.WORKSPACE, "Asha");
        Approval first = app.pending(Demo.WORKSPACE).get(0);
        assertThatThrownBy(() -> app.answer(Demo.WORKSPACE, first.runId(), first.stepId(), true, "Asha"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("sends are stopped");
        assertThat(app.pending(Demo.WORKSPACE)).hasSize(1);
        app.answer(Demo.WORKSPACE, first.runId(), first.stepId(), false, "Asha");
        assertThat(connectors.posts()).isEmpty();
        assertThat(drive.data(Demo.WORKSPACE).audit().entries()).extracting(AuditLog.Entry::kind).contains(AuditLog.Kind.FROZEN, AuditLog.Kind.DECLINED);
    }

    @Test
    void whatWaitedWhileFrozenNeedsItsApprovalAfterResumingAndResumingNeedsAReason() {
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        app.freeze(Demo.WORKSPACE, "Asha");
        assertThatThrownBy(() -> app.resume(Demo.WORKSPACE, "Asha", " ")).hasMessageContaining("say why");
        app.resume(Demo.WORKSPACE, "Asha", "checked the queue");
        assertThat(connectors.posts()).isEmpty();
        assertThat(app.pending(Demo.WORKSPACE)).hasSize(1);
        approveEverything("Asha");
        assertThat(connectors.posts()).hasSize(3);
        assertThat(drive.data(Demo.WORKSPACE).audit().entries()).filteredOn(e -> e.kind() == AuditLog.Kind.UNFROZEN)
                .singleElement().satisfies(e -> assertThat(e.text()).isEqualTo("checked the queue"));
    }

    @Test
    void eachApprovalComesWithTheExactDraftItsEvidenceAndItsTrust() {
        String run = app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        var draft = drive.data(Demo.WORKSPACE).drafts().of(run).orElseThrow();
        assertThat(draft.kind()).isEqualTo("post");
        assertThat(draft.channel()).isEqualTo("blog");
        assertThat(draft.text()).startsWith("# ").contains("https://drive.ledgerline.example/go/");
        assertThat(draft.evidence()).isEqualTo("Send invoices in any of 30 currencies, with exchange rates updated every hour");
        assertThat(draft.source()).isEqualTo(Demo.SITE);
        assertThat(draft.trust()).isEqualTo("always asks");
        assertThat(draft.checked()).isEqualTo("none");
    }

    @Test
    void anOutreachDraftShowsTheWholeEmailAsItWillGoOut() {
        drive.data(Demo.WORKSPACE).contacts().add(new ContactBook.Contact("ana@example.com", "Ana", "webinar form", NOW.toString(), true));
        String run = app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        approveUntil("newsletter");
        var draft = drive.data(Demo.WORKSPACE).drafts().of(run).orElseThrow();
        assertThat(draft.kind()).isEqualTo("newsletter");
        assertThat(draft.to()).isEqualTo("1 opted-in contacts");
        assertThat(draft.text()).startsWith("Subject: ").contains("Ledgerline Ltd, 1 Example Street").contains("{their own unsubscribe link}");
    }

    private void approveUntil(String kind) {
        for (int guard = 0; guard < 20; guard++) {
            Approval a = app.pending(Demo.WORKSPACE).get(0);
            if (drive.data(Demo.WORKSPACE).drafts().of(a.runId()).map(d -> d.kind().equals(kind)).orElse(false)) return;
            app.answer(Demo.WORKSPACE, a.runId(), a.stepId(), true, "Asha");
        }
    }

    @Test
    void aNewsletterToOptedInContactsWaitsForCompliance() {
        drive.data(Demo.WORKSPACE).contacts().add(new ContactBook.Contact("ana@example.com", "Ana", "webinar form", NOW.toString(), true));
        app.start(Demo.WORKSPACE, "Campaign", "Ravi");
        approveEverything("Asha");
        assertThat(connectors.mail()).extracting(m -> m.to()).containsExactly("ana@example.com");
        assertThat(drive.data(Demo.WORKSPACE).audit().entries()).extracting(AuditLog.Entry::kind).contains(AuditLog.Kind.NEWSLETTER_SENT);
    }

    @Test
    void theWeeklyReportIsEmailedToTheOwnerOncePerWeek() {
        app.start(Demo.WORKSPACE, "WeeklyReport", "Ravi");
        app.start(Demo.WORKSPACE, "WeeklyReport", "Ravi");
        assertThat(connectors.mail()).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo("owner@ledgerline.example");
            assertThat(m.text()).contains("Leads in the last 7 days");
        });
        assertThat(modelCalls.get()).isZero();
    }
}
