package io.github.llm4j.businessdrive.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LedgersTest {

    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

    @Test
    void aRunIsChargedOnlyTheIncreaseInItsCumulativeSpend() {
        CreditLedger ledger = new CreditLedger(null);
        ledger.charge(NOV, "run-1", new BigDecimal("0.40"), 1000);
        ledger.charge(NOV, "run-1", new BigDecimal("0.40"), 1000);
        ledger.charge(NOV, "run-1", new BigDecimal("0.50"), 1200);
        ledger.charge(NOV, "run-2", new BigDecimal("0.20"), 300);
        assertThat(ledger.spent(NOV)).isEqualByComparingTo("0.70");
        assertThat(ledger.tokens(NOV)).isEqualTo(1500);
        assertThat(ledger.runs(NOV)).isEqualTo(2);
        assertThat(ledger.spent(NOV.plusMonths(1))).isEqualByComparingTo("0");
    }

    @Test
    void eachCrewMemberIsChargedOnlyItsOwnIncrease() {
        CreditLedger ledger = new CreditLedger(null);
        ledger.charge(NOV, "run-1", new BigDecimal("0.30"), 100, java.util.Map.of("writer", new BigDecimal("0.20"), "scout", new BigDecimal("0.10")));
        ledger.charge(NOV, "run-1", new BigDecimal("0.50"), 200, java.util.Map.of("writer", new BigDecimal("0.35"), "scout", new BigDecimal("0.10"), "checker", new BigDecimal("0.05")));
        assertThat(ledger.spentByCrew(NOV)).containsOnlyKeys("writer", "scout", "checker");
        assertThat(ledger.spentByCrew(NOV).get("writer")).isEqualByComparingTo("0.35");
        assertThat(ledger.spentByCrew(NOV).get("scout")).isEqualByComparingTo("0.10");
        assertThat(ledger.spent(NOV)).isEqualByComparingTo("0.50");
    }

    @Test
    void aRunThatPausesAcrossTheEndOfAMonthIsChargedOnceInAll() {
        CreditLedger ledger = new CreditLedger(null);
        ledger.charge(NOV, "run-1", new BigDecimal("0.40"), 1000);
        ledger.charge(NOV.plusMonths(1), "run-1", new BigDecimal("0.55"), 1300);
        assertThat(ledger.spent(NOV)).isEqualByComparingTo("0.40");
        assertThat(ledger.spent(NOV.plusMonths(1))).isEqualByComparingTo("0.15");
        assertThat(ledger.tokens(NOV.plusMonths(1))).isEqualTo(300);
    }

    @Test
    void theLedgerSurvivesARestart(@TempDir Path dir) {
        new CreditLedger(dir.resolve("credits.json")).charge(NOV, "run-1", new BigDecimal("1.25"), 10);
        assertThat(new CreditLedger(dir.resolve("credits.json")).spent(NOV)).isEqualByComparingTo("1.25");
    }

    @Test
    void aChannelEarnsTheRightToPostOnItsOwnOnlyAfterTenApprovalsInARow() {
        TrustLedger trust = new TrustLedger(null);
        for (int i = 0; i < TrustLedger.PROMOTE_AFTER - 1; i++) trust.approved("x");
        assertThat(trust.next("x", true).acts()).isFalse();
        trust.approved("x");
        assertThat(trust.next("x", true).acts()).isTrue();
    }

    @Test
    void theCeilingWinsOverAnyRecord() {
        TrustLedger trust = new TrustLedger(null);
        for (int i = 0; i < 50; i++) trust.approved("blog");
        assertThat(trust.next("blog", false)).satisfies(d -> {
            assertThat(d.acts()).isFalse();
            assertThat(d.reason()).contains("ceiling");
        });
    }

    @Test
    void oneDeclineSendsAChannelBackToAskingFromZero() {
        TrustLedger trust = new TrustLedger(null);
        for (int i = 0; i < TrustLedger.PROMOTE_AFTER; i++) trust.approved("x");
        trust.declined("x");
        assertThat(trust.standing("x").level()).isEqualTo(TrustLedger.Level.ASKS);
        assertThat(trust.standing("x").streak()).isZero();
        assertThat(trust.next("x", true).acts()).isFalse();
    }

    @Test
    void aChannelThatPostsOnItsOwnIsStillSpotChecked() {
        TrustLedger trust = new TrustLedger(null);
        for (int i = 0; i < TrustLedger.PROMOTE_AFTER; i++) trust.approved("x");
        int onItsOwn = 0;
        while (trust.next("x", true).acts()) {
            trust.postedOnItsOwn("x");
            onItsOwn++;
        }
        assertThat(onItsOwn).isEqualTo(TrustLedger.SPOT_CHECK_EVERY - 1);
        assertThat(trust.next("x", true).reason()).contains("spot check");
        trust.approved("x");
        assertThat(trust.next("x", true).acts()).isTrue();
    }

    @Test
    void suppressionWinsOverAnImportAndAnEraseIsNeverUndone() {
        ContactBook book = new ContactBook(null);
        book.add(new ContactBook.Contact("Ana@Example.com", "Ana", "webinar form", NOW.toString(), true));
        book.add(new ContactBook.Contact("ben@example.com", "Ben", "trade show", NOW.toString(), false));
        assertThat(book.mailable()).extracting(ContactBook.Contact::email).containsExactly("ana@example.com");

        book.erase("ana@example.com");
        assertThat(book.add(new ContactBook.Contact("ana@example.com", "Ana", "import", NOW.toString(), true))).isFalse();
        assertThat(book.mailable()).isEmpty();
        assertThat(book.isSuppressed("ANA@example.com")).isTrue();
        assertThat(book.isSuppressed("not an address")).isTrue();
    }

    @Test
    void aSendIsClaimedOnce() {
        SendLog log = new SendLog(null);
        assertThat(log.claim("outreach:a@b.example", NOW)).isTrue();
        assertThat(log.claim("outreach:a@b.example", NOW)).isFalse();
        assertThat(log.countSince("outreach:", NOW.minusSeconds(60))).isEqualTo(1);
    }

    @Test
    void aLeadIsAttributedToTheChannelAndFeatureOfItsLink() {
        LinkBook links = new LinkBook(null);
        LinkBook.Link link = links.create("linkedin", "Automatic reminders", NOW);
        links.click(link.code());
        links.lead(link.code(), "ana@example.com", "signup form", NOW);
        links.lead("unknown", "ben@example.com", "signup form", NOW);
        assertThat(links.byChannel(NOW.minusSeconds(1)).get("linkedin")).isEqualTo(new LinkBook.ChannelStats(1, 1, 1));
        assertThat(links.byChannel(NOW.minusSeconds(1)).get("untracked").leads()).isEqualTo(1);
        assertThat(links.leadsByFeature(NOW.minusSeconds(1))).containsEntry("Automatic reminders", 1);
        assertThat(link.code()).hasSize(10).matches("[A-Za-z0-9]+");
    }

    @Test
    void theFreezeSwitchIsAFileOthersCanSee(@TempDir Path dir) {
        new WorkspaceData(dir).freeze(true);
        assertThat(new WorkspaceData(dir).frozen()).isTrue();
        new WorkspaceData(dir).freeze(false);
        assertThat(new WorkspaceData(dir).frozen()).isFalse();
    }

    @Test
    void theAuditLogKeepsTheExactTextAndItsHash(@TempDir Path dir) {
        AuditLog log = new AuditLog(dir.resolve("audit.jsonl"));
        log.append(new AuditLog.Entry(NOW.toString(), "run-1", AuditLog.Kind.PUBLISHED, "x", "person", "f", "Hello", AuditLog.sha256("Hello"), "p", "id"));
        assertThat(new AuditLog(dir.resolve("audit.jsonl")).entries()).singleElement().satisfies(e -> {
            assertThat(e.text()).isEqualTo("Hello");
            assertThat(e.textSha256()).isEqualTo("185f8db32271fe25f561a6fc938b2e264306ec304eda518007d1764826381969");
        });
    }
}
