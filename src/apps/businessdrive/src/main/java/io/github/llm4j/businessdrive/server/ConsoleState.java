package io.github.llm4j.businessdrive.server;

import io.github.llm4j.businessdrive.Approval;
import io.github.llm4j.businessdrive.BusinessDrive;
import io.github.llm4j.businessdrive.Crew;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.ContactBook;
import io.github.llm4j.businessdrive.store.DraftBook;
import io.github.llm4j.businessdrive.store.FeatureCatalog;
import io.github.llm4j.businessdrive.store.LinkBook;
import io.github.llm4j.businessdrive.store.TrustLedger;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.loom.host.RunRecord;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Everything the console shows for one workspace and one person, in one document, built only from
 * what BusinessDrive records. Where it has no data (deals and pipeline need a CRM; an expected value
 * needs history) it says so with a flag, and never fills the gap with a guess.
 */
final class ConsoleState {

    private static final Duration WEEK = Duration.ofDays(7);
    private static final Duration MONTH = Duration.ofDays(30);
    private static final int ACTIVITY = 30;
    private static final int RUNS = 25;
    private static final int LEADS = 50;

    private ConsoleState() {}

    static Map<String, Object> of(BusinessDrive app, Workspace w, Workspace.Person person) {
        Drive drive = app.drive();
        WorkspaceData data = drive.data(w.id());
        Instant now = drive.now();
        Instant monthStart = drive.month().atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        List<AuditLog.Entry> audit = data.audit().entries();
        List<Approval> pending = app.pending(w.id());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("asOf", now.toString());
        out.put("workspace", workspace(w, data, person));
        out.put("fuel", fuel(drive, w, data));
        out.put("value", value(data, audit, monthStart, now, data.credits().spent(drive.month())));
        out.put("decide", decide(app, data, pending, person));
        out.put("agents", agents(app, w, data, audit, pending, now, drive));
        out.put("trust", trust(w, data));
        out.put("activity", activity(audit));
        out.put("people", people(data, now));
        out.put("features", features(data));
        out.put("leads", leads(data, monthStart));
        out.put("runs", app.runs(w.id()).stream().limit(RUNS).map(ConsoleState::run).toList());
        out.put("settings", settings(app, w));
        out.put("ledger", ledger(audit, now));
        return out;
    }

    private static Map<String, Object> workspace(Workspace w, WorkspaceData data, Workspace.Person person) {
        String[] words = w.name().split("\\s+");
        String shortName = words.length > 1 ? ("" + words[0].charAt(0) + words[1].charAt(0)) : w.name().substring(0, Math.min(2, w.name().length()));
        return Map.of("id", w.id(), "name", w.name(), "short", shortName, "sendState", data.frozen() ? "frozen" : "live",
                "user", Map.of("name", person.name(), "initials", initials(person.name()),
                        "roles", person.roles().stream().map(r -> r.name().toLowerCase(Locale.ROOT)).sorted().toList()));
    }

    private static Map<String, Object> fuel(Drive drive, Workspace w, WorkspaceData data) {
        BigDecimal spent = data.credits().spent(drive.month());
        BigDecimal allowance = w.credits().monthlyAllowance();
        int pct = spent.multiply(BigDecimal.valueOf(100)).divide(allowance, 0, RoundingMode.HALF_UP).intValue();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", drive.month().toString());
        out.put("spentUsd", spent);
        out.put("allowanceUsd", allowance);
        out.put("reserveUsd", w.credits().perRunReserve());
        out.put("pct", Math.min(pct, 100));
        out.put("alertPct", w.credits().alertPercent());
        out.put("tokens", data.credits().tokens(drive.month()));
        out.put("runs", data.credits().runs(drive.month()));
        out.put("byCrewUsd", data.credits().spentByCrew(drive.month()));
        out.put("priced", drive.priced());
        return out;
    }

