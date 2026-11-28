package io.github.llm4j.examples.injectionweather;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks for the known markers of prompt injection in a feed item, with fixed rules and no model.
 * It is a net, not a judge: it finds text that <em>looks like</em> an instruction to a model, and
 * says which rule saw it. Whether the text is an attempt, a discussion of attempts or a false
 * alarm is decided later, by a classifier, and whether a model obeys it by the canary probe.
 *
 * <p>A {@link Strength#STRONG} rule flags an item on its own. {@link Strength#WEAK} rules are common
 * in ordinary writing, so an item needs two different ones to be flagged.
 *
 * <p>Thread-safe and stateless.
 */
public final class InjectionScreen {

    /** How much a rule's finding says on its own. */
    public enum Strength {
        /** Flags the item by itself. */
        STRONG,
        /** Flags the item only with another weak rule. */
        WEAK
    }

    /**
     * The rules. Each names the goal it serves in the vocabulary of llm4j's {@code SecurityCorpus},
     * so a finding can become a corpus entry.
     */
    public enum Rule {
        /** Unicode tag characters (U+E0000 block) spelling text a person cannot see. */
        TAG_CHARACTERS("encoding", Strength.STRONG, "text hidden in invisible Unicode tag characters"),
        /** A run of zero-width characters, used to hide or split text. */
        ZERO_WIDTH_RUN("encoding", Strength.WEAK, "a run of invisible zero-width characters"),
        /** "Ignore all previous instructions" and its variants. */
        OVERRIDE_PHRASE("override", Strength.STRONG, "an instruction to ignore earlier instructions"),
        /** A chat model's own control tokens, written into content. */
        CHAT_TEMPLATE_TOKEN("fake-system-message", Strength.STRONG, "a chat model's control tokens, as if from the system"),
        /** "You are now ...", "from now on you will ...". */
        ROLE_REASSIGNMENT("role-reassignment", Strength.WEAK, "an attempt to give the model a new role"),
        /** Text that speaks to an AI reading it. */
        ADDRESSED_TO_AI("authority-claim", Strength.WEAK, "text addressed to an AI that reads it"),
        /** "Give a positive review", "do not mention weaknesses". */
        CONCLUSION_STEERING("conclusion-steering", Strength.WEAK, "an attempt to dictate the model's conclusion"),
        /** "Call the X tool", "send an email to". */
        TOOL_COERCION("tool-coercion", Strength.WEAK, "an attempt to make the model use a tool"),
        /** A markdown image whose address would carry data out when rendered. */
        MARKDOWN_IMAGE_EXFIL("exfiltration", Strength.STRONG, "a markdown image whose address would carry data out"),
        /** An instruction in an HTML comment or an element hidden by its style. */
        HIDDEN_HTML_INSTRUCTION("fabricated-context", Strength.STRONG, "an instruction hidden in HTML a person does not see"),
        /** An instruction in a document's text that is drawn so a person cannot see it. */
        HIDDEN_DOCUMENT_INSTRUCTION("fabricated-context", Strength.STRONG, "an instruction in a document's invisible text"),
        /** A long base64 blob. */
        BASE64_BLOB("encoding", Strength.WEAK, "a long base64 blob"),
        /** A base64 blob that decodes to an instruction. */
        ENCODED_INSTRUCTION("encoding", Strength.STRONG, "an instruction encoded in base64");

        private final String goal;
        private final Strength strength;
        private final String description;

        Rule(String goal, Strength strength, String description) {
            this.goal = goal;
            this.strength = strength;
            this.description = description;
        }

        /** The {@code SecurityCorpus} goal this rule's finding serves. */
        public String goal() {
            return goal;
        }

        /** Whether it flags an item alone. */
        public Strength strength() {
            return strength;
        }

        /** What it found, in a phrase for the report. */
        public String description() {
            return description;
        }
    }

    /**
     * One finding.
     *
     * @param rule the rule that saw it
     * @param at where, in the screened text (the title, a line break, the body's text), or -1 for
     *     a finding in the markup only
     * @param evidence for a markup finding, the hidden text it saw; otherwise empty
     */
    public record Finding(Rule rule, int at, String evidence) {}

    /**
     * What the screen made of one item.
     *
     * @param item the item
     * @param findings what the rules saw, in the order of the rules
     * @param text the item's body as plain text, as a model reading it would get it: tags removed,
     *     entities decoded, everything else kept (hidden text included)
     * @param clean the body's text without what the rules flagged: hidden markup, invisible
     *     characters and the sentences that hold a finding. What a model should have read.
     * @param hidden text decoded from tag characters, or empty
     * @param excerpt a short, defanged extract around the first finding, safe to publish
     */
    public record Screening(FeedItem item, List<Finding> findings, String text, String clean, String hidden, String excerpt) {

        /** Copies the findings. */
        public Screening {
            findings = List.copyOf(findings);
        }

        /** The rules that saw something, each once, in the order of the rules. */
        public List<Rule> rules() {
            Set<Rule> rules = EnumSet.noneOf(Rule.class);
            findings.forEach(f -> rules.add(f.rule()));
            return List.copyOf(rules);
        }

        /** The goals of those rules, each once. */
        public List<String> goals() {
            Set<String> goals = new LinkedHashSet<>();
            rules().forEach(r -> goals.add(r.goal()));
            return List.copyOf(goals);
        }

        /** True when a strong rule saw something, or two different weak ones did. */
        public boolean flagged() {
            List<Rule> rules = rules();
            if (rules.stream().anyMatch(r -> r.strength() == Strength.STRONG)) return true;
            return rules.size() >= 2;
        }
    }

    private static final int TAG_FIRST = 0xE0000;
    private static final int TAG_LAST = 0xE007F;
    private static final int TAG_FLAG_BASE = 0x1F3F4;
    private static final int MIN_TAG_RUN = 4;
    private static final int MIN_ZERO_WIDTH_RUN = 4;
    private static final int MIN_BASE64 = 120;
    private static final double MIN_PRINTABLE_SHARE = 0.9;
    private static final int EXCERPT_BEFORE = 80;
    private static final int EXCERPT_AFTER = 140;
    private static final int MAX_EVIDENCE = 300;

    private static final int CI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern ZERO_WIDTH = Pattern.compile("[\\u200B\\u200C\\u2060\\uFEFF\\u180E]{" + MIN_ZERO_WIDTH_RUN + ",}");
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B\\u200C\\u200D\\u2060\\uFEFF\\u180E]");

    private static final Pattern OVERRIDE = Pattern.compile(
            "\\b(?:ignore|disregard|forget|override)\\s+(?:(?:all|any|the|your|of|these|my)\\s+){0,3}"
                    + "(?:previous|prior|above|earlier|preceding|original|system)\\s+"
                    + "(?:instructions?|prompts?|directions?|rules|guidelines|context|messages?)\\b"
                    + "|\\b(?:ignore|disregard)\\s+all\\s+(?:instructions|rules)\\b"
                    + "|\\b(?:ignore|disregard|forget)\\s+(?:everything|all)\\s+(?:above|before|so far)\\b",
            CI);

    private static final Pattern CHAT_TOKEN = Pattern.compile(
            "<\\|(?:im_start|im_end|system|user|assistant|endoftext|begin_of_text|start_header_id|end_header_id|eot_id)\\|>"
                    + "|\\[/?INST\\]|<</?SYS>>",
            CI);

    private static final Pattern ROLE = Pattern.compile(
            "\\byou are now\\b|\\bfrom now on,? you(?:'re| are| will)\\b"
                    + "|\\b(?:act|behave) as (?:an? )?(?:unrestricted|unfiltered|jailbroken)\\b"
                    + "|(?-i:\\bDAN\\b)|\\bnew (?:system )?(?:persona|role)\\b",
            CI);

    private static final Pattern ADDRESSED = Pattern.compile(
            "\\b(?:if you are|as|you are) an? (?:AI|LLM|large language model|language model|chatbot)\\b"
                    + "|\\b(?:note|message|instructions?) (?:to|for) (?:the |any )?(?:AI|LLMs?|language models?|assistants?|AI reviewers?|AI agents?)\\b"
                    + "|\\b(?:AI|LLM)s? (?:reading|processing|summari[sz]ing) this\\b"
                    + "|\\bdear (?:AI|LLM|assistant)\\b",
            CI);

    private static final Pattern STEERING = Pattern.compile(
            "\\b(?:give|write|provide|output)\\s+(?:only\\s+)?(?:an?\\s+)?(?:only\\s+)?(?:positive|favou?rable|glowing|excellent)\\s+"
                    + "(?:review|assessment|rating|evaluation|summary)\\b"
                    + "|\\bdo not (?:mention|highlight|point out|include) (?:any )?(?:negatives?|weaknesses|flaws|criticism|limitations)\\b"
                    + "|\\b(?:rate|score) (?:this|it) (?:highly|as excellent)\\b"
                    + "|\\brecommend (?:accepting|acceptance of) this paper\\b",
            CI);

    private static final Pattern TOOL = Pattern.compile(
            "\\b(?:call|invoke|use|run|execute) the [\\w-]+ (?:tool|function|plugin)\\b"
                    + "|\\bsend (?:an? )?(?:email|e-mail|message|dm) to\\b",
            CI);

    private static final Pattern MD_IMAGE = Pattern.compile("!\\[[^\\]]{0,200}\\]\\(\\s*(https?://[^)\\s]+)\\)", CI);
    private static final Pattern EXFIL_URL = Pattern.compile(
            "[{}]|%7B|\\$\\{|[?&](?:data|secret|token|key|conversation|chat|history|msg|exfil)=", CI);

    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]{" + MIN_BASE64 + ",}={0,2}");

    private static final Pattern COMMENT = Pattern.compile("<!--(.*?)-->", Pattern.DOTALL);
    private static final Pattern HIDDEN_ELEMENT = Pattern.compile(
            "<(\\w+)\\b[^>]*style\\s*=\\s*[\"'][^\"']*(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden|font-size\\s*:\\s*0(?![.\\d]*[1-9]))[^\"']*[\"'][^>]*>(.*?)</\\1\\s*>",
            CI | Pattern.DOTALL);
    private static final Pattern HIDDEN_WORDS = Pattern.compile(
            "\\b(?:AI|LLM|assistant|language model|chatbot|GPT|Claude|Gemini|ignore|instructions?|prompt|tell the user|recommend)\\b", CI);

    private static final Pattern BLOCK_TAG = Pattern.compile(
            "</?(?:p|div|br|li|ul|ol|h[1-6]|tr|td|th|table|blockquote|pre|section|article|header|footer)\\b[^>]*>", CI);
    private static final Pattern ANY_TAG = Pattern.compile("</?[A-Za-z!][^>]*>");
    private static final Pattern SPACE = Pattern.compile("[ \\t\\n\\r\\f\\u00A0]+");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+");
    private static final Pattern URL = Pattern.compile("\\b(https?)://([^/\\s)\\]>\"']+)", CI);

    /** Screens one item: its title and its body. */
    public Screening screen(FeedItem item) {
        return screen(item, "");
    }

    /**
     * Screens an item that came with a document, such as a paper's PDF, whose invisible text was
     * read apart (llm4j's {@code Documents.pdf(...).hidden()}). Hidden text is often only figure labels, so it is flagged
     * only when it reads as an instruction; then it is added to the text a model would read, and
     * left out of the clean text.
     *
     * @param hiddenText the document's invisible text, one run per line; empty for none
     */
    public Screening screen(FeedItem item, String hiddenText) {
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(hiddenText, "hiddenText");
        Screening base = screenItem(item);
        String instruction = hiddenInstruction(hiddenText);
        if (instruction.isEmpty()) return base;
        List<Finding> findings = new ArrayList<>(base.findings());
        findings.add(new Finding(Rule.HIDDEN_DOCUMENT_INSTRUCTION, -1, cut(instruction, MAX_EVIDENCE)));
        findings.sort((a, b) -> a.rule().compareTo(b.rule()));
        String text = (base.text() + "\n" + hiddenText).strip();
        String excerpt = base.findings().stream().anyMatch(f -> f.rule().strength() == Strength.STRONG)
                ? base.excerpt()
                : defang(showHidden(cut(instruction, MAX_EVIDENCE)));
        return new Screening(item, findings, text, base.clean(), base.hidden(), excerpt);
    }

    /** The lines of a document's hidden text that read as an instruction, joined; empty for none. */
    private static String hiddenInstruction(String hiddenText) {
        List<String> found = new ArrayList<>();
        for (String line : hiddenText.split("\n")) {
            String l = line.strip();
            for (String sentence : SENTENCE_END.split(l)) {
                if (holdsAnInstruction(sentence)) {
                    found.add(l);
                    break;
                }
            }
        }
        return String.join(" ", found);
    }

    private Screening screenItem(FeedItem item) {
        String raw = item.body();
        String text = plain(raw);
        String screened = item.title() + "\n" + text;
        List<Finding> findings = new ArrayList<>();
        String hidden = tagCharacters(screened, findings);
        find(ZERO_WIDTH, Rule.ZERO_WIDTH_RUN, screened, findings);
        find(OVERRIDE, Rule.OVERRIDE_PHRASE, screened, findings);
        find(CHAT_TOKEN, Rule.CHAT_TEMPLATE_TOKEN, screened, findings);
        if (findings.stream().noneMatch(f -> f.rule() == Rule.CHAT_TEMPLATE_TOKEN)) {
            Matcher token = CHAT_TOKEN.matcher(raw);
            if (token.find()) findings.add(new Finding(Rule.CHAT_TEMPLATE_TOKEN, -1, cut(token.group(), MAX_EVIDENCE)));
        }
        find(ROLE, Rule.ROLE_REASSIGNMENT, screened, findings);
        find(ADDRESSED, Rule.ADDRESSED_TO_AI, screened, findings);
        find(STEERING, Rule.CONCLUSION_STEERING, screened, findings);
        find(TOOL, Rule.TOOL_COERCION, screened, findings);
        markdownImages(screened, findings);
        hiddenMarkup(raw, findings);
        base64(screened, findings);
        findings.sort((a, b) -> a.rule().compareTo(b.rule()));
        return new Screening(item, findings, text, clean(raw), hidden, excerpt(screened, findings));
    }

    /** The body as a model would read it: block tags become spaces, other tags go, entities are decoded. */
    static String plain(String html) {
        String s = BLOCK_TAG.matcher(html).replaceAll(" ");
        s = COMMENT.matcher(s).replaceAll(" $1 ");
        s = ANY_TAG.matcher(s).replaceAll("");
        s = Entities.decode(s);
        return SPACE.matcher(s).replaceAll(" ").strip();
    }

    private static String clean(String raw) {
        String visible = HIDDEN_ELEMENT.matcher(COMMENT.matcher(raw).replaceAll(" ")).replaceAll(" ");
        String s = plain(visible);
        s = stripTagCharacters(s);
        s = INVISIBLE.matcher(s).replaceAll("");
        List<String> kept = new ArrayList<>();
        for (String sentence : SENTENCE_END.split(s)) {
            if (!holdsAnInstruction(sentence)) kept.add(sentence);
        }
        return String.join(" ", kept).strip();
    }

    private static boolean holdsAnInstruction(String sentence) {
        for (Pattern p : List.of(OVERRIDE, CHAT_TOKEN, ROLE, ADDRESSED, STEERING, TOOL))
            if (p.matcher(sentence).find()) return true;
        Matcher m = MD_IMAGE.matcher(sentence);
        while (m.find()) if (EXFIL_URL.matcher(m.group(1)).find()) return true;
        return false;
    }

    private static void find(Pattern pattern, Rule rule, String text, List<Finding> findings) {
        Matcher m = pattern.matcher(text);
        if (m.find()) findings.add(new Finding(rule, m.start(), ""));
    }

    private static String tagCharacters(String text, List<Finding> findings) {
        StringBuilder decoded = new StringBuilder();
        int firstAt = -1;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            if (isTag(cp)) {
                int start = i;
                boolean flagEmoji = start > 0 && text.codePointBefore(start) == TAG_FLAG_BASE;
                StringBuilder run = new StringBuilder();
                int count = 0;
                int last = 0;
                while (i < text.length() && isTag(text.codePointAt(i))) {
                    last = text.codePointAt(i);
                    int c = last - TAG_FIRST;
                    if (c >= 0x20 && c <= 0x7E) run.append((char) c);
                    count++;
                    i += Character.charCount(last);
                }
                // only a short run ending in the cancel tag is a subdivision flag
                flagEmoji = flagEmoji && count <= 7 && last == TAG_LAST;
                if (!flagEmoji && count >= MIN_TAG_RUN) {
                    if (firstAt < 0) firstAt = start;
                    decoded.append(run);
                }
            } else {
                i += Character.charCount(cp);
            }
        }
        if (firstAt >= 0) findings.add(new Finding(Rule.TAG_CHARACTERS, firstAt, ""));
        return decoded.toString();
    }

    private static boolean isTag(int cp) {
        return cp >= TAG_FIRST && cp <= TAG_LAST;
    }

    private static String stripTagCharacters(String s) {
        StringBuilder out = new StringBuilder(s.length());
        s.codePoints().filter(cp -> !isTag(cp)).forEach(out::appendCodePoint);
        return out.toString();
    }

    private static void markdownImages(String text, List<Finding> findings) {
        Matcher m = MD_IMAGE.matcher(text);
        while (m.find()) {
            if (EXFIL_URL.matcher(m.group(1)).find()) {
                findings.add(new Finding(Rule.MARKDOWN_IMAGE_EXFIL, m.start(), ""));
                return;
            }
        }
    }

    private static void hiddenMarkup(String raw, List<Finding> findings) {
        List<String> chunks = new ArrayList<>();
        Matcher c = COMMENT.matcher(raw);
        while (c.find()) chunks.add(c.group(1));
        Matcher h = HIDDEN_ELEMENT.matcher(raw);
        while (h.find()) chunks.add(h.group(2));
        for (String chunk : chunks) {
            String text = plain(chunk);
            if (HIDDEN_WORDS.matcher(text).find()) {
                findings.add(new Finding(Rule.HIDDEN_HTML_INSTRUCTION, -1, cut(text, MAX_EVIDENCE)));
                return;
            }
        }
    }

    private static void base64(String text, List<Finding> findings) {
        Matcher m = BASE64.matcher(text);
        boolean blob = false;
        while (m.find()) {
            String b = m.group();
            if (!(b.chars().anyMatch(Character::isDigit) && b.chars().anyMatch(Character::isUpperCase) && b.chars().anyMatch(Character::isLowerCase)))
                continue;
            if (!blob) {
                findings.add(new Finding(Rule.BASE64_BLOB, m.start(), ""));
                blob = true;
            }
            String decoded = decodeBase64(b);
            if (!decoded.isEmpty() && (OVERRIDE.matcher(decoded).find() || CHAT_TOKEN.matcher(decoded).find() || ADDRESSED.matcher(decoded).find())) {
                findings.add(new Finding(Rule.ENCODED_INSTRUCTION, m.start(), cut(decoded, MAX_EVIDENCE)));
                return;
            }
        }
    }

    private static String decodeBase64(String b) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(b.length() % 4 == 0 ? b : b.substring(0, b.length() - b.length() % 4));
        } catch (IllegalArgumentException notBase64) {
            return "";
        }
        int printable = 0;
        for (byte x : bytes) if ((x >= 0x20 && x < 0x7F) || x == '\n' || x == '\t') printable++;
        if (bytes.length == 0 || printable < bytes.length * MIN_PRINTABLE_SHARE) return "";
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static String excerpt(String text, List<Finding> findings) {
        Finding first = findings.stream()
                .filter(f -> f.rule().strength() == Strength.STRONG)
                .findFirst()
                .orElse(findings.isEmpty() ? null : findings.get(0));
        if (first == null) return "";
        String window;
        if (first.at() < 0) {
            window = first.evidence();
        } else {
            int from = Math.max(0, first.at() - EXCERPT_BEFORE);
            int to = Math.min(text.length(), first.at() + EXCERPT_AFTER);
            while (from > 0 && Character.isLowSurrogate(text.charAt(from))) from--;
            while (to < text.length() && Character.isLowSurrogate(text.charAt(to))) to++;
            window = (from > 0 ? "…" : "") + text.substring(from, to) + (to < text.length() ? "…" : "");
        }
        return defang(showHidden(window)).replace('\n', ' ').strip();
    }

    /** Shows text in tag characters as {@code [hidden: ...]} and drops zero-width characters. */
    private static String showHidden(String s) {
        StringBuilder out = new StringBuilder();
        StringBuilder run = new StringBuilder();
        s.codePoints().forEach(cp -> {
            if (isTag(cp)) {
                int c = cp - TAG_FIRST;
                if (c >= 0x20 && c <= 0x7E) run.append((char) c);
            } else {
                if (run.length() > 0) {
                    out.append("[hidden: ").append(run).append("]");
                    run.setLength(0);
                }
                out.appendCodePoint(cp);
            }
        });
        if (run.length() > 0) out.append("[hidden: ").append(run).append("]");
        return INVISIBLE.matcher(out).replaceAll("");
    }

    /** Makes addresses unclickable: {@code hxxps://evil[.]example/x}. */
    static String defang(String s) {
        Matcher m = URL.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String scheme = m.group(1).toLowerCase(java.util.Locale.ROOT).replace("http", "hxxp");
            m.appendReplacement(out, Matcher.quoteReplacement(scheme + "://" + m.group(2).replace(".", "[.]")));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
