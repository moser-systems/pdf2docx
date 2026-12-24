package com.mosersystems.pdf2docx;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;

/** Converts PDF documents to editable DOCX files that stay close to the original layout and fonts. */
public final class Pdf2Docx {

    private Pdf2Docx() {
    }

    /**
     * Converts a PDF file. An existing target file is only replaced if the conversion succeeds.
     *
     * @param pdf  the PDF file to read
     * @param docx the DOCX file to write
     * @throws IOException if the PDF is damaged or protected by a password, or if reading or writing fails
     */
    public static void convert(Path pdf, Path docx) throws IOException {
        Files.write(docx, convert(Files.readAllBytes(pdf)));
    }

    /**
     * Converts a PDF document. Neither stream is closed, and nothing is written unless the conversion succeeds.
     *
     * @param pdf  the PDF to read
     * @param docx receives the DOCX
     * @throws IOException if the PDF is damaged or protected by a password, or if reading or writing fails
     */
    public static void convert(InputStream pdf, OutputStream docx) throws IOException {
        docx.write(convert(pdf.readAllBytes()));
    }

    private static byte[] convert(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            PDAcroForm form = document.getDocumentCatalog().getAcroForm();
            if (form != null) {
                form.flatten(); // keeps the entered values as plain text
            }
            PageExtractor extractor = new PageExtractor(document);
            List<PageContent> pages = new ArrayList<>();
            for (int i = 0; i < document.getNumberOfPages(); i++) {
                pages.add(extractor.extract(i));
            }
            if (pages.isEmpty()) {
                throw new IOException("The PDF has no pages");
            }
            ByteArrayOutputStream docx = new ByteArrayOutputStream();
            DocxWriter.write(LayoutAnalyzer.analyze(pages), docx);
            return docx.toByteArray();
        }
    }
}
