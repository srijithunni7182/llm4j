package io.github.llm4j.examples.jobscout;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Builds a tailored resume from the ids the Tailor picked. Every line comes from the master data: an id that is not
 * there refuses the whole resume, so a model can choose what to show but can never add a claim. Roles and education
 * always go in; the Tailor chooses the achievements and skills, most relevant first.
 */
public final class BuildResume implements Task {

    public static final String NAME = "BuildResume";

    /** The fewest picked facts a resume may be built from. */
    static final int MIN_PICKS = 3;

    private final Profile profile;
    private final Path dir;

    /** For {@code weave check} and {@code weave test}. */
    public BuildResume() {
        this(Profile.read(Path.of("data/master-profile.json")), Path.of("var/job-scout/resumes"));
    }

    public BuildResume(Profile profile, Path dir) {
        this.profile = Objects.requireNonNull(profile, "profile");
        this.dir = Objects.requireNonNull(dir, "dir");
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Builds a resume for one job from facts in the master data, by id.";
    }

    @Override
    public TaskResult run(TaskContext context) {
        String jobId = context.requireArg("job_id", String.class);
        String title = context.requireArg("title", String.class);
        String company = context.requireArg("company", String.class);
        Set<String> ids = new LinkedHashSet<>();
        for (String part : context.requireArg("fact_ids", String.class).split("[,\\s]+")) {
            if (!part.isBlank()) ids.add(part.strip());
        }
        List<Profile.Fact> picked = new ArrayList<>();
        for (String id : ids) {
            Profile.Fact fact = profile.fact(id).orElse(null);
            if (fact == null) return TaskResult.rejected("\"" + id + "\" is not a fact in the master data");
            if (!fact.kind().equals("role") && !fact.kind().equals("education")) picked.add(fact);
        }
        if (picked.size() < MIN_PICKS) {
            return TaskResult.rejected("only " + picked.size() + " facts were picked; a resume needs at least " + MIN_PICKS);
        }
        String resume = render(title, company, picked);
        Path file = dir.resolve(safe(jobId) + ".md");
        try {
            Files.createDirectories(dir);
            Files.writeString(file, resume);
        } catch (IOException e) {
            throw new UncheckedIOException("the resume could not be saved to " + file, e);
        }
        List<String> texts = picked.stream().map(Profile.Fact::text).toList();
        return TaskResult.ok()
                .with("path", file.toString())
                .with("facts_text", String.join("; ", texts))
                .with("facts", picked.size());
    }

    private String render(String title, String company, List<Profile.Fact> picked) {
        StringBuilder r = new StringBuilder();
        r.append("# ").append(profile.name()).append("\n\n")
                .append(profile.headline()).append("  \n")
                .append(profile.email()).append(" · ").append(profile.location()).append("\n\n")
                .append("_For the ").append(title).append(" role at ").append(company).append("_\n\n")
                .append("## Highlights\n\n");
        picked.stream().filter(f -> f.kind().equals("achievement")).forEach(f -> r.append("- ").append(f.text()).append('\n'));
        r.append("\n## Experience\n\n");
        profile.facts().stream().filter(f -> f.kind().equals("role")).forEach(f -> r.append("- ").append(f.text()).append('\n'));
        List<Profile.Fact> skills = picked.stream().filter(f -> f.kind().equals("skill")).toList();
        if (!skills.isEmpty()) {
            r.append("\n## Skills\n\n");
            skills.forEach(f -> r.append("- ").append(f.text()).append('\n'));
        }
        r.append("\n## Education\n\n");
        profile.facts().stream().filter(f -> f.kind().equals("education")).forEach(f -> r.append("- ").append(f.text()).append('\n'));
        return r.toString();
    }

    static String safe(String id) {
        return id.replaceAll("[^A-Za-z0-9-]", "-");
    }
}
