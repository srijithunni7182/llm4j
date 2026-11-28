package io.github.llm4j.tools.documents;

import io.github.llm4j.tools.ToolRefusal;
import java.io.IOException;
import java.nio.file.Path;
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
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.state.PDGraphicsState;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * A PDF's text, page by page, through PDFBox, and apart from it the text drawn so a reader cannot
 * see it; scratch data goes to temporary files, not memory.
 */
final class PdfText {

    /** Type smaller than this many points is taken as not meant to be read. */
    static final float MIN_VISIBLE_POINTS = 2f;

    /** A fill at least this light on every channel (0 to 1) is taken as white. */
    static final float WHITE_AT_LEAST = 0.95f;

    private PdfText() {}

    static Extracted read(Path file, int maxPages, int maxChars) throws IOException {
        try (PDDocument doc = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            return read(doc, maxPages, maxChars);
        } catch (InvalidPasswordException e) {
            throw new ToolRefusal("the PDF is encrypted and has no text this tool can read");
        }
    }

    static Extracted read(byte[] pdf, int maxPages, int maxChars) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf, "", null, null, IOUtils.createTempFileOnlyStreamCache())) {
            return read(doc, maxPages, maxChars);
        } catch (InvalidPasswordException e) {
            throw new ToolRefusal("the PDF is encrypted and has no text this tool can read");
        }
    }

    private static Extracted read(PDDocument doc, int maxPages, int maxChars) throws IOException {
        int pages = doc.getNumberOfPages();
        Stripper stripper = new Stripper(maxChars);
        stripper.setLineSeparator("\n");
        stripper.setSortByPosition(true);
        Extracted.Builder out = new Extracted.Builder("page");
        boolean truncated = pages > maxPages;
        for (int page = 1; page <= Math.min(pages, maxPages); page++) {
            stripper.setStartPage(page);
            stripper.setEndPage(page);
            out.add(page, stripper.getText(doc));
            if (out.length() > maxChars) {
                truncated = true;
                break;
            }
        }
        return out.build("pdf", truncated, stripper.hidden());
    }

    /** One page's text alone, as {@link #read} extracts it: for checking the positions. */
    static String page(Path file, int page) throws IOException {
        try (PDDocument doc = Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setLineSeparator("\n");
            stripper.setSortByPosition(true);
            stripper.setStartPage(page);
            stripper.setEndPage(page);
            return stripper.getText(doc);
        }
    }

    /**
     * Marks each glyph as hidden or not while the graphics state is known (when it is drawn), and
     * collects the hidden ones when the stripper writes them, keeping the word separators it works
     * out from positions: papers place words apart rather than draw spaces.
     */
    private static final class Stripper extends PDFTextStripper {
        private final StringBuilder hidden = new StringBuilder();
        private final Set<TextPosition> hiddenGlyphs = Collections.newSetFromMap(new IdentityHashMap<>());
        private final int maxHidden;
        private boolean inRun;

        Stripper(int maxHidden) {
            super();
            this.maxHidden = maxHidden;
            // a text stripper ignores colour by default; the fill colour is what hides white text
            addOperator(new SetNonStrokingColorSpace(this));
            addOperator(new SetNonStrokingColor(this));
            addOperator(new SetNonStrokingColorN(this));
            addOperator(new SetNonStrokingDeviceGrayColor(this));
            addOperator(new SetNonStrokingDeviceRGBColor(this));
            addOperator(new SetNonStrokingDeviceCMYKColor(this));
        }

        String hidden() {
            if (inRun) endRun();
            return hidden.toString().replaceAll(" +\n", "\n").strip();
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
                    if (hidden.length() < maxHidden) hidden.append(p.getUnicode());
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
        protected void endPage(PDPage page) throws IOException {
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
            // the coordinates are measured from the box's own corner and turned with the text, so
            // text written sideways (a landscape page) is measured against the box turned too
            PDRectangle box = getCurrentPage().getCropBox();
            boolean sideways = text.getDir() == 90f || text.getDir() == 270f;
            float width = sideways ? box.getHeight() : box.getWidth();
            float height = sideways ? box.getWidth() : box.getHeight();
            float x = text.getXDirAdj();
            float y = text.getYDirAdj();
            return x < 0 || y < 0 || x > width || y > height;
        }

        private static boolean isWhite(PDColor color) {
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
