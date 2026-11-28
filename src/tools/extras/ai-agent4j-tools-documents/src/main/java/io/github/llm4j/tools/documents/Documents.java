package io.github.llm4j.tools.documents;

import io.github.llm4j.tools.ToolRefusal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The text of a document from Java: what the {@code documents} tool reads, for a program or a task
 * that has a file or a PDF's bytes in hand (a paper it just downloaded). PDF, DOCX, HTML and plain
 * text; for a PDF, {@link Extracted#hidden()} is the text a reader cannot see.
 *
 * <p>A document is hostile input: the page count and the length of the text are bounded, and a
 * PDF's scratch data goes to temporary files.
 */
public final class Documents {

    /** How much of a document is read. */
    public record Limits(int maxPages, int maxChars) {
        /** The tool's defaults: 500 pages, 200,000 characters. */
        public static final Limits DEFAULT = new Limits(DocumentsKind.DEFAULT_PAGES, DocumentsKind.DEFAULT_CHARS);

        /** Checks that both are positive. */
        public Limits {
            if (maxPages < 1 || maxChars < 1) throw new IllegalArgumentException("maxPages and maxChars must be at least 1");
        }
    }

    private Documents() {}

    /**
     * The text of a PDF given as bytes.
     *
     * @throws ToolRefusal when the bytes are not a PDF this can read (encrypted, broken, not a PDF)
     */
    public static Extracted pdf(byte[] pdf, Limits limits) {
        Objects.requireNonNull(pdf, "pdf");
        Objects.requireNonNull(limits, "limits");
        if (pdf.length > DocumentsKind.MAX_BYTES)
            throw new ToolRefusal("the PDF is " + pdf.length + " bytes, over the most a document may be (" + DocumentsKind.MAX_BYTES + ")");
        try {
            return PdfText.read(pdf, limits.maxPages(), limits.maxChars()).cut(limits.maxChars());
        } catch (IOException e) {
            throw new ToolRefusal("not a PDF that can be read: " + e.getMessage(), e);
        }
    }

    /**
     * The text of a file, by its extension: {@code .pdf}, {@code .docx}, {@code .html}/{@code
     * .htm}, or {@code .txt}/{@code .md}/{@code .csv}.
     *
     * @throws ToolRefusal for another extension, a file over {@code DocumentsKind.MAX_BYTES}, or a
     *     file that cannot be read as its kind
     */
    public static Extracted read(Path file, Limits limits) {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(limits, "limits");
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        try {
            long size = Files.size(file);
            if (size > DocumentsKind.MAX_BYTES)
                throw new ToolRefusal(file.getFileName() + " is " + size + " bytes, over the most a document may be (" + DocumentsKind.MAX_BYTES + ")");
            Extracted e;
            if (name.endsWith(".pdf")) e = PdfText.read(file, limits.maxPages(), limits.maxChars());
            else if (name.endsWith(".docx")) e = DocxText.read(file, DocumentsKind.MAX_BYTES, limits.maxChars());
            else if (name.endsWith(".html") || name.endsWith(".htm")) e = HtmlText.read(Files.readString(file, StandardCharsets.UTF_8), limits.maxChars());
            else if (name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv"))
                e = new Extracted("text", Files.readString(file, StandardCharsets.UTF_8), List.of(), false);
            else throw new ToolRefusal("only PDF, DOCX, HTML and text files are read (.pdf, .docx, .html, .htm, .txt, .md, .csv)");
            return e.cut(limits.maxChars());
        } catch (IOException | java.io.UncheckedIOException e) {
            throw new ToolRefusal(file.getFileName() + " could not be read as " + name.replaceAll(".*\\.", "") + ": " + e.getMessage(), e);
        }
    }
}
