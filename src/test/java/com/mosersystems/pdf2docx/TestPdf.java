package com.mosersystems.pdf2docx;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;

/** Builds small PDFs; y is measured from the top of the page, like in {@link PageContent}. */
final class TestPdf implements AutoCloseable {

    static final PDFont REGULAR = new PDType1Font(FontName.HELVETICA);
    static final PDFont BOLD = new PDType1Font(FontName.HELVETICA_BOLD);

    final PDDocument document = new PDDocument();
    PDPageContentStream out;
    private float height;

    TestPdf() throws IOException {
        page(PDRectangle.A4);
    }

    TestPdf page(PDRectangle size) throws IOException {
        if (out != null) {
            out.close();
        }
        PDPage page = new PDPage(size);
        document.addPage(page);
        out = new PDPageContentStream(document, page);
        height = size.getHeight();
        return this;
    }

    TestPdf text(float x, float y, String text) throws IOException {
        return text(x, y, REGULAR, 10, text);
    }

    TestPdf text(float x, float y, PDFont font, float size, String text) throws IOException {
        out.beginText();
        out.setFont(font, size);
        out.newLineAtOffset(x, height - y);
        out.showText(text);
        out.endText();
        return this;
    }

    TestPdf rightText(float right, float y, String text) throws IOException {
        return text(right - REGULAR.getStringWidth(text) / 100, y, text);
    }

    TestPdf line(float x1, float y1, float x2, float y2) throws IOException {
        out.moveTo(x1, height - y1);
        out.lineTo(x2, height - y2);
        out.stroke();
        return this;
    }

    TestPdf fill(float x, float y, float width, float h, float r, float g, float b) throws IOException {
        out.setNonStrokingColor(r, g, b);
        out.addRect(x, height - y - h, width, h);
        out.fill();
        out.setNonStrokingColor(0f, 0f, 0f);
        return this;
    }

    PageContent extract() throws IOException {
        out.close();
        return new PageExtractor(document).extract(0);
    }

    byte[] bytes() throws IOException {
        out.close();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        document.save(bytes);
        return bytes.toByteArray();
    }

    @Override
    public void close() throws IOException {
        document.close();
    }
}
