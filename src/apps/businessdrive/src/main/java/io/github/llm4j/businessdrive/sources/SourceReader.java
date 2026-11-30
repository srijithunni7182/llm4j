package io.github.llm4j.businessdrive.sources;

import io.github.llm4j.businessdrive.net.Html;
import io.github.llm4j.businessdrive.net.Web;
import io.github.llm4j.businessdrive.workspace.Workspace.Source;
import io.github.llm4j.secret.SecretRef;
import io.github.llm4j.secret.SecretStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Reads what a product's own sources say about it, as plain text a model can read. Each source's
 * text starts with a line {@code SOURCE: <address>}, the address a feature's evidence will be
 * checked against. Credentials come from the secret store, by name, and are sent only to the host
 * each one is bound to.
 */
public final class SourceReader {

    /** The most text kept from one source. */
    public static final int MAX_PER_SOURCE = 20_000;

    /** The Graph API version BusinessDrive is written against. */
    public static final String GRAPH = "https://graph.facebook.com/v21.0/";

    /** What starts a source's section: the line {@code SOURCE: <address>}. */
    public static final String LABEL = "SOURCE: ";

    private static final java.util.regex.Pattern FORGED_LABEL = java.util.regex.Pattern.compile("(?m)^\\s*(SOURCE:)");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int RELEASES = 3;
    private static final int POSTS = 10;

    private final Function<Source.Kind, Web> webFor;
    private final SecretStore secrets;

    /**
     * @param webFor the HTTP to use for each kind of source (each reaches only its own hosts)
     * @param secrets where the sources' credentials are kept
     */
    public SourceReader(Function<Source.Kind, Web> webFor, SecretStore secrets) {
        this.webFor = Objects.requireNonNull(webFor, "webFor");
        this.secrets = Objects.requireNonNull(secrets, "secrets");
    }

    /** What one source says, labelled with its address. */
    public Reading read(Source source) {
        Web web = webFor.apply(source.kind());
        return switch (source.kind()) {
            case GITHUB -> github(web, source);
            case WEBSITE -> website(web, source);
            case FACEBOOK -> facebook(web, source);
            case INSTAGRAM -> instagram(web, source);
        };
    }

    /** One source's text, and the address its evidence is cited by. */
    public record Reading(String address, String text) {
        /**
         * The text with its label, cut to {@link #MAX_PER_SOURCE}. A line of the source's own text that
         * reads like a label is indented, so a page can never open a section under an address it
         * chose and pass off its own claims as another source's evidence.
         */
        public String labelled() {
            String body = text.length() > MAX_PER_SOURCE ? text.substring(0, MAX_PER_SOURCE) + " …(cut)" : text;
            return LABEL + address + "\n" + FORGED_LABEL.matcher(body.strip()).replaceAll("  $1") + "\n";
        }
    }

    private Reading github(Web web, Source source) {
        String api = "https://api.github.com/repos/" + source.location();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/vnd.github+json");
        headers.put("X-GitHub-Api-Version", "2022-11-28");
        if (!source.secret().isEmpty()) headers.put("Authorization", "Bearer " + SecretRef.of(secrets, source.secret()).resolveFor("api.github.com"));
        JsonNode repo = json(require(web.get(api, headers), "the repository " + source.location()));
        StringBuilder out = new StringBuilder();
        out.append("Repository: ").append(source.location()).append('\n');
        line(out, "Description", repo.path("description").asText(""));
        line(out, "Homepage", repo.path("homepage").asText(""));
        if (repo.path("topics").size() > 0) line(out, "Topics", String.join(", ", JSON.convertValue(repo.path("topics"), String[].class)));
        Map<String, String> raw = new LinkedHashMap<>(headers);
        raw.put("Accept", "application/vnd.github.raw+json");
        Web.Response readme = web.get(api + "/readme", raw);
        if (readme.ok()) out.append("\nREADME:\n").append(readme.body()).append('\n');
        Web.Response releases = web.get(api + "/releases?per_page=" + RELEASES, headers);
        if (releases.ok()) {
            for (JsonNode r : json(releases)) {
                out.append("\nRelease ").append(r.path("name").asText(r.path("tag_name").asText(""))).append(":\n").append(r.path("body").asText("")).append('\n');
            }
        }
        return new Reading("https://github.com/" + source.location(), out.toString());
    }

    private Reading website(Web web, Source source) {
        Web.Response page = require(web.get(source.location(), Map.of("Accept", "text/html")), "the page " + source.location());
        return new Reading(source.location(), Html.text(page.body()));
    }

    private Reading facebook(Web web, Source source) {
        Map<String, String> auth = graphAuth(source);
        JsonNode page = json(require(web.get(GRAPH + source.location() + "?fields=" + enc("name,about,description,website"), auth), "the Facebook page " + source.location()));
        StringBuilder out = new StringBuilder();
        line(out, "Page", page.path("name").asText(""));
        line(out, "About", page.path("about").asText(""));
        line(out, "Description", page.path("description").asText(""));
        Web.Response posts = web.get(GRAPH + source.location() + "/posts?fields=" + enc("message,created_time") + "&limit=" + POSTS, auth);
        if (posts.ok()) for (JsonNode p : json(posts).path("data")) line(out, "Post", p.path("message").asText(""));
        return new Reading("https://www.facebook.com/" + source.location(), out.toString());
    }

    private Reading instagram(Web web, Source source) {
        Map<String, String> auth = graphAuth(source);
        JsonNode account = json(require(web.get(GRAPH + source.location() + "?fields=" + enc("username,biography,website"), auth), "the Instagram account " + source.location()));
        StringBuilder out = new StringBuilder();
        line(out, "Account", account.path("username").asText(""));
        line(out, "Biography", account.path("biography").asText(""));
        Web.Response media = web.get(GRAPH + source.location() + "/media?fields=" + enc("caption,timestamp") + "&limit=" + POSTS, auth);
        if (media.ok()) for (JsonNode m : json(media).path("data")) line(out, "Post", m.path("caption").asText(""));
        String user = account.path("username").asText("");
        return new Reading(user.matches("[A-Za-z0-9._]{1,30}") ? "https://www.instagram.com/" + user : "https://www.instagram.com/", out.toString());
    }

    private Map<String, String> graphAuth(Source source) {
        return Map.of("Authorization", "Bearer " + SecretRef.of(secrets, source.secret()).resolveFor("graph.facebook.com"));
    }

    private static Web.Response require(Web.Response response, String what) {
        if (!response.ok()) throw new SourceUnavailable(what + " could not be read (HTTP " + response.status() + ")");
        return response;
    }

    private static JsonNode json(Web.Response response) {
        try {
            return JSON.readTree(response.body());
        } catch (java.io.IOException e) {
            throw new SourceUnavailable("a source answered with something that is not JSON", e);
        }
    }

    private static void line(StringBuilder out, String label, String value) {
        if (value != null && !value.isBlank()) out.append(label).append(": ").append(value.strip()).append('\n');
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** A source that could not be read. Its message names the source, never a credential. */
    public static final class SourceUnavailable extends RuntimeException {
        /** With what went wrong. */
        public SourceUnavailable(String message) {
            super(message);
        }

        /** With what went wrong, and why. */
        public SourceUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
