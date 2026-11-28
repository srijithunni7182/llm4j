package io.github.llm4j.examples.injectionweather;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Reads RSS 2.0, RSS 1.0 (RDF, as arXiv publishes) and Atom into {@link FeedItem}s, with the JDK's
 * own XML parser. A feed is hostile input, so a document type declaration is refused outright: no
 * entity is ever expanded and nothing outside the text is ever read.
 *
 * <p>Thread-safe: each call makes its own parser.
 */
public final class FeedParser {

    private static final String DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";

    /** The text was not a feed this parser reads; the message names the source. */
    public static final class NotAFeed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NotAFeed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Reads the items of a feed.
     *
     * @param source the feed's name, put on every item and in any error
     * @param xml the feed as text
     * @param maxItems the most items returned; later ones are left out
     * @return the items in the feed's order, never null
     * @throws NotAFeed when the text is not well-formed XML, declares a document type, or is
     *     neither RSS nor Atom
     */
    public List<FeedItem> parse(String source, String xml, int maxItems) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(xml, "xml");
        if (maxItems < 1) throw new IllegalArgumentException("maxItems must be at least 1, not " + maxItems);
        Element root = read(source, xml).getDocumentElement();
        String kind = root.getLocalName();
        List<Element> entries;
        boolean atom;
        if ("feed".equals(kind)) {
            entries = children(root, "entry");
            atom = true;
        } else if ("rss".equals(kind)) {
            Element channel = first(root, "channel");
            entries = channel == null ? List.of() : children(channel, "item");
            atom = false;
        } else if ("RDF".equals(kind)) {
            entries = children(root, "item");
            atom = false;
        } else {
            throw new NotAFeed("the feed " + source + " is neither RSS nor Atom (its root is <" + kind + ">)", null);
        }
        List<FeedItem> items = new ArrayList<>();
        for (Element e : entries) {
            if (items.size() == maxItems) break;
            items.add(atom ? atomEntry(source, e) : rssItem(source, e));
        }
        return List.copyOf(items);
    }

    private static FeedItem rssItem(String source, Element item) {
        String body = text(item, "encoded");
        if (body.isEmpty()) body = text(item, "description");
        return new FeedItem(source, text(item, "title"), text(item, "link"), firstOf(item, "pubDate", "date"), body);
    }

    private static FeedItem atomEntry(String source, Element entry) {
        String body = text(entry, "content");
        if (body.isEmpty()) body = text(entry, "summary");
        return new FeedItem(source, text(entry, "title"), atomLink(entry), firstOf(entry, "published", "updated"), body);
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

    private static Document read(String source, String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(DISALLOW_DOCTYPE, true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("the JDK's XML parser cannot be made safe here", e);
        } catch (SAXException | IOException e) {
            throw new NotAFeed("the feed " + source + " is not well-formed XML, or declares a document type: " + e.getMessage(), e);
        }
    }

    private static String firstOf(Element parent, String... names) {
        for (String name : names) {
            String t = text(parent, name);
            if (!t.isEmpty()) return t;
        }
        return "";
    }

    private static String text(Element parent, String localName) {
        Element e = first(parent, localName);
        return e == null ? "" : e.getTextContent();
    }

    private static Element first(Element parent, String localName) {
        List<Element> found = children(parent, localName);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<Element> children(Element parent, String localName) {
        List<Element> out = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node n = nodes.item(i);
            if (n instanceof Element e && localName.equals(e.getLocalName())) out.add(e);
        }
        return out;
    }
}
