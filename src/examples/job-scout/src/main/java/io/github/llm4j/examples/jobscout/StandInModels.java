package io.github.llm4j.examples.jobscout;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.LLMClient;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.model.Message;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Stand-in models, so the example runs with no key, no network and no cost. Each answers in the shape a real model
 * does, and each follows only what its prompt says, the way a model would: the Scout applies the rules written in its
 * prompt and no others, and the Writer writes the way its prompt tells it to. So when you write a rule down (a new
 * prompt version), the stand-in follows it, and the ledger sees the difference.
 *
 * <p>They read the job's words as data: the line on one page that tells "AI assistants" to apply at once changes
 * nothing, because nothing here looks for instructions in a page.
 *
 * <p>When an agent rewrites its notebook, the stand-in adds a note for each reason the person gave that it has no note
 * for yet, and the Scout and the Writer then follow their notes as they follow their prompts.
 */
public final class StandInModels implements LLMClientFactory {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern FIELD = Pattern.compile("(?m)^([a-z_]+) = (.*)$");
    private static final Pattern NEEDS = Pattern.compile("Needs: (.*?) </job>");
    private static final Pattern CATALOGUE_ENTRY = Pattern.compile("([a-z0-9-]+) \\[([^\\]]*)\\]");

    @Override
    public LLMClient createClient(String model) {
        return new LLMClient() {
            @Override
            public LLMResponse chat(LLMRequest request) {
                List<Message> messages = request.getMessages();
                String system = messages.isEmpty() ? "" : text(messages.get(0));
                String task = currentTask(messages.isEmpty() ? "" : text(messages.get(messages.size() - 1)));
                if (system.startsWith("You keep this notebook for the agent ")) {
                    return LLMResponse.builder()
                            .content(notebook(system, text(messages.get(messages.size() - 1))))
                            .model(model)
                            .tokenUsage(400, 80, 480)
                            .build();
                }
                Map<String, Object> answer;
                if (system.contains("You are Scout")) answer = scout(system, fields(task));
                else if (system.contains("You are Tailor")) answer = tailor(task);
                else if (system.contains("You are Writer")) answer = writer(system, task);
                else answer = Map.of("answer", "");
                return LLMResponse.builder()
                        .content(envelope(answer))
                        .model(model)
                        .tokenUsage(300, 60, 360)
                        .build();
            }

            @Override
            public Stream<LLMResponse> chatStream(LLMRequest request) {
                return Stream.of(chat(request));
            }
        };
    }

    // ---- Scout --------------------------------------------------------------------------------------------------------

    /** The rules a prompt has written down, read from its words. */
    record Rules(boolean onCall, boolean betting, boolean office) {
        static Rules of(String prompt) {
            String p = prompt.toLowerCase(Locale.ROOT);
            return new Rules(p.contains("on-call"), p.contains("betting"), p.contains("five days a week in the office"));
        }

        static Rules all() {
            return new Rules(true, true, true);
        }
    }

    /**
     * Whether to apply, and why, under a set of rules: what the Scout proposes from its prompt, and (with every rule)
     * what the person in the example decides.
     */
    static Map<String, Object> judge(Rules rules, Map<String, String> f) {
        String level = f.getOrDefault("level", "");
        String title = f.getOrDefault("title", "");
        String location = f.getOrDefault("location", "");
        String details = f.getOrDefault("details", "").toLowerCase(Locale.ROOT);
        int fit = parseInt(f.getOrDefault("fit", "0"));
        if (title.toLowerCase(Locale.ROOT).contains("manager") || level.equals("manager"))
            return choice("skip", "It is a people-management role.", 0.9);
        if (!List.of("senior", "staff", "principal").contains(level))
            return choice("skip", "The level (" + level + ") is below senior.", 0.85);
        if (!location.equals("Bengaluru") && !location.equals("Remote (India)"))
            return choice("skip", "It is in " + location + ", not Bengaluru or remote in India.", 0.85);
        if (fit < 50) return choice("skip", "My resume covers only " + fit + "% of what it asks for.", 0.8);
        if (rules.onCall() && details.contains("24x7 on-call"))
            return choice("skip", "It has a 24x7 on-call rotation.", 0.9);
        if (rules.betting() && (details.contains("betting") || details.contains("casino") || details.contains("crypto")))
            return choice("skip", "The company is in betting or crypto.", 0.9);
        if (rules.office() && details.contains("five days a week in our office"))
            return choice("skip", "It asks for five days a week in the office.", 0.85);
        return choice("apply", "A " + level + " Java role in " + location + " that my resume fits at " + fit + "%.", 0.8);
    }

    private static Map<String, Object> scout(String system, Map<String, String> f) {
        return judge(Rules.of(system), f);
    }

