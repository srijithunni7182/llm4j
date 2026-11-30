package io.github.llm4j.businessdrive.net;

import java.util.regex.Pattern;

/** Turns a page's HTML into readable text, with no parser: scripts, styles and tags go, entities are decoded. */
public final class Html {

    private static final Pattern DROP = Pattern.compile("(?is)<(script|style|noscript|svg|template)\\b.*?</\\1\\s*>|<!--.*?-->");
    private static final Pattern BLOCK = Pattern.compile("(?i)<\\s*(br|/p|/div|/li|/h[1-6]|/tr|/section|/article)\\b[^>]*>");
    private static final Pattern TAG = Pattern.compile("<[^>]*>");

    private Html() {}

    /** The text of {@code html}, one block per line, runs of space made one. */
    public static String text(String html) {
        if (html == null) return "";
        String s = DROP.matcher(html).replaceAll(" ");
        s = BLOCK.matcher(s).replaceAll("\n");
        s = TAG.matcher(s).replaceAll(" ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'");
        s = s.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll(" *\\n[ \\n]*", "\n");
        return s.strip();
    }
}
