package io.github.llm4j.businessdrive;

import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.LinkBook;
import io.github.llm4j.businessdrive.store.TrustLedger;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The numbers people read: leads first, then what they cost, then where the credits and the
 * channels stand. Computed by code from the ledgers, never written by a model. The overview feeds
 * the API (and so the UI); the weekly text is what the owner is emailed.
 */
public final class Reports {

    private static final Duration WEEK = Duration.ofDays(7);

    private Reports() {}

    /** A workspace at a glance. */
    public static Map<String, Object> overview(Drive drive, Workspace w) {
        WorkspaceData data = drive.data(w.id());
        Instant now = drive.now();
        Instant monthStart = drive.month().atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        BigDecimal spent = data.credits().spent(drive.month());
        int monthLeads = data.links().leadsSince(monthStart).size();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workspace", w.id());
        out.put("name", w.name());
        out.put("frozen", data.frozen());
        out.put("leadsThisWeek", data.links().leadsSince(now.minus(WEEK)).size());
        out.put("leadsThisMonth", monthLeads);
        out.put("costPerLead", monthLeads == 0 ? null : spent.divide(BigDecimal.valueOf(monthLeads), 2, RoundingMode.HALF_UP));
        out.put("channels", channels(data, w, now));
        out.put("credits", Map.of(
                "month", drive.month().toString(),
                "spent", spent,
                "allowance", w.credits().monthlyAllowance(),
                "left", w.credits().monthlyAllowance().subtract(spent),
                "alertPercent", w.credits().alertPercent(),
                "runs", data.credits().runs(drive.month())));
        out.put("incidents", incidents(data, now.minus(WEEK)));
        return out;
    }

    /** The weekly report, as the plain text emailed to the owner. */
    public static String weekly(Drive drive, Workspace w) {
        WorkspaceData data = drive.data(w.id());
        Instant now = drive.now();
        Map<String, LinkBook.ChannelStats> week = data.links().byChannel(now.minus(WEEK));
        int leads = data.links().leadsSince(now.minus(WEEK)).size();
        BigDecimal spent = data.credits().spent(drive.month());
        StringBuilder b = new StringBuilder();
        b.append("BusinessDrive weekly report for ").append(w.name()).append("\n\n");
        b.append("Leads in the last 7 days: ").append(leads).append('\n');
        week.forEach((channel, s) -> b.append("  ").append(channel).append(": ").append(s.leads()).append(" leads, ")
                .append(s.clicks()).append(" clicks, ").append(s.links()).append(" posts or emails\n"));
        b.append("\nCredits for ").append(drive.month()).append(": ").append(money(spent)).append(" of ")
                .append(money(w.credits().monthlyAllowance())).append(" used\n");
        int monthLeads = data.links().leadsSince(drive.month().atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant()).size();
        b.append("Cost per lead this month: ").append(monthLeads == 0 ? "no leads yet" : money(spent.divide(BigDecimal.valueOf(monthLeads), 2, RoundingMode.HALF_UP))).append('\n');
        b.append("\nChannels:\n");
        new TreeMap<>(data.trust().all()).forEach((channel, s) -> b.append("  ").append(channel).append(": ")
                .append(s.level() == TrustLedger.Level.ACTS ? "posts on its own" : "asks every time")
                .append(", ").append(s.streak()).append(" approvals in a row, ").append(s.declines()).append(" declined in all\n"));
        List<Map<String, String>> incidents = incidents(data, now.minus(WEEK));
        b.append("\nNeeds a look: ").append(incidents.isEmpty() ? "nothing" : incidents.size() + " sends were refused or may not have gone out").append('\n');
        incidents.forEach(i -> b.append("  ").append(i.get("at")).append(' ').append(i.get("channel")).append(": ").append(i.get("why")).append('\n'));
        if (data.frozen()) b.append("\nThe workspace is FROZEN: nothing is being sent.\n");
        return b.toString();
    }

    private static Map<String, Object> channels(WorkspaceData data, Workspace w, Instant now) {
        Map<String, LinkBook.ChannelStats> month = data.links().byChannel(now.minus(Duration.ofDays(30)));
        Map<String, Object> out = new TreeMap<>();
        for (String channel : w.channels().keySet()) {
            TrustLedger.Standing s = data.trust().standing(channel);
            LinkBook.ChannelStats stats = month.getOrDefault(channel, new LinkBook.ChannelStats(0, 0, 0));
            out.put(channel, Map.of(
                    "level", s.level().name().toLowerCase(java.util.Locale.ROOT),
                    "streak", s.streak(),
                    "neededToAct", TrustLedger.PROMOTE_AFTER,
                    "ceiling", w.channels().get(channel).ceiling().name().toLowerCase(java.util.Locale.ROOT),
                    "declines", s.declines(),
                    "posts30d", stats.links(),
                    "clicks30d", stats.clicks(),
                    "leads30d", stats.leads()));
        }
        return out;
    }

    private static List<Map<String, String>> incidents(WorkspaceData data, Instant since) {
        return data.audit().entries().stream()
                .filter(e -> e.kind() == AuditLog.Kind.REFUSED || (e.kind() == AuditLog.Kind.NEWSLETTER_SENT && e.receipt().matches(".*[1-9][0-9]* may not have been sent.*")))
                .filter(e -> !Instant.parse(e.at()).isBefore(since))
                .map(e -> Map.of("at", e.at(), "channel", e.channel(), "why", e.receipt(), "run", e.run()))
                .toList();
    }

    static String money(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
