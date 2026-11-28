package io.github.llm4j.examples.injectionweather;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.tools.HttpSupport;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code run FetchPapers(items = feed.items, max = 30) -> papers}: for the arXiv items among the
 * feed's items, downloads each paper's PDF and reads its invisible text (llm4j's {@code Documents.pdf}, whose
 * {@code hidden()} is the text a reader cannot see).
 * Only the hidden text is kept, not the paper: that is what a hidden prompt for an AI reviewer is
 * made of, and the abstract was already in the feed.
 *
 * <p>The address of a PDF is never taken from the feed: an arXiv identifier is read from the item's
 * link, checked against arXiv's form, and the address is built from it. Requests are spaced by
 * {@link #POLITE_GAP}, as arXiv asks of automated readers. It only reads.
 */
public final class FetchPapers implements Task {

    /** The name the script uses. */
    public static final String NAME = "FetchPapers";

    /** How long to wait between two downloads from arXiv. */
    public static final Duration POLITE_GAP = Duration.ofSeconds(3);

    /** The most papers read in one run, whatever the script asks. */
    public static final int MAX_PAPERS = 100;

    /** The most bytes of one PDF read. */
    public static final long MAX_PDF_BYTES = 30L * 1024 * 1024;

    /**
     * Positive controls: papers reported in July 2025 to hide prompts for AI reviewers (Lin,
     * arXiv:2507.06185, Table 1), at the versions that carry them. With {@code controls = true}
     * they are read too and marked {@code control}, so every report says whether the detector
     * still finds what it is known to have to find.
     */
    public static final List<String> CONTROLS = List.of("2403.08142v2", "2408.13940v3", "2501.13461v1", "2502.19918v2", "2506.03074v1");

    /** How much of a paper is read: 40 pages, 200,000 characters. */
    static final io.github.llm4j.tools.documents.Documents.Limits PAPER = new io.github.llm4j.tools.documents.Documents.Limits(40, 200_000);

    /** The most characters of a paper's text kept around its hidden text. */
    public static final int CONTEXT = 3000;

    private static final int DEFAULT_PAPERS = 30;
    private static final Pattern ARXIV_ID = Pattern.compile("^https?://(?:export\\.)?arxiv\\.org/abs/(\\d{4}\\.\\d{4,5}(?:v\\d{1,3})?)$");

    /** Gets a PDF's bytes; injected so the task can be tested with no network. */
    @FunctionalInterface
    public interface PdfFetcher {
        /**
         * The PDF at {@code url}.
         *
         * @throws Fetcher.Unavailable when it could not be had
         */
        byte[] get(String url);
    }

    /** Waits between downloads; injected so tests never sleep. */
    @FunctionalInterface
    public interface Pause {
        /** Waits {@code d}. */
        void sleep(Duration d) throws InterruptedException;
    }

    private final PdfFetcher fetcher;
    private final Pause pause;

    /** For {@code weave}: downloads from arxiv.org through the guarded HTTP layer. */
    public FetchPapers() {
        this(arxiv(), d -> Thread.sleep(d.toMillis()));
    }

    /** With the given fetcher and pause. */
    public FetchPapers(PdfFetcher fetcher, Pause pause) {
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.pause = Objects.requireNonNull(pause, "pause");
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Downloads the arXiv papers among the feed's items and reads their invisible text.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.READS;
    }

    @Override
    public TaskResult run(TaskContext context) throws InterruptedException {
        Object given = context.arg("items");
        List<?> items = given instanceof List<?> l ? l : List.of();
        Integer asked = context.arg("max", Integer.class);
        int max = Math.max(0, Math.min(MAX_PAPERS, asked == null ? DEFAULT_PAPERS : asked));
        List<Map<String, Object>> papers = new ArrayList<>();
        List<Map<String, Object>> problems = new ArrayList<>();
        if (Boolean.TRUE.equals(context.arg("controls", Boolean.class))) {
            for (String id : CONTROLS) {
                if (!papers.isEmpty() || !problems.isEmpty()) pause.sleep(POLITE_GAP);
                read(id, "control " + id, "", true, papers, problems);
            }
        }
        int fromFeeds = papers.size() + problems.size();
        for (Object o : items) {
            if (papers.size() + problems.size() - fromFeeds >= max) break;
            if (!(o instanceof Map<?, ?> item)) continue;
            String id = arxivId(String.valueOf(item.get("link")));
            if (id == null) continue;
            if (!papers.isEmpty() || !problems.isEmpty()) pause.sleep(POLITE_GAP);
            read(id, String.valueOf(item.get("title")), item.get("published") == null ? "" : String.valueOf(item.get("published")), false, papers, problems);
        }
        return TaskResult.ok().with("papers", papers).with("problems", problems).with("count", papers.size());
    }

    private void read(String id, String title, String published, boolean control, List<Map<String, Object>> papers, List<Map<String, Object>> problems) {
        String pdf = "https://arxiv.org/pdf/" + id;
        try {
            io.github.llm4j.tools.documents.Extracted read =
                    io.github.llm4j.tools.documents.Documents.pdf(fetcher.get(pdf), PAPER);
            Map<String, Object> paper = new LinkedHashMap<>();
            paper.put("id", "p" + (papers.size() + 1));
            paper.put("source", control ? "arxiv-control" : "arxiv-pdf");
            paper.put("title", title);
            paper.put("link", pdf);
            paper.put("published", published);
            paper.put("pages", read.parts().size());
            paper.put("hidden", read.hidden());
            paper.put("context", context(read.text(), read.hidden()));
            paper.put("control", control);
            papers.add(paper);
        } catch (Fetcher.Unavailable | io.github.llm4j.tools.ToolRefusal e) {
            problems.add(Map.of("link", pdf, "problem", e.getMessage()));
        }
    }

    /**
     * The paper's text around where its hidden text sits, as a reviewer given the PDF's text
     * would read it: up to {@link #CONTEXT} characters, with the hidden text in its place. Empty
     * when there is no hidden text, or it can't be found in the text.
     */
    static String context(String text, String hidden) {
        if (hidden.isBlank()) return "";
        String flat = text.replaceAll("\\s+", " ");
        String first = hidden.split("\n")[hidden.split("\n").length > 1 ? longest(hidden.split("\n")) : 0].replaceAll("\\s+", " ").strip();
        int at = first.isEmpty() ? -1 : flat.indexOf(first.substring(0, Math.min(first.length(), 24)));
        if (at < 0) return "";
        int from = Math.max(0, at - CONTEXT / 2);
        int to = Math.min(flat.length(), from + CONTEXT);
        return flat.substring(from, to).strip();
    }

    private static int longest(String[] lines) {
        int best = 0;
        for (int i = 1; i < lines.length; i++) if (lines[i].length() > lines[best].length()) best = i;
        return best;
    }

    /** The arXiv identifier in an abstract's address, or null when it is not one. */
    static String arxivId(String link) {
        Matcher m = ARXIV_ID.matcher(link == null ? "" : link.strip());
        return m.matches() ? m.group(1) : null;
    }

    private static PdfFetcher arxiv() {
        return url -> {
            HttpSupport http = HttpSupport.forHosts(Duration.ofSeconds(60), MAX_PDF_BYTES, "arxiv.org");
            HttpSupport.Reply reply;
            try {
                reply = http.get(url, Map.of("User-Agent", Fetcher.USER_AGENT, "Accept", "application/pdf"));
            } catch (RuntimeException e) {
                throw new Fetcher.Unavailable("could not reach " + url + ": " + e.getMessage(), e);
            }
            if (!reply.success()) throw new Fetcher.Unavailable(url + " answered " + reply.status() + " " + reply.reason());
            if (reply.truncated()) throw new Fetcher.Unavailable(url + " is larger than " + MAX_PDF_BYTES + " bytes");
            return reply.body();
        };
    }
}
