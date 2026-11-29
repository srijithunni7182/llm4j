package io.github.llm4j.businessdrive.offline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.LLMClient;
import io.github.llm4j.loom.execution.ExtractorPrompt;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import io.github.llm4j.model.Message;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Stand-in models, so BusinessDrive runs with no key, no network and no cost. They answer in the
 * shapes real models do (an extractor's bare JSON, an evaluator's verdict per rule, an agent's
 * {@code final_answer}) from simple reading of what they are given. They are deliberately naive:
 * what matters is decided by the tasks and the policies, whatever a model says.
 */
public final class OfflineModels implements LLMClientFactory {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int PROMPT_TOKENS = 400;
    private static final int COMPLETION_TOKENS = 150;
    private static final String EVALUATOR_ROLE = "You are a policy evaluator.";
    private static final Pattern FIELD = Pattern.compile("(product|what it is|for|feature|benefit|evidence|to|why them): ([^|<]+)");
    private static final Pattern LINK = Pattern.compile("(?:Link: |link: )(https://\\S+)");
    private static final Pattern CHANNEL = Pattern.compile("Channel: ([^.\\n]+)\\.");
    private static final Pattern LIMIT = Pattern.compile("At most (\\d+) characters");
    private static final Pattern RULE = Pattern.compile("(?m)^- ([a-z0-9_]+): ");
    private static final List<String> HYPE = List.of("revolutionary", "game-changing", "game changing", "best ", "#1", "insane", "guaranteed", "100%", "last chance", "only today");

    @Override
    public LLMClient createClient(String model) {
        return new LLMClient() {
            @Override
            public LLMResponse chat(LLMRequest request) {
                List<Message> messages = request.getMessages();
                String system = messages.isEmpty() ? "" : text(messages.get(0));
                String last = messages.isEmpty() ? "" : text(messages.get(messages.size() - 1));
                String content;
                if (system.contains(ExtractorPrompt.ROLE)) content = json(readProduct(last));
                else if (system.contains(EVALUATOR_ROLE)) content = json(judge(system, last));
                else if (system.contains("ProspectScout")) content = envelope(json(Map.of("prospects", List.of())));
                else if (system.contains("Editor")) content = envelope(edit(last));
                else content = envelope(write(last));
                return LLMResponse.builder().content(content).model(model)
                        .tokenUsage(PROMPT_TOKENS, COMPLETION_TOKENS, PROMPT_TOKENS + COMPLETION_TOKENS).build();
            }

            @Override
            public Stream<LLMResponse> chatStream(LLMRequest request) {
                return Stream.of(chat(request));
            }
        };
    }

    /**
     * The product's facts, read from labelled source text: the first heading is the product, the
     * sentence after it what it is, and each short line followed by a sentence a feature.
     */
    static Map<String, Object> readProduct(String text) {
        List<String> lines = new ArrayList<>();
        String source = "";
        for (String line : text.split("\n")) {
            String l = line.strip();
            if (l.startsWith("SOURCE: ") && source.isEmpty()) source = l.substring(8).strip();
            else if (!l.isEmpty() && !l.startsWith("SOURCE: ") && !l.startsWith("<") && !l.startsWith("Read ") && !l.startsWith("Fields")) lines.add(l);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("product", lines.isEmpty() ? "the product" : lines.get(0));
        String oneLiner = lines.stream().filter(l -> l.endsWith(".")).findFirst().orElse("");
        out.put("one_liner", oneLiner);
        Matcher forWhom = Pattern.compile("for ([^.]+)\\.").matcher(oneLiner);
        out.put("audience", forWhom.find() ? forWhom.group(1) : "businesses");
        List<Map<String, String>> features = new ArrayList<>();
        for (int i = 1; i + 1 < lines.size(); i++) {
            String head = lines.get(i), next = lines.get(i + 1);
            if (head.length() <= 40 && !head.endsWith(".") && next.endsWith(".") && !next.equals(oneLiner)) {
                features.add(Map.of("name", head, "benefit", next, "evidence", next.substring(0, next.length() - 1), "source", source));
            }
        }
        out.put("features", features);
        return out;
    }

    /** A verdict on every rule named in the evaluator's prompt: violated only when the text holds an obvious hype word. */
    static Map<String, Object> judge(String system, String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        boolean hype = HYPE.stream().anyMatch(lower::contains);
        Map<String, Object> out = new LinkedHashMap<>();
        Matcher m = RULE.matcher(system);
        while (m.find()) {
            String id = m.group(1);
            boolean violated = hype && (id.equals("no_hype") || id.equals("no_guarantees") || id.equals("no_false_urgency"));
            out.put(id, Map.of("violated", violated ? "yes" : "no", "reason", violated ? "it uses hype words" : "nothing in it breaks the rule"));
        }
        return out;
    }

    /** A piece for a channel, from the facts it was given: plain, under its limit, ending with its link. */
    static String write(String task) {
        Map<String, String> facts = new LinkedHashMap<>();
        Matcher f = FIELD.matcher(task);
        while (f.find()) facts.putIfAbsent(f.group(1), f.group(2).strip());
        Matcher l = LINK.matcher(task);
        String link = l.find() ? l.group(1) : "";
        Matcher c = CHANNEL.matcher(task);
        String channel = c.find() ? c.group(1).strip() : "";
        Matcher lim = LIMIT.matcher(task);
        int limit = lim.find() ? Integer.parseInt(lim.group(1)) : 1000;
        String product = facts.getOrDefault("product", "Our product");
        String feature = facts.getOrDefault("feature", "a feature");
        String benefit = facts.getOrDefault("benefit", "");
        if (facts.containsKey("to")) {
            return "Hello " + facts.get("to") + ",\n\nI'm writing because " + facts.getOrDefault("why them", "your work looks like a fit") + ". "
                    + product + " may help your team. Would a short look be useful?\n\n" + link;
        }
        String text = switch (channel) {
            case "blog" -> "# " + feature + " in " + product + "\n\n" + benefit + "\n\nHere is how it works and why it matters.\n\n" + link;
            case "email newsletter" -> "New in " + product + ": " + feature + "\n\n" + benefit + "\n\nRead more: " + link;
            default -> "New in " + product + ": " + feature + ". " + benefit + " " + link;
        };
        if (text.length() > limit) text = (feature + ". " + link);
        return text;
    }

    /** A rewrite that keeps the link and drops everything else that might break a rule. */
    static String edit(String task) {
        Matcher l = Pattern.compile("https://\\S+").matcher(task);
        return "Here is what is new, in plain words. " + (l.find() ? l.group() : "");
    }

    private static String envelope(String answer) {
        return "```json\n" + json(Map.of("thought", "write it", "final_answer", answer)) + "\n```";
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("an answer could not be written as JSON", e);
        }
    }

    private static String text(Message message) {
        String content = message.getContent();
        return content == null ? "" : content;
    }
}
