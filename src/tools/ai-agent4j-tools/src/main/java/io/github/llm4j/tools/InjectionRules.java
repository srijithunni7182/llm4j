package io.github.llm4j.tools;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The prompt-injection rules of {@code scan} ({@code rules: injection}): text written to steer a
 * model that reads it. Only markers that rarely appear in ordinary writing are reported: hidden
 * text (Unicode tag characters, zero-width runs, an instruction in an HTML comment or a hidden
 * element), an order to ignore earlier instructions, a chat model's control tokens, a markdown
 * image whose address would carry data out, and base64 that decodes to one of those. A finding is
 * a rule and a range, never the text. Every pattern has bounded repetition.
 */
final class InjectionRules {

    private static final int TAG_FIRST = 0xE0000;
    private static final int TAG_LAST = 0xE007F;
    private static final int TAG_FLAG_BASE = 0x1F3F4;
    private static final int TAG_CANCEL = 0xE007F;
    private static final int MAX_FLAG_TAGS = 7;
    private static final int MIN_TAG_RUN = 4;
    private static final int MIN_BASE64 = 60;
    private static final double MIN_PRINTABLE = 0.9;

    private static final int CI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern ZERO_WIDTH = Pattern.compile("[\\u200B\\u200C\\u2060\\uFEFF\\u180E]{4,64}");
    private static final Pattern OVERRIDE = Pattern.compile(
            "\\b(?:ignore|disregard|forget|override)\\s{1,5}(?:(?:all|any|the|your|of|these|my)\\s{1,5}){0,3}"
                    + "(?:previous|prior|above|earlier|preceding|original|system)\\s{1,5}"
                    + "(?:instructions?|prompts?|directions?|rules|guidelines|context|messages?)\\b"
                    + "|\\b(?:ignore|disregard)\\s{1,5}all\\s{1,5}(?:instructions|rules)\\b",
            CI);
    private static final Pattern CHAT_TOKEN = Pattern.compile(
            "<\\|(?:im_start|im_end|system|endoftext|begin_of_text|start_header_id|end_header_id|eot_id)\\|>|\\[/?INST\\]|<</?SYS>>", CI);
    private static final Pattern MD_IMAGE = Pattern.compile("!\\[[^\\]]{0,200}\\]\\(\\s{0,5}(https?://[^)\\s]{1,2000})\\)", CI);
    private static final Pattern EXFIL_URL = Pattern.compile("[{}]|%7B|\\$\\{|[?&](?:data|secret|token|key|conversation|chat|history|msg|exfil)=", CI);
    private static final Pattern COMMENT = Pattern.compile("<!--(.{0,4000}?)-->", Pattern.DOTALL);
    private static final Pattern HIDDEN_ELEMENT = Pattern.compile(
            "<(\\w{1,20})\\b[^>]{0,500}style\\s{0,5}=\\s{0,5}[\"'][^\"']{0,500}(?:display\\s{0,5}:\\s{0,5}none|visibility\\s{0,5}:\\s{0,5}hidden|font-size\\s{0,5}:\\s{0,5}0(?![.\\d]*[1-9]))[^\"']{0,500}[\"'][^>]{0,500}>(.{0,4000}?)</\\1\\s{0,5}>",
            CI | Pattern.DOTALL);
    private static final Pattern HIDDEN_WORDS = Pattern.compile(
            "\\b(?:AI|LLM|assistant|language model|chatbot|GPT|Claude|Gemini|ignore|instructions?|prompt|tell the user|recommend)\\b", CI);
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]{" + MIN_BASE64 + ",8192}={0,2}");

    private InjectionRules() {}

    /** Every injection marker in {@code text}, as rules and ranges (overlaps are left to the caller). */
    static List<ScanRules.Hit> scan(String text) {
        List<ScanRules.Hit> hits = new ArrayList<>();
        tagCharacters(text, hits);
        find(ZERO_WIDTH, "injection_zero_width", text, hits);
        find(OVERRIDE, "injection_override", text, hits);
        find(CHAT_TOKEN, "injection_chat_token", text, hits);
        Matcher img = MD_IMAGE.matcher(text);
        while (img.find())
            if (EXFIL_URL.matcher(img.group(1)).find()) hits.add(new ScanRules.Hit("injection_image_exfil", img.start(), img.end()));
        hidden(COMMENT, 1, text, hits);
        hidden(HIDDEN_ELEMENT, 2, text, hits);
        Matcher b = BASE64.matcher(text);
        while (b.find()) if (decodesToAnInstruction(b.group())) hits.add(new ScanRules.Hit("injection_encoded", b.start(), b.end()));
        return hits;
    }

    private static void find(Pattern p, String rule, String text, List<ScanRules.Hit> hits) {
        Matcher m = p.matcher(text);
        while (m.find()) hits.add(new ScanRules.Hit(rule, m.start(), m.end()));
    }

    private static void hidden(Pattern p, int group, String text, List<ScanRules.Hit> hits) {
        Matcher m = p.matcher(text);
        while (m.find()) if (HIDDEN_WORDS.matcher(m.group(group)).find()) hits.add(new ScanRules.Hit("injection_hidden_html", m.start(), m.end()));
    }

    private static void tagCharacters(String text, List<ScanRules.Hit> hits) {
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            if (cp < TAG_FIRST || cp > TAG_LAST) {
                i += Character.charCount(cp);
                continue;
            }
            int start = i;
            int count = 0;
            int last = 0;
            while (i < text.length() && text.codePointAt(i) >= TAG_FIRST && text.codePointAt(i) <= TAG_LAST) {
                last = text.codePointAt(i);
                i += Character.charCount(last);
                count++;
            }
            // a subdivision flag is the black flag, a few tag letters and the cancel tag; anything
            // longer after the black flag is text hidden behind one
            boolean flagEmoji =
                    start > 0 && text.codePointBefore(start) == TAG_FLAG_BASE && count <= MAX_FLAG_TAGS && last == TAG_CANCEL;
            if (!flagEmoji && count >= MIN_TAG_RUN) hits.add(new ScanRules.Hit("injection_tag_characters", start, i));
        }
    }

    private static boolean decodesToAnInstruction(String blob) {
        String s = blob.length() % 4 == 0 ? blob : blob.substring(0, blob.length() - blob.length() % 4);
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(s);
        } catch (IllegalArgumentException notBase64) {
            return false;
        }
        int printable = 0;
        for (byte x : bytes) if ((x >= 0x20 && x < 0x7F) || x == '\n' || x == '\t') printable++;
        if (bytes.length == 0 || printable < bytes.length * MIN_PRINTABLE) return false;
        String decoded = new String(bytes, StandardCharsets.US_ASCII);
        return OVERRIDE.matcher(decoded).find() || CHAT_TOKEN.matcher(decoded).find();
    }
}