    private static Map<String, Object> value(WorkspaceData data, List<AuditLog.Entry> audit, Instant monthStart, Instant now, BigDecimal spent) {
        int leadsMonth = data.links().leadsSince(monthStart).size();
        Map<String, LinkBook.ChannelStats> byChannel = data.links().byChannel(monthStart);
        int clicks = byChannel.values().stream().mapToInt(LinkBook.ChannelStats::clicks).sum();
        long stories = audit.stream().filter(e -> e.kind() == AuditLog.Kind.PUBLISHED && !Instant.parse(e.at()).isBefore(monthStart)).count();
        long newsletters = audit.stream().filter(e -> e.kind() == AuditLog.Kind.NEWSLETTER_SENT && !Instant.parse(e.at()).isBefore(monthStart)).count();
        long outreach = audit.stream().filter(e -> e.kind() == AuditLog.Kind.OUTREACH_SENT && !Instant.parse(e.at()).isBefore(monthStart)).count();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("leadsWeek", data.links().leadsSince(now.minus(WEEK)).size());
        out.put("leadsMonth", leadsMonth);
        out.put("clicksMonth", clicks);
        out.put("spentUsd", spent);
        out.put("costPerLeadUsd", leadsMonth == 0 ? null : spent.divide(BigDecimal.valueOf(leadsMonth), 2, RoundingMode.HALF_UP));
        out.put("crmConnected", false);
        out.put("attribution", "the tracked BusinessDrive link the lead came through");
        out.put("chain", List.of(
                Map.of("stage", "features", "label", "features found", "value", data.catalog().book().features().size()),
                Map.of("stage", "stories", "label", "posts published", "value", stories),
                Map.of("stage", "emails", "label", "newsletters and first emails", "value", newsletters + outreach),
                Map.of("stage", "clicks", "label", "clicks", "value", clicks),
                Map.of("stage", "leads", "label", "leads", "value", leadsMonth)));
        List<Map<String, Object>> channels = new ArrayList<>();
        byChannel.forEach((c, s) -> channels.add(Map.of("channel", c, "posts", s.links(), "clicks", s.clicks(), "leads", s.leads())));
        out.put("byChannel", channels);
        return out;
    }

