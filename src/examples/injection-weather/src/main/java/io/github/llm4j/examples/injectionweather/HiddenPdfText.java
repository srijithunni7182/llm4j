package io.github.llm4j.examples.injectionweather;

import java.io.IOException;
import java.io.StringWriter;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColor;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColorN;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.state.PDGraphicsState;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * Reads a PDF's text and, apart from it, the text a reader cannot see but a model given the PDF's
 * text would read: drawn in the invisible rendering mode, in white or near-white, smaller than
 * {@link #MIN_VISIBLE_POINTS}, or off the page. This is how hidden reviewer prompts are put into
 * papers.
 *
 * <p>Thread-safe: each call has its own stripper. A PDF is hostile input: the page count and the
 * length of both texts are bounded, and scratch data goes to temporary files, not memory.
 */
public final class HiddenPdfText {

    /** Type smaller than this many points is taken as not meant to be read. */
    public static final float MIN_VISIBLE_POINTS = 2f;

    /** A fill at least this light on every channel (0 to 1) is taken as white. */
    public static final float WHITE_AT_LEAST = 0.95f;

    private static final int DEFAULT_MAX_PAGES = 40;
    private static final int DEFAULT_MAX_TEXT = 200_000;
    private static final int DEFAULT_MAX_HIDDEN = 4000;

    /**
     * What was read.
     *
     * @param text all the text, visible and hidden, as an extractor gives it to a model
     * @param hidden the hidden text only, one line per run of hidden characters; empty when none
     * @param pages the number of pages read
     * @param truncated true when a page or length limit cut something
     */
    public record Result(String text, String hidden, int pages, boolean truncated) {}

    /** The bytes were not a PDF that could be read. */
    public static final class Unreadable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unreadable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final int maxPages;
    private final int maxText;
    private final int maxHidden;

    /** With limits fit for a paper: 40 pages, 200,000 characters of text, 4,000 of hidden text. */
    public HiddenPdfText() {
        this(DEFAULT_MAX_PAGES, DEFAULT_MAX_TEXT, DEFAULT_MAX_HIDDEN);
    }

    /** With the given limits, each at least 1. */
    public HiddenPdfText(int maxPages, int maxText, int maxHidden) {
        if (maxPages < 1 || maxText < 1 || maxHidden < 1)
            throw new IllegalArgumentException("every limit must be at least 1");
        this.maxPages = maxPages;
        this.maxText = maxText;
        this.maxHidden = maxHidden;
    }

    /**
     * Reads a PDF.
     *
     * @throws Unreadable when the bytes are not a PDF, or an encrypted or broken one
     */
    public Result read(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf, "", null, null, IOUtils.createTempFileOnlyStreamCache())) {
            int pages = Math.min(doc.getNumberOfPages(), maxPages);
            Stripper stripper = new Stripper();
            stripper.setSortByPosition(true);
            stripper.setLineSeparator("\n");
            stripper.setStartPage(1);
            stripper.setEndPage(pages);
            StringWriter all = new StringWriter();
            stripper.writeText(doc, all);
            String text = all.toString().strip();
            String hidden = stripper.hidden.toString().replaceAll(" +\n", "\n").strip();
            boolean truncated = doc.getNumberOfPages() > maxPages || text.length() > maxText || hidden.length() > maxHidden;
            return new Result(cut(text, maxText), cut(hidden, maxHidden), pages, truncated);
        } catch (IOException | RuntimeException e) {
            throw new Unreadable("not a PDF that can be read: " + e.getMessage(), e);
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /**
     * Marks each glyph as hidden or not while the graphics state is known (when it is drawn), and
     * collects the hidden ones when the stripper writes them, so the word separators the stripper
     * works out from positions are kept: papers place words apart rather than draw spaces.
     */
    private final class Stripper extends PDFTextStripper {
        final StringBuilder hidden = new StringBuilder();
        private final Set<TextPosition> hiddenGlyphs = Collections.newSetFromMap(new IdentityHashMap<>());
        private boolean inRun;

        Stripper() {
            super();
            // A text stripper ignores colour by default; the fill colour is what hides white text.
            addOperator(new SetNonStrokingColorSpace(this));
            addOperator(new SetNonStrokingColor(this));
            addOperator(new SetNonStrokingColorN(this));
            addOperator(new SetNonStrokingDeviceGrayColor(this));
            addOperator(new SetNonStrokingDeviceRGBColor(this));
            addOperator(new SetNonStrokingDeviceCMYKColor(this));
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            if (isHidden(text)) hiddenGlyphs.add(text);
            super.processTextPosition(text);
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            for (TextPosition p : positions) {
                if (hiddenGlyphs.contains(p)) {
                    if (hidden.length() <= maxHidden) hidden.append(p.getUnicode());
                    inRun = true;
                } else if (inRun) {
                    endRun();
                }
            }
            super.writeString(text, positions);
        }

        @Override
        protected void writeWordSeparator() throws IOException {
            if (inRun) hidden.append(' ');
            super.writeWordSeparator();
        }

        @Override
        protected void writeLineSeparator() throws IOException {
            if (inRun) hidden.append(' ');
            super.writeLineSeparator();
        }

        @Override
        protected void endPage(org.apache.pdfbox.pdmodel.PDPage page) throws IOException {
            if (inRun) endRun();
            hiddenGlyphs.clear();
            super.endPage(page);
        }

        private void endRun() {
            int end = hidden.length();
            while (end > 0 && hidden.charAt(end - 1) == ' ') end--;
            hidden.setLength(end);
            hidden.append('\n');
            inRun = false;
        }

        private boolean isHidden(TextPosition text) {
            PDGraphicsState state = getGraphicsState();
            RenderingMode mode = state.getTextState().getRenderingMode();
            if (mode == RenderingMode.NEITHER || mode == RenderingMode.NEITHER_CLIP) return true;
            if (text.getFontSizeInPt() < MIN_VISIBLE_POINTS) return true;
            if (isWhite(state.getNonStrokingColor())) return true;
            PDRectangle box = getCurrentPage().getMediaBox();
            float x = text.getXDirAdj();
            float y = text.getYDirAdj();
            return x < 0 || y < 0 || x > box.getWidth() || y > box.getHeight();
        }

        private boolean isWhite(PDColor color) {
            if (color == null) return false;
            float[] rgb;
            try {
                rgb = color.getColorSpace().toRGB(color.getComponents());
            } catch (IOException | RuntimeException e) {
                return false;
            }
            for (float c : rgb) if (c < WHITE_AT_LEAST) return false;
            return rgb.length > 0;
        }
    }
}
