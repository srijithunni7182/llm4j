package io.github.llm4j.examples.jobscout;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the day's mail, follows every job link in it to the job page, and returns the openings with their fit against
 * the master data. Plain code: no model reads the mail, so no wording in a mail can steer what happens next.
 */
public final class CollectOpenings implements Task {

    public static final String NAME = "CollectOpenings";

    /** Job links: the example's sample pages. A real mailbox would list the job boards you trust. */
    private static final Pattern LINK = Pattern.compile("https://jobs\\.example/[a-z0-9-]+");

    private final Mailbox mailbox;
    private final JobPages pages;
    private final Profile profile;

    /** For {@code weave check} and {@code weave test}, which find tasks by their class. */
    public CollectOpenings() {
        this(new SampleWorld(), Profile.read(Path.of("data/master-profile.json")));
    }

    CollectOpenings(SampleWorld world, Profile profile) {
        this(world, world, profile);
    }

    public CollectOpenings(Mailbox mailbox, JobPages pages, Profile profile) {
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.pages = Objects.requireNonNull(pages, "pages");
        this.profile = Objects.requireNonNull(profile, "profile");
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Reads the day's mail and returns the job openings it links to.";
    }

    @Override
    public TaskResult run(TaskContext context) {
        LocalDate day = LocalDate.parse(context.requireArg("day", String.class));
        Set<String> links = new LinkedHashSet<>();
        for (Mailbox.Mail mail : mailbox.arrivedOn(day)) {
            Matcher m = LINK.matcher(mail.body());
            while (m.find()) links.add(m.group());
        }
        List<Map<String, Object>> openings = new ArrayList<>();
        for (String link : links) {
            Optional<Opening> page = pages.open(link);
            page.ifPresent(o -> openings.add(o.asMap(profile.fit(o.requirements()))));
        }
        return TaskResult.ok()
                .with("openings", openings)
                .with("count", openings.size())
                .with("catalogue", profile.catalogue());
    }
}