    private static List<Map<String, Object>> decide(BusinessDrive app, WorkspaceData data, List<Approval> pending, Workspace.Person person) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Approval a : pending) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("runId", a.runId());
            d.put("stepId", a.stepId());
            d.put("kind", a.kind().name().toLowerCase(Locale.ROOT));
            d.put("role", a.kind().role().name().toLowerCase(Locale.ROOT));
            boolean canAnswer = person.roles().contains(a.kind().role());
            d.put("canAnswer", canAnswer);
            d.put("asked", a.asked());
            d.put("question", a.prompt());
            d.put("bulkAllowed", false);
            d.put("expectedValue", null);
            // the exact, unmasked text and arguments only for someone who may approve them (the
            // contract of Loom's payload); everyone else sees the question, which masks personal data
            d.put("arguments", canAnswer ? app.arguments(a.workspace(), a.runId(), a.stepId()).orElse(Map.of()) : Map.of());
            Optional<DraftBook.Draft> draft = canAnswer ? data.drafts().of(a.runId()) : Optional.empty();
            d.put("draft", draft.filter(x -> matches(x, a)).map(ConsoleState::draft).orElse(null));
            out.add(d);
        }
        return out;
    }

    private static boolean matches(DraftBook.Draft draft, Approval a) {
        return switch (a.kind()) {
            case POST -> draft.kind().equals("post");
            case NEWSLETTER -> draft.kind().equals("newsletter");
            case OUTREACH -> draft.kind().equals("outreach");
            case OTHER -> false;
        };
    }

    private static Map<String, Object> draft(DraftBook.Draft d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", d.channel());
        out.put("title", d.title());
        out.put("text", d.text());
        out.put("to", d.to());
        out.put("chars", d.text().length());
        out.put("link", d.link());
        out.put("feature", d.feature());
        out.put("evidence", d.evidence());
        out.put("source", d.source());
        out.put("policy", Map.of("version", d.policies(), "result", "passed", "rewritten", "rewritten".equals(d.checked())));
        out.put("trust", Map.of("streak", d.streak(), "label", d.trust(), "note", d.trustNote(), "needed", TrustLedger.PROMOTE_AFTER));
        out.put("putUp", d.at());
        return out;
    }

    private static List<Map<String, Object>> agents(BusinessDrive app, Workspace w, WorkspaceData data, List<AuditLog.Entry> audit,
                                                    List<Approval> pending, Instant now, Drive drive) {
        Map<Crew, String> states = app.crewStates(w.id());
        Map<String, BigDecimal> fuel = data.credits().spentByCrew(drive.month());
        Instant weekAgo = now.minus(WEEK);
        long sentWeek = audit.stream().filter(e -> isSend(e) && !Instant.parse(e.at()).isBefore(weekAgo)).count();
        long refusedWeek = audit.stream().filter(e -> e.kind() == AuditLog.Kind.REFUSED && !Instant.parse(e.at()).isBefore(weekAgo)).count();
        long outreachWeek = data.sends().countSince("outreach:", weekAgo);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Crew c : List.of(Crew.SCOUT, Crew.WRITER, Crew.CHECKER, Crew.PUBLISHER, Crew.PROSPECTOR)) {
            String headline = switch (c) {
                case SCOUT -> plural(data.catalog().book().features().size(), "feature") + " found, each with its source";
                case WRITER -> plural(data.drafts().all().size(), "draft") + " put up for a decision";
                case CHECKER -> plural(refusedWeek, "send") + " refused in code this week";
                case PUBLISHER -> sentWeek + " sent this week · " + pending.size() + " waiting on people";
                case PROSPECTOR -> plural(outreachWeek, "first email") + " this week";
                default -> "";
            };
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("id", c.label());
            a.put("name", c.name());
            a.put("role", c.role());
            a.put("state", data.frozen() && c == Crew.PUBLISHER ? "held" : states.get(c));
            a.put("fuelUsd", fuel.getOrDefault(c.label(), BigDecimal.ZERO));
            a.put("headline", headline);
            out.add(a);
        }
        return out;
    }

    private static boolean isSend(AuditLog.Entry e) {
        return e.kind() == AuditLog.Kind.PUBLISHED || e.kind() == AuditLog.Kind.NEWSLETTER_SENT || e.kind() == AuditLog.Kind.OUTREACH_SENT;
    }

    private static List<Map<String, Object>> trust(Workspace w, WorkspaceData data) {
        List<Map<String, Object>> out = new ArrayList<>();
        new TreeMap<>(w.channels()).forEach((channel, settings) -> {
            TrustLedger.Standing s = data.trust().standing(channel);
            boolean locked = settings.ceiling() == Workspace.Ceiling.ASKS;
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("channel", channel);
            t.put("level", locked ? "locked" : s.level() == TrustLedger.Level.ACTS ? "acts" : "asks");
            t.put("streak", s.streak());
            t.put("needed", TrustLedger.PROMOTE_AFTER);
            t.put("spotCheckEvery", TrustLedger.SPOT_CHECK_EVERY);
            t.put("declines", s.declines());
            t.put("posted", s.posted());
            t.put("note", locked ? "the admin keeps approvals on" : s.level() == TrustLedger.Level.ACTS ? "posts on its own · 1 in " + TrustLedger.SPOT_CHECK_EVERY + " still checked"
                    : (TrustLedger.PROMOTE_AFTER - s.streak()) + " more approvals to earn it");
            out.add(t);
        });
        out.add(Map.of("channel", "email", "level", "locked", "streak", 0, "needed", TrustLedger.PROMOTE_AFTER, "note", "newsletters and first emails always ask"));
        return out;
    }

    private static List<Map<String, Object>> activity(List<AuditLog.Entry> audit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = audit.size() - 1; i >= 0 && out.size() < ACTIVITY; i--) {
            AuditLog.Entry e = audit.get(i);
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("at", e.at());
            a.put("kind", e.kind().name().toLowerCase(Locale.ROOT));
            a.put("crew", e.kind() == AuditLog.Kind.FROZEN || e.kind() == AuditLog.Kind.UNFROZEN ? "admin" : "publisher");
            a.put("channel", e.channel());
            a.put("decidedBy", e.decidedBy());
            a.put("receipt", e.receipt());
            a.put("uncertain", e.receipt() != null && e.receipt().matches(".*[1-9][0-9]* may not have been sent.*"));
            a.put("run", e.run());
            out.add(a);
        }
        return out;
    }

    private static Map<String, Object> people(WorkspaceData data, Instant now) {
        ContactBook.Book book = data.contacts().book();
        long confirmed = data.contacts().mailable().size();
        long unconfirmed = book.contacts().values().stream().filter(c -> !c.confirmed()).count();
        return Map.of("optedIn", confirmed, "unconfirmed", unconfirmed, "suppressed", book.suppressed().size(),
                "prospectsContacted", data.sends().countSince("outreach:", Instant.EPOCH), "prospectsThisWeek", data.sends().countSince("outreach:", now.minus(WEEK)));
    }

    private static List<Map<String, Object>> features(WorkspaceData data) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (FeatureCatalog.Feature f : data.catalog().book().features().values()) {
            out.add(Map.of("key", f.key(), "name", f.name(), "benefit", f.benefit(), "evidence", f.evidence(), "source", f.source(),
                    "announced", f.announced().size(), "lastAnnounced", f.lastAnnounced().map(Instant::toString).orElse("")));
        }
        return out;
    }

    private static List<Map<String, Object>> leads(WorkspaceData data, Instant since) {
        List<LinkBook.Lead> leads = data.links().leadsSince(since);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = leads.size() - 1; i >= 0 && out.size() < LEADS; i--) {
            LinkBook.Lead l = leads.get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", l.at());
            m.put("channel", l.channel().isEmpty() ? "untracked" : l.channel());
            m.put("feature", l.feature());
            m.put("source", l.source());
            String evidenceSource = "";
            if (!l.feature().isBlank()) {
                try {
                    evidenceSource = data.catalog().find(FeatureCatalog.keyOf(l.feature())).map(FeatureCatalog.Feature::source).orElse("");
                } catch (IllegalArgumentException e) {
                    evidenceSource = "";
                }
            }
            m.put("trail", l.code().isEmpty() ? List.of() : List.of(l.channel() + " link " + l.code(), "feature: " + l.feature(), evidenceSource));
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> run(RunRecord r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", r.runId());
        out.put("workflow", r.workflow());
        out.put("status", r.status().name().toLowerCase(Locale.ROOT));
        out.put("detail", r.detail() == null ? "" : r.detail());
        out.put("created", r.created().toString());
        out.put("updated", r.updated().toString());
        return out;
    }

    private static Map<String, Object> settings(BusinessDrive app, Workspace w) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productUrl", w.productUrl());
        out.put("owner", w.owner());
        out.put("sender", w.sender());
        out.put("sources", w.sources().stream().map(s -> Map.of("kind", s.kind().name().toLowerCase(Locale.ROOT), "location", s.location())).toList());
        List<Map<String, Object>> channels = new ArrayList<>();
        new TreeMap<>(w.channels()).forEach((name, s) -> channels.add(Map.of("channel", name, "ceiling", s.ceiling().name().toLowerCase(Locale.ROOT),
                "connected", app.drive().connectors().connected(w, name))));
        out.put("channels", channels);
        out.put("email", app.drive().connectors().mailer(w).isPresent());
        out.put("credits", Map.of("monthlyAllowanceUsd", w.credits().monthlyAllowance(), "perRunReserveUsd", w.credits().perRunReserve(), "alertPercent", w.credits().alertPercent()));
        out.put("people", w.people().stream().map(p -> Map.of("name", p.name(), "email", p.email(),
                "roles", p.roles().stream().map(r -> r.name().toLowerCase(Locale.ROOT)).sorted().toList())).toList());
        out.put("policies", app.drive().policies());
        out.put("leadWebhook", !w.leadTokenSha256().isEmpty());
        return out;
    }

    private static Map<String, Object> ledger(List<AuditLog.Entry> audit, Instant now) {
        Instant weekAgo = now.minus(WEEK);
        long sends = audit.stream().filter(e -> isSend(e) && !Instant.parse(e.at()).isBefore(weekAgo)).count();
        long unconfirmed = audit.stream().filter(e -> !Instant.parse(e.at()).isBefore(now.minus(MONTH)))
                .filter(e -> e.receipt() != null && e.receipt().matches(".*[1-9][0-9]* may not have been sent.*")).count();
        long refused = audit.stream().filter(e -> e.kind() == AuditLog.Kind.REFUSED && !Instant.parse(e.at()).isBefore(weekAgo)).count();
        return Map.of("sendsWeek", sends, "unconfirmed", unconfirmed, "refusedWeek", refused, "entries", audit.size());
    }

    private static String plural(long n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }

    private static String initials(String name) {
        StringBuilder b = new StringBuilder();
        for (String part : name.strip().split("\\s+")) if (!part.isEmpty() && b.length() < 2) b.append(Character.toUpperCase(part.charAt(0)));
        return b.toString();
    }
}
