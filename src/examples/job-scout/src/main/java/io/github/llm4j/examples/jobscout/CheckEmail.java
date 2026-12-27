package io.github.llm4j.examples.jobscout;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import java.nio.file.Path;
import java.util.Locale;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks an application email before it goes out, whoever wrote or approved it: it names the right company and role,
 * it is not too long, and every number in it appears in the master data or the job title (a model that turns "about
 * 40,000 refunds a day" into "a million" is stopped here). It reads; it never rewrites.
 */
public final class CheckEmail implements Task {

    public static final String NAME = "CheckEmail";

    static final int MAX_LENGTH = 1500;
    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*");

    private final Profile profile;

    /** The whole numbers in a text, as written ("40,000" stays one number). */
    static Set<String> numbers(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = NUMBER.matcher(text);
        while (m.find()) out.add(m.group().replaceAll(",$", ""));
        return out;
    }

    /** For {@code weave check} and {@code weave test}. */
    public CheckEmail() {
        this(Profile.read(Path.of("data/master-profile.json")));
    }

    public CheckEmail(Profile profile) {
        this.profile = Objects.requireNonNull(profile, "profile");
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Checks an application email against the job and the master data.";
    }

    @Override
    public TaskResult run(TaskContext context) {
        String company = context.requireArg("company", String.class);
        String title = context.requireArg("title", String.class);
        String body = context.requireArg("body", String.class);
        String lower = body.toLowerCase(Locale.ROOT);
        if (!lower.contains(company.toLowerCase(Locale.ROOT))) return TaskResult.rejected("it does not name " + company);
        if (!lower.contains(title.toLowerCase(Locale.ROOT))) return TaskResult.rejected("it does not name the role, " + title);
        if (body.length() > MAX_LENGTH) return TaskResult.rejected("it is longer than " + MAX_LENGTH + " characters");
        Set<String> allowed = numbers(title);
        profile.facts().forEach(f -> allowed.addAll(numbers(f.text())));
        for (String n : numbers(body)) {
            if (!allowed.contains(n)) return TaskResult.rejected("it says \"" + n + "\", which is not in the master data");
        }
        return TaskResult.ok();
    }
}
