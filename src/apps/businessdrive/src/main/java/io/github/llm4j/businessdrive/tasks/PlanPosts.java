package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.channels.Channel;
import io.github.llm4j.businessdrive.store.LinkBook;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Lists the posts a campaign run makes: one per connected channel of the workspace, each with its
 * own tracked link, its format and its length limit, plus a line on what brought leads lately. The
 * list is code's, never a model's. A frozen workspace plans nothing.
 */
public final class PlanPosts extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "PlanPosts";

    private static final Duration INSIGHTS_WINDOW = Duration.ofDays(30);

    /** For weave: a demo drive of its own. */
    public PlanPosts() {}

    /** Plans for {@code drive}'s workspaces. */
    public PlanPosts(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Lists one post per connected channel, each with its own tracked link.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.CHANGES;
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        WorkspaceData data = data(ctx);
        String feature = featureName(ctx.requireArg("feature"));
        List<Map<String, Object>> slots = new ArrayList<>();
        if (!data.frozen()) {
            for (String name : new TreeSet<>(w.channels().keySet())) {
                if (!drive.connectors().connected(w, name)) continue;
                Channel channel = drive.connectors().channel(w, name);
                LinkBook.Link link = data.links().create(name, feature, drive.now());
                Map<String, Object> slot = new LinkedHashMap<>();
                slot.put("channel", name);
                slot.put("format", channel.format());
                slot.put("limit", channel.limit());
                slot.put("link", linkUrl(w, link));
                slots.add(slot);
            }
        }
        return TaskResult.ok().with("slots", slots).with("insights", insights(data));
    }

    static String linkUrl(Workspace w, LinkBook.Link link) {
        return w.publicBaseUrl().replaceAll("/+$", "") + "/go/" + link.code();
    }

    static String featureName(Object feature) {
        Object name = feature instanceof Map<?, ?> m ? m.get("name") : feature;
        if (name == null || String.valueOf(name).isBlank()) throw new IllegalArgumentException("the feature has no name");
        return String.valueOf(name);
    }

    private String insights(WorkspaceData data) {
        Map<String, LinkBook.ChannelStats> stats = data.links().byChannel(drive.now().minus(INSIGHTS_WINDOW));
        if (stats.isEmpty()) return "no results yet";
        List<String> parts = new ArrayList<>();
        stats.forEach((channel, s) -> parts.add(channel + ": " + s.leads() + " leads and " + s.clicks() + " clicks from " + s.links() + " posts"));
        return "last 30 days, " + String.join("; ", parts);
    }
}
