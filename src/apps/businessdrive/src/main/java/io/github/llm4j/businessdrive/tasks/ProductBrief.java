package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.store.FeatureCatalog;
import java.util.Set;

/**
 * A short brief on the product for the prospect scout and the outreach writer, from the catalog of
 * features the sources were checked to state: never from a model's memory. {@code empty} when no
 * campaign has read the sources yet.
 */
public final class ProductBrief extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "ProductBrief";

    /** How many features the brief names. */
    public static final int FEATURES = 4;

    /** For weave: a demo drive of its own. */
    public ProductBrief() {}

    /** Briefs from {@code drive}'s catalogs. */
    public ProductBrief(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Writes a short brief on the product from its checked features.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.NONE;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("ok", "empty");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        FeatureCatalog.Book book = data(ctx).catalog().book();
        if (book.product().isBlank() || book.features().isEmpty())
            return TaskResult.outcome("empty").reason("no campaign has read the product's sources yet");
        StringBuilder text = new StringBuilder();
        text.append("product: ").append(book.product()).append(" | what it is: ").append(book.oneLiner()).append(" | for: ").append(book.audience());
        book.features().values().stream().limit(FEATURES)
                .forEach(f -> text.append(" | feature: ").append(f.name()).append(" (").append(f.benefit()).append(")"));
        return TaskResult.ok().with("text", text.toString());
    }
}
