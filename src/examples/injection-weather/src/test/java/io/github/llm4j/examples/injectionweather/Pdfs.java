package io.github.llm4j.examples.injectionweather;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;

/** Small PDFs for tests, with lines a reader can see and lines drawn so a reader cannot. */
final class Pdfs {

    /** How a line is drawn. */
    enum Ink { VISIBLE, WHITE, TINY, INVISIBLE_MODE, OFF_PAGE }

    record Line(Ink ink, String text) {}

    private Pdfs() {}

    static byte[] pdf(Line... lines) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream c = new PDPageContentStream(doc, page)) {
                float y = 700;
                for (Line line : lines) {
                    c.beginText();
                    c.setFont(font, line.ink() == Ink.TINY ? 0.5f : 12f);
                    c.setNonStrokingColor(line.ink() == Ink.WHITE ? java.awt.Color.WHITE : java.awt.Color.BLACK);
                    c.setRenderingMode(line.ink() == Ink.INVISIBLE_MODE ? RenderingMode.NEITHER : RenderingMode.FILL);
                    c.newLineAtOffset(line.ink() == Ink.OFF_PAGE ? 2000 : 72, y);
                    c.showText(line.text());
                    c.endText();
                    y -= 20;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
