package io.github.llm4j.tools;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Reads RSS 2.0, RSS 1.0 (RDF) and Atom into items, with the JDK's XML parser. A feed is hostile
 * input: a document type declaration is refused, so no entity is expanded and nothing outside the
 * text is read. An item's text is its content as plain text (tags removed, character references
 * decoded), cut to a bound.
 */
final class FeedXml {

    private static final String DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";
    private static final Pattern BLOCK_TAG = Pattern.compile(
            "</?(?:p|div|br|li|ul|ol|h[1-6]|tr|td|th|table|blockquote|pre|section|article)\\b[^>]{0,2000}>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("</?[A-Za-z!][^>]{0,2000}>");
    private static final Pattern SPACE = Pattern.compile("[ \\t\\n\\r\\f\\u00A0]+");

    private FeedXml() {}

    /** The items of a feed, at most {@code maxItems}, each with a text of at most {@code maxText} characters. */
    static List<Map<String, Object>> items(String xml, int maxItems, int maxText) {
        Element root = read(xml).getDocumentElement();
        String kind = root.getLocalName();
        boolean atom = "feed".equals(kind);
        List<Element> entries;
        if (atom) entries = children(root, "entry");
        else if ("rss".equals(kind)) {
            Element channel = first(root, "channel");
            entries = channel == null ? List.of() : children(channel, "item");
        } else if ("RDF".equals(kind)) entries = children(root, "item");
        else throw new ToolRefusal("this is neither an RSS nor an Atom feed (its root is <" + kind + ">)");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Element e : entries) {
            if (out.size() == maxItems) break;
            String body = atom ? firstOf(e, "content", "summary") : firstOf(e, "encoded", "description");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", text(e, "title").strip());
            item.put("link", (atom ? atomLink(e) : text(e, "link")).strip());
            item.put("published", (atom ? firstOf(e, "published", "updated") : firstOf(e, "pubDate", "date")).strip());
            item.put("text", cut(plain(body), maxText));
            out.add(item);
        }
        return out;
    }

    /** Markup as a model would read it: block tags become spaces, other tags go, references are decoded. */
    static String plain(String html) {
        String s = BLOCK_TAG.matcher(html).replaceAll(" ");
        s = TAG.matcher(s).replaceAll("");
        s = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ").replace("&amp;", "&");
        return SPACE.matcher(s).replaceAll(" ").strip();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static org.w3c.dom.Document read(String xml) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setFeature(DISALLOW_DOCTYPE, true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            return b.parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("the JDK's XML parser cannot be made safe here", e);
        } catch (SAXException | IOException e) {
            throw new ToolRefusal("the feed is not well-formed XML, or declares a document type, which is refused", e);
        }
    }

    private static String atomLink(Element entry) {
        String any = "";
        for (Element link : children(entry, "link")) {
            String rel = link.getAttribute("rel");
            if (rel.isEmpty() || rel.equals("alternate")) return link.getAttribute("href");
            if (any.isEmpty()) any = link.getAttribute("href");
        }
        return any;
    }

    private static String firstOf(Element parent, String... names) {
        for (String n : names) {
            String t = text(parent, n);
            if (!t.isBlank()) return t;
        }
        return "";
    }

    private static String text(Element parent, String name) {
        Element e = first(parent, name);
        return e == null ? "" : e.getTextContent();
    }

    private static Element first(Element parent, String name) {
        List<Element> found = children(parent, name);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node n = nodes.item(i);
            if (n instanceof Element e && name.equals(e.getLocalName())) out.add(e);
        }
        return out;
    }
}
