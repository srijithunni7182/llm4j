package io.github.llm4j.examples.tinker;

import io.github.llm4j.agent.Tool;
import io.github.llm4j.mcp.McpClient;
import io.github.llm4j.mcp.McpHttpPoster;
import io.github.llm4j.mcp.McpHttpTransport;
import io.github.llm4j.mcp.McpToolAdapter;
import io.github.llm4j.model.ToolSchema;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Tinker's sense for open-source code: the public DeepWiki MCP server, reached with llm4j's own
 * {@link McpClient} over streamable HTTP. Only the one read-only tool, {@code ask_wiki_question},
 * is offered to the model (least privilege), and its description is written here rather than
 * taken from the server, so a server cannot steer the model through a tool description.
 *
 * <p>The connection opens on first use, so Tinker starts even when DeepWiki is down.
 */
final class CodeOracle implements Tool, AutoCloseable {

    static final String URL = "https://mcp.deepwiki.com/mcp";
    static final String REMOTE_TOOL = "ask_wiki_question";

    private final Web web;
    private McpClient client;
    private Tool remote;

    CodeOracle(Web web) {
        this.web = Objects.requireNonNull(web, "web");
    }

    @Override
    public String getName() {
        return "ask_about_open_source_code";
    }

    @Override
    public String getDescription() {
        return "Ask a question about a public GitHub repository's code and design, answered by"
                + " DeepWiki over MCP. Use for questions like how a well-known open-source project"
                + " works inside. repoName is owner/name, e.g. facebook/react.";
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return ToolSchema.object()
                .string("repoName", "the GitHub repository, as owner/name", true)
                .string("question", "the question about that repository", true)
                .build();
    }

    @Override
    public synchronized String execute(Map<String, Object> args) throws Exception {
        Sense.Arguments in = new Sense.Arguments(args);
        String repo = in.text("repoName", "");
        if (!repo.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
            return "Error: repoName must look like owner/name.";
        }
        Object answer =
                connected()
                        .execute(Map.of("repoName", repo, "question", String.valueOf(args.get("question"))));
        return String.valueOf(answer);
    }

    private Tool connected() throws Exception {
        if (remote != null) return remote;
        McpHttpPoster poster =
                (url, headers, body) -> {
                    Web.Reply reply = web.post(url, headers, body);
                    return new McpHttpPoster.Reply(reply.status(), reply.headers(), reply.body());
                };
        McpClient opened = new McpClient(new McpHttpTransport(URL, poster, null));
        opened.initialize();
        List<Map<String, Object>> tools = opened.listTools();
        Map<String, Object> definition =
                tools.stream()
                        .filter(t -> REMOTE_TOOL.equals(t.get("name")))
                        .findFirst()
                        .orElseThrow(
                                () -> new IllegalStateException("DeepWiki no longer offers " + REMOTE_TOOL));
        client = opened;
        remote = new McpToolAdapter(opened, definition);
        return remote;
    }

    @Override
    public synchronized void close() throws Exception {
        if (client != null) client.close();
    }
}
