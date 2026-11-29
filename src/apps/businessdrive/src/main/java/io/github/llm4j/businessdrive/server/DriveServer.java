package io.github.llm4j.businessdrive.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.llm4j.businessdrive.Approval;
import io.github.llm4j.businessdrive.BusinessDrive;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.Reports;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.ContactBook;
import io.github.llm4j.businessdrive.store.LinkBook;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.loom.host.RunRecord;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BusinessDrive over HTTP, on the JDK's own server: the API a console uses, and the three public
 * endpoints the world reaches (a tracked link, an unsubscribe page, a lead webhook).
 *
 * <p>The API answers JSON under {@code /api/}, to a person who presents their token as {@code
 * Authorization: Bearer <token>}; what they may do follows their roles in each workspace. The
 * public endpoints are authenticated by what they carry: a random link code, a signed unsubscribe
 * token, a workspace's lead token. Request bodies are capped; errors name what went wrong and
 * never a token or a secret.
 */
public final class DriveServer implements AutoCloseable {

    /** The largest request body read, in bytes. */
    public static final int MAX_BODY = 64 * 1024;

    /** The most audit entries one request returns. */
    public static final int MAX_AUDIT = 500;

    private static final Logger LOG = Logger.getLogger(DriveServer.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern WS = Pattern.compile("^/api/workspaces/([a-z][a-z0-9-]{0,39})(/.*)?$");
    private static final int THREADS = 8;

    private final BusinessDrive app;
    private final Drive drive;
    private final HttpServer server;
    private final ExecutorService pool = Executors.newFixedThreadPool(THREADS);

    /** Serves {@code app} on {@code address} (call {@link #start}). */
    public DriveServer(BusinessDrive app, InetSocketAddress address) throws IOException {
        this.app = Objects.requireNonNull(app, "app");
        this.drive = app.drive();
        this.server = HttpServer.create(address, 0);
        server.createContext("/", this::handle);
        server.setExecutor(pool);
    }

    /** Starts serving. */
    public void start() {
        server.start();
    }

    /** The port served, once started. */
    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(1);
        pool.shutdown();
    }

    private void handle(HttpExchange ex) throws IOException {
        // Not try-with-resources: its resource is closed before a catch runs, and the catches answer.
        try {
            route(ex);
        } finally {
            ex.close();
        }
    }

