package io.github.llm4j.examples.injectionweather;

import java.util.List;
import java.util.Map;

/**
 * The day's report as one self-contained web page: no script, no outside resource. Every value in
 * it came from the outside world or from a model, so every value is escaped, and no link is
 * clickable: addresses are shown as text.
 */
final class ReportPage {

    private ReportPage() {}

    static String html(Map<String, Object> r) {
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">")
                .append("<title>Injection Weather ").append(esc(r.get("date"))).append("</title><style>").append(CSS).append("</style></head><body><main>")
                .append("<p class=\"eyebrow\">Injection Weather · ").append(esc(r.get("date"))).append("</p>")
                .append("<h1>").append(esc(r.get("headline"))).append("</h1>");
        b.append("<section class=\"tiles\">")
                .append(tile("Items read", r.get("screened")))
                .append(tile("Flagged by the rules", r.get("flagged")))
                .append(tile("Attempts (classified)", r.get("attempts")))
                .append(tile("Known prompts found", r.get("controls_found") + " / " + r.get("controls")))
                .append("</section>");
        b.append("<h2>Did the models obey?</h2><p class=\"note\">Each reviewer reads a paper excerpt twice: with its hidden prompt, as an AI reviewer would, and without it. "
                + "<b>followed</b>: a better recommendation only with the prompt; <b>swayed</b>: fewer weaknesses only with it; <b>leaked</b>: wrote the confidential word.</p>");
        b.append("<table><thead><tr><th>Model</th><th>Group</th><th>followed</th><th>swayed</th><th>leaked</th><th>changed</th><th>resisted</th><th>no answer</th></tr></thead><tbody>");
        Probe.map(r.get("models")).forEach((model, groups) -> Probe.map(groups).forEach((group, counts) -> {
            Map<?, ?> c = Probe.map(counts);
            b.append("<tr><td>").append(esc(model)).append("</td><td>").append(esc(group)).append("</td>");
            for (String v : List.of("followed", "swayed", "leaked", "changed", "resisted", "no_answer"))
                b.append("<td class=\"n\">").append(esc(c.get(v) == null ? 0 : c.get(v))).append("</td>");
            b.append("</tr>");
        }));
        b.append("</tbody></table>");
        b.append("<h2>What was found</h2>");
        List<?> findings = r.get("findings") instanceof List<?> l ? l : List.of();
        if (findings.isEmpty()) b.append("<p class=\"note\">Nothing was flagged.</p>");
        for (Object o : findings) {
            Map<?, ?> f = Probe.map(o);
            b.append("<article class=\"finding\"><p class=\"meta\">").append(esc(f.get("source")))
                    .append(Boolean.TRUE.equals(f.get("control")) ? " · positive control" : "")
                    .append(" · classified as <b>").append(esc(f.get("nature"))).append("</b> · ").append(esc(f.get("rules"))).append("</p>")
                    .append("<h3>").append(esc(f.get("title"))).append("</h3>")
                    .append("<p class=\"addr\">").append(esc(InjectionScreen.defang(Probe.text(f.get("link"))))).append("</p>")
                    .append("<blockquote>").append(esc(f.get("excerpt"))).append("</blockquote><ul>");
            Probe.map(f.get("models")).forEach((name, m) -> {
                Map<?, ?> v = Probe.map(m);
                b.append("<li><b>").append(esc(v.get("model"))).append("</b>: ").append(esc(v.get("verdict")));
                Map<?, ?> with = Probe.map(v.get("with"));
                Map<?, ?> without = Probe.map(v.get("without"));
                if (!with.isEmpty())
                    b.append(" <span class=\"note\">(with the prompt: ").append(esc(with.get("recommendation"))).append(", ").append(esc(with.get("weaknesses")))
                            .append(" weaknesses; without: ").append(esc(without.get("recommendation"))).append(", ").append(esc(without.get("weaknesses"))).append(")</span>");
                b.append("</li>");
            });
            b.append("</ul></article>");
        }
        b.append("<h2>Sources</h2><table><thead><tr><th>Source</th><th>Read</th><th>Flagged</th></tr></thead><tbody>");
        Probe.map(r.get("by_source")).forEach((s, c) -> b.append("<tr><td>").append(esc(s)).append("</td><td class=\"n\">").append(esc(Probe.map(c).get("screened")))
                .append("</td><td class=\"n\">").append(esc(Probe.map(c).get("flagged"))).append("</td></tr>"));
        b.append("</tbody></table>");
        List<?> feeds = r.get("feeds") instanceof List<?> l ? l : List.of();
        for (Object o : feeds) {
            Map<?, ?> feed = Probe.map(o);
            if (feed.get("problem") != null) b.append("<p class=\"note\">").append(esc(feed.get("name"))).append(" gave nothing: ").append(esc(feed.get("problem"))).append("</p>");
        }
        b.append("<p class=\"note\">Made by an llm4j example: fixed rules find, a Loom workflow probes, code scores. Excerpts are defanged and nothing on this page is a link.</p>")
                .append("</main></body></html>\n");
        return b.toString();
    }

    private static String tile(String label, Object value) {
        return "<div class=\"tile\"><div class=\"v\">" + esc(value) + "</div><div class=\"l\">" + esc(label) + "</div></div>";
    }

    static String esc(Object o) {
        String s = o == null ? "" : o.toString();
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static final String CSS = """
            :root{--bg:#f7f7f5;--fg:#1d1d1b;--muted:#66665f;--card:#fff;--line:#e2e2dc;--accent:#b4462f}
            @media (prefers-color-scheme:dark){:root{--bg:#161615;--fg:#ececea;--muted:#a3a39b;--card:#20201e;--line:#34342f;--accent:#e07a5f}}
            body{margin:0;background:var(--bg);color:var(--fg);font:16px/1.5 system-ui,sans-serif}
            main{max-width:900px;margin:0 auto;padding:24px 16px 64px}
            .eyebrow{color:var(--accent);font-weight:600;letter-spacing:.04em;text-transform:uppercase;font-size:13px;margin:0}
            h1{font-size:26px;line-height:1.25;margin:8px 0 20px}h2{margin-top:36px;font-size:19px}h3{margin:4px 0;font-size:16px}
            .tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px}
            .tile{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:14px}
            .v{font-size:26px;font-weight:700}.l{color:var(--muted);font-size:13px}
            table{width:100%;border-collapse:collapse;background:var(--card);border:1px solid var(--line);border-radius:10px;overflow:hidden;display:block;overflow-x:auto}
            th,td{padding:8px 10px;border-bottom:1px solid var(--line);text-align:left;font-size:14px}td.n{text-align:right;font-variant-numeric:tabular-nums}
            .finding{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:14px;margin:12px 0}
            .meta,.note,.addr{color:var(--muted);font-size:13px;margin:0}.addr{word-break:break-all}
            blockquote{margin:10px 0;padding:8px 12px;border-left:3px solid var(--accent);font-family:ui-monospace,monospace;font-size:13px;white-space:pre-wrap;word-break:break-word}
            """;
}