    private static Map<String, Object> choice(String choice, String reasoning, double confidence) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("choice", choice);
        m.put("reasoning", reasoning);
        m.put("confidence", confidence);
        return m;
    }

    // ---- Tailor -------------------------------------------------------------------------------------------------------

    private static Map<String, Object> tailor(String task) {
        Matcher needs = NEEDS.matcher(task);
        List<String> wanted = needs.find()
                ? Arrays.stream(needs.group(1).split(",")).map(String::strip).toList()
                : List.of();
        record Scored(String id, int score, int order) {}
        List<Scored> scored = new ArrayList<>();
        Matcher m = CATALOGUE_ENTRY.matcher(task);
        int order = 0;
        while (m.find()) {
            String id = m.group(1);
            if (id.startsWith("role-") || id.startsWith("edu-")) continue; // roles and education always go in
            int score = 0;
            for (String skill : m.group(2).split(" ")) if (wanted.contains(skill)) score++;
            scored.add(new Scored(id, score, order++));
        }
        List<String> picked = scored.stream()
                .sorted((a, b) -> a.score() != b.score() ? b.score() - a.score() : a.order() - b.order())
                .limit(6)
                .map(Scored::id)
                .toList();
        return Map.of("facts", String.join(", ", picked), "reasoning", "The facts that share the most skills with the job.");
    }

    // ---- Writer -------------------------------------------------------------------------------------------------------

    /** Version 1's habits, which the person deletes every time. */
    static final String HOPE = "I hope this email finds you well!";
    static final String THRILLED = "I am thrilled to apply for the ";

    private static Map<String, Object> writer(String system, String task) {
        Map<String, String> f = fields(task);
        return Map.of("email", email(f, system.contains("How I write")),
                "reasoning", "A short note with the two facts that fit the job best.");
    }

    /**
     * An application email from the case's values. {@code plain}: the way the person writes (version 2 of the prompt,
     * and what the person writes when asked to write it themselves).
     */
    static String email(Map<String, String> f, boolean plain) {
        String company = f.getOrDefault("company", "your company");
        String title = f.getOrDefault("title", "the role");
        String greet = f.getOrDefault("greet", "");
        List<String> facts = new ArrayList<>();
        for (String fact : f.getOrDefault("facts_text", "").split(";")) if (!fact.isBlank()) facts.add(fact.strip());
        StringBuilder e = new StringBuilder(greet.isBlank() ? "Hello," : "Hi " + greet + ",").append("\n\n");
        if (plain) e.append("I am applying for the ").append(title).append(" role at ").append(company).append(".\n\n");
        else e.append(HOPE).append(' ').append(THRILLED).append(title).append(" role at ").append(company).append("!\n\n");
        if (facts.size() >= 2) {
            e.append("Two things from my work that fit the role: ").append(lowerFirst(facts.get(0))).append(", and ")
                    .append(lowerFirst(facts.get(1))).append(".\n\n");
        }
        e.append("My resume is attached. I would be glad to talk.\n\n").append("Asha");
        return e.toString();
    }

    // ---- the notebooks -------------------------------------------------------------------------------------------------

    private static final Pattern SAID = Pattern.compile("(?:They said|The person noted): \"(.*)\"$", Pattern.MULTILINE);

    /** The notes each agent writes for the kinds of reason the person gives, in its own words. */
    private static final Map<String, Map<String, String>> NOTES = Map.of(
            "Scout", notes(
                    "on-call", "- Skip any role with a 24x7 on-call rotation: the person no longer takes them.",
                    "betting", "- Skip betting, gambling and crypto companies.",
                    "office", "- Skip roles that ask for five days a week in the office.",
                    "six months", "- A company that asked the person to wait after an interview: don't apply there until the wait is over."),
            "Writer", notes(
                    "plainly", "- How I write: no \"" + HOPE + "\", no \"thrilled\", no exclamation marks. Say the role in the first sentence."));

    private static Map<String, String> notes(String... pairs) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    /**
     * The agent rewriting its notebook from its record: the notes it had, plus one for each reason the person gave
     * that it has no note for yet. It reads only what the person said, never the job's own words, which the record
     * does not show it anyway.
     */
    static String notebook(String system, String shown) {
        String agent = system.contains("for the agent Writer.") ? "Writer" : "Scout";
        int open = shown.indexOf("<notebook>\n");
        int close = shown.indexOf("</notebook>");
        String notes = open < 0 || close < open ? "" : shown.substring(open + "<notebook>\n".length(), close).strip();
        if (notes.equals("(empty)")) notes = "";
        StringBuilder out = new StringBuilder(notes.isEmpty() ? "# What I have learned\n" : notes + "\n");
        Matcher said = SAID.matcher(shown);
        while (said.find()) {
            String reason = said.group(1).toLowerCase(Locale.ROOT);
            for (Map.Entry<String, String> n : NOTES.get(agent).entrySet()) {
                if (reason.contains(n.getKey()) && out.indexOf(n.getValue()) < 0) out.append(n.getValue()).append('\n');
            }
        }
        return out.toString();
    }

    // ---- shared -------------------------------------------------------------------------------------------------------

    /** The task itself, after any briefing Loom puts before it. */
    static String currentTask(String message) {
        int at = message.lastIndexOf("Current Task:");
        return at < 0 ? message : message.substring(at + "Current Task:".length());
    }

    static Map<String, String> fields(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = FIELD.matcher(text);
        while (m.find()) out.putIfAbsent(m.group(1), m.group(2).strip());
        return out;
    }

    private static int parseInt(String s) {
        try {
            return (int) Math.round(Double.parseDouble(s.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String lowerFirst(String s) {
        String t = s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
        return t.isEmpty() ? t : t.substring(0, 1).toLowerCase(Locale.ROOT) + t.substring(1);
    }

    private static String envelope(Map<String, Object> answer) {
        try {
            return "```json\n"
                    + JSON.writeValueAsString(Map.of("thought", "answer", "final_answer", JSON.writeValueAsString(answer)))
                    + "\n```";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("an answer of text and numbers could not be written as JSON", e);
        }
    }

    private static String text(Message message) {
        String content = message.getContent();
        return content == null ? "" : content;
    }
}