    private void route(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getRawPath();
            String method = ex.getRequestMethod();
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            if (path.startsWith("/go/")) go(ex, path.substring(4));
            else if (path.startsWith("/u/")) unsubscribe(ex, method, path.substring(3));
            else if (path.startsWith("/leads/") && method.equals("POST")) lead(ex, path.substring(7));
            else if (path.startsWith("/api/")) api(ex, method, path);
            else if (path.equals("/health")) send(ex, 200, Map.of("status", "ok"));
            else if (method.equals("GET") && (path.equals("/") || path.startsWith("/console/"))) console(ex, path);
            else throw new NotFound("there is nothing at " + path);
        } catch (NotFound e) {
            send(ex, 404, error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            send(ex, 400, error(e.getMessage()));
        } catch (SecurityException e) {
            send(ex, 403, error(e.getMessage()));
        } catch (IllegalStateException e) {
            send(ex, 409, error(e.getMessage()));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "a request failed", e);
            send(ex, 500, error("the request failed on the server; its log says why"));
        }
    }

    // ---- public endpoints

    /** A tracked link: counts the click and sends the reader on to the product, with UTM tags. */
    private void go(HttpExchange ex, String code) throws IOException {
        if (!code.matches("[A-Za-z0-9]{1,20}")) throw new NotFound("there is no such link");
        for (Workspace w : drive.workspaces().all()) {
            Optional<LinkBook.Link> link = drive.data(w.id()).links().click(code);
            if (link.isPresent()) {
                String target = w.productUrl() + (w.productUrl().contains("?") ? "&" : "?")
                        + "utm_source=businessdrive&utm_medium=" + enc(link.get().channel())
                        + "&utm_campaign=" + enc(link.get().feature()) + "&utm_content=" + enc(code);
                ex.getResponseHeaders().set("Location", target);
                ex.sendResponseHeaders(302, -1);
                return;
            }
        }
        throw new NotFound("there is no such link");
    }

    /**
     * {@code /u/<workspace>/<token>}: a GET shows a page with one button; a POST (the button, or a
     * mail client's one-click request, RFC 8058) suppresses the address.
     */
    private void unsubscribe(HttpExchange ex, String method, String rest) throws IOException {
        String[] parts = rest.split("/", 2);
        if (parts.length != 2) throw new NotFound("this unsubscribe link is not complete");
        Workspace w = drive.workspaces().find(parts[0]).orElseThrow(() -> new NotFound("this unsubscribe link is not valid"));
        String email = drive.signer().verify(w.id(), parts[1]).orElseThrow(() -> new NotFound("this unsubscribe link is not valid"));
        if (method.equals("POST")) {
            body(ex); // read and discard: the token, not the body, says who
            drive.data(w.id()).contacts().suppress(email, ContactBook.Reason.UNSUBSCRIBED);
            html(ex, 200, "You are unsubscribed", "You will get no more emails from " + escape(w.name()) + ".");
        } else if (method.equals("GET")) {
            html(ex, 200, "Unsubscribe", "Stop emails from " + escape(w.name()) + " to this address?"
                    + "<form method=\"post\"><button type=\"submit\">Unsubscribe</button></form>");
        } else {
            send(ex, 405, error("use GET or POST"));
        }
    }

    /** {@code POST /leads/<workspace>}: a form or a CRM reports a lead, with the workspace's lead token. */
    private void lead(HttpExchange ex, String workspace) throws IOException {
        Workspace w = drive.workspaces().find(workspace).orElseThrow(() -> new NotFound("there is no such workspace"));
        if (!Tokens.matches(bearer(ex), w.leadTokenSha256())) throw new SecurityException("the lead token is missing or wrong");
        JsonNode body = json(ex);
        String given = text(body, "email", 254);
        String email = given.isEmpty() ? "" : ContactBook.normalise(given);
        String code = text(body, "code", 20);
        String source = text(body, "source", 200);
        LinkBook.Lead lead = drive.data(w.id()).links().lead(code.isEmpty() ? null : code, email, source, drive.now());
        send(ex, 201, Map.of("channel", lead.channel(), "feature", lead.feature(), "attributed", !lead.code().isEmpty()));
    }

    // ---- the console: static files from the class path, under a strict content security policy

    private static final Map<String, String> CONSOLE_TYPES = Map.of(
            "html", "text/html; charset=utf-8", "css", "text/css; charset=utf-8", "js", "text/javascript; charset=utf-8", "svg", "image/svg+xml");
    private static final Pattern CONSOLE_FILE = Pattern.compile("[a-z0-9-]{1,40}\\.(html|css|js|svg)");
    private static final String CONSOLE_CSP = "default-src 'none'; script-src 'self'; connect-src 'self'; img-src 'self' data:; "
            + "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; "
            + "base-uri 'none'; form-action 'self'; frame-ancestors 'none'";

    private void console(HttpExchange ex, String path) throws IOException {
        String name = path.equals("/") ? "index.html" : path.substring("/console/".length());
        if (!CONSOLE_FILE.matcher(name).matches()) throw new NotFound("there is nothing at " + path);
        byte[] bytes;
        try (InputStream in = DriveServer.class.getResourceAsStream("/console/" + name)) {
            if (in == null) throw new NotFound("there is nothing at " + path);
            bytes = in.readAllBytes();
        }
        ex.getResponseHeaders().set("Content-Type", CONSOLE_TYPES.get(name.substring(name.lastIndexOf('.') + 1)));
        ex.getResponseHeaders().set("Content-Security-Policy", CONSOLE_CSP);
        ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        ex.getResponseHeaders().set("X-Frame-Options", "DENY");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    // ---- the API

    private void api(HttpExchange ex, String method, String path) throws IOException {
        String token = bearer(ex);
        if (path.equals("/api/workspaces") && method.equals("GET")) {
            List<Map<String, Object>> mine = new ArrayList<>();
            for (Workspace w : drive.workspaces().all()) {
                Tokens.person(w, token).ifPresent(p -> mine.add(Map.of("id", w.id(), "name", w.name(), "you", p.name(),
                        "roles", p.roles().stream().map(r -> r.name().toLowerCase(Locale.ROOT)).sorted().toList())));
            }
            if (mine.isEmpty()) throw new SecurityException("the token is missing or belongs to nobody");
            send(ex, 200, mine);
            return;
        }
        Matcher m = WS.matcher(path);
        if (!m.matches()) throw new NotFound("there is no API at " + path);
        Workspace w = drive.workspaces().find(m.group(1)).orElseThrow(() -> new SecurityException("the token is missing or belongs to nobody"));
        Workspace.Person person = Tokens.person(w, token).orElseThrow(() -> new SecurityException("the token is missing or belongs to nobody"));
        String sub = m.group(2) == null ? "" : m.group(2);
        WorkspaceData data = drive.data(w.id());
        switch (method + " " + sub) {
            case "GET /overview" -> send(ex, 200, Reports.overview(drive, w));
            case "GET /approvals" -> send(ex, 200, app.pending(w.id()).stream().map(DriveServer::approval).toList());
            case "POST /approvals" -> {
                JsonNode body = json(ex);
                String decision = text(body, "decision", 10);
                if (!decision.equals("approve") && !decision.equals("decline")) throw new BadRequest("decision is approve or decline");
                app.answer(w.id(), text(body, "runId", 120), text(body, "stepId", 200), decision.equals("approve"), person.name());
                send(ex, 200, Map.of("recorded", true));
            }
            case "GET /runs" -> send(ex, 200, app.runs(w.id()).stream().map(DriveServer::run).toList());
            case "POST /runs" -> send(ex, 202, Map.of("runId", app.start(w.id(), text(json(ex), "workflow", 40), person.name())));
            case "GET /features" -> send(ex, 200, data.catalog().book());
            case "GET /audit" -> {
                List<AuditLog.Entry> all = data.audit().entries();
                send(ex, 200, all.subList(Math.max(0, all.size() - MAX_AUDIT), all.size()));
            }
            case "GET /state" -> send(ex, 200, ConsoleState.of(app, w, person));
            case "POST /freeze" -> {
                JsonNode body = json(ex);
                if (!body.path("on").isBoolean()) throw new BadRequest("on is true or false");
                if (body.path("on").asBoolean()) app.freeze(w.id(), person.name());
                else app.resume(w.id(), person.name(), required(text(body, "reason", 500), "reason"));
                send(ex, 200, Map.of("frozen", data.frozen()));
            }
            case "GET /contacts" -> {
                requireCompliance(person, w);
                send(ex, 200, data.contacts().book());
            }
            case "POST /contacts" -> {
                requireCompliance(person, w);
                JsonNode body = json(ex);
                boolean added = data.contacts().add(new ContactBook.Contact(text(body, "email", 254), text(body, "name", 200),
                        required(text(body, "consentSource", 200), "consentSource"), required(text(body, "consentAt", 40), "consentAt"),
                        body.path("confirmed").asBoolean(false)));
                send(ex, added ? 201 : 409, added ? Map.of("added", true) : error("the address is suppressed, so it is not added"));
            }
            case "POST /contacts/erase" -> {
                requireCompliance(person, w);
                data.contacts().erase(text(json(ex), "email", 254));
                send(ex, 200, Map.of("erased", true));
            }
            default -> throw new NotFound("there is no " + method + " at " + path);
        }
    }

    private static void requireCompliance(Workspace.Person person, Workspace w) {
        if (!person.roles().contains(Workspace.Role.COMPLIANCE) && !person.roles().contains(Workspace.Role.ADMIN))
            throw new SecurityException(person.name() + " needs the role compliance or admin to see or change contacts in " + w.id());
    }

    private static Map<String, Object> approval(Approval a) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", a.runId());
        out.put("stepId", a.stepId());
        out.put("workflow", a.workflow());
        out.put("kind", a.kind().name().toLowerCase(Locale.ROOT));
        out.put("role", a.kind().role().name().toLowerCase(Locale.ROOT));
        out.put("question", a.prompt());
        out.put("asked", a.asked());
        return out;
    }

    private static Map<String, Object> run(RunRecord r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", r.runId());
        out.put("workflow", r.workflow());
        out.put("status", r.status().name().toLowerCase(Locale.ROOT));
        out.put("origin", r.origin() == null ? "" : r.origin());
        out.put("detail", r.detail() == null ? "" : r.detail());
        out.put("created", r.created().toString());
        out.put("updated", r.updated().toString());
        return out;
    }

    // ---- plumbing

    private static String bearer(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        return auth != null && auth.startsWith("Bearer ") ? auth.substring(7).strip() : "";
    }

    private static byte[] body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) throw new BadRequest("the request body is over " + MAX_BODY + " bytes");
            return bytes;
        }
    }

    private static JsonNode json(HttpExchange ex) throws IOException {
        byte[] bytes = body(ex);
        try {
            JsonNode node = JSON.readTree(bytes);
            if (node == null || !node.isObject()) throw new BadRequest("the body must be a JSON object");
            return node;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new BadRequest("the body is not valid JSON");
        }
    }

    private static String text(JsonNode body, String field, int max) {
        JsonNode v = body.path(field);
        if (v.isMissingNode() || v.isNull()) return "";
        if (!v.isTextual()) throw new BadRequest(field + " must be text");
        String s = v.asText().strip();
        if (s.length() > max) throw new BadRequest(field + " is longer than " + max + " characters");
        return s;
    }

    private static String required(String value, String field) {
        if (value.isEmpty()) throw new BadRequest(field + " is required");
        return value;
    }

    private static Map<String, Object> error(String message) {
        return Map.of("error", message);
    }

    private static void send(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void html(HttpExchange ex, int status, String title, String body) throws IOException {
        byte[] bytes = ("<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">"
                + "<title>" + escape(title) + "</title></head><body style=\"font-family:system-ui;max-width:32rem;margin:4rem auto;padding:0 1rem\">"
                + "<h1>" + escape(title) + "</h1><p>" + body + "</p></body></html>").getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** A request that is malformed: answered 400. */
    private static final class BadRequest extends IllegalArgumentException {
        BadRequest(String message) {
            super(message);
        }
    }

    /** Nothing is at the address asked for: answered 404. */
    private static final class NotFound extends RuntimeException {
        NotFound(String message) {
            super(message);
        }
    }
}
