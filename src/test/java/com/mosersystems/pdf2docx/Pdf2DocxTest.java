package com.mosersystems.pdf2docx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.UnderlinePatterns;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Pdf2DocxTest {

    private static final String LONG = "Dieser Satz ist lang genug, dass er die ganze Breite der Seite benötigt und danach umbricht";

    @TempDir
    Path directory;

    // ---- text ----

    @Test
    void joinsWrappedLinesAndKeepsShortLinesApart() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "Muster AG").text(72, 112, "Bahnhofstrasse 12").text(72, 124, "8000 Musterlingen");
            pdf.text(72, 200, LONG).text(72, 212, "und hier endet.");
            XWPFDocument docx = convert(pdf);

            assertEquals(List.of("Muster AG", "Bahnhofstrasse 12", "8000 Musterlingen", LONG + " und hier endet."), texts(docx));
        }
    }

    @Test
    void keepsCharacterFormatting() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "Normal");
            pdf.out.setNonStrokingColor(0f, 0f, 1f);
            pdf.text(110, 100, TestPdf.BOLD, 10, "fett");
            pdf.out.setNonStrokingColor(0f, 0f, 0f);
            pdf.text(72, 140, "unterstrichen").line(72, 141.5f, 72 + 58, 141.5f);
            pdf.text(72, 180, "m").text(81, 176, TestPdf.REGULAR, 6, "2");
            XWPFDocument docx = convert(pdf);

            XWPFRun bold = docx.getParagraphs().getFirst().getRuns().getLast();
            assertEquals("fett", bold.text());
            assertTrue(bold.isBold());
            assertEquals("0000FF", bold.getColor());
            assertEquals("Arial", bold.getFontFamily());
            assertEquals(10.0, bold.getFontSizeAsDouble());
            assertEquals(UnderlinePatterns.SINGLE, docx.getParagraphs().get(1).getRuns().getFirst().getUnderline());
            XWPFRun raised = docx.getParagraphs().get(2).getRuns().getLast();
            assertEquals("2", raised.text());
            assertEquals(8, raised.getTextPosition());
        }
    }

    @Test
    void detectsAlignment() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, LONG).rightText(pdfRight(LONG), 130, "rechts");
            float center = (72 + pdfRight(LONG)) / 2;
            pdf.text(center - TestPdf.REGULAR.getStringWidth("Mitte") / 200, 160, "Mitte");
            List<XWPFParagraph> paragraphs = convert(pdf).getParagraphs();

            assertEquals(ParagraphAlignment.LEFT, paragraphs.get(0).getAlignment());
            assertEquals(ParagraphAlignment.RIGHT, paragraphs.get(1).getAlignment());
            assertEquals(ParagraphAlignment.CENTER, paragraphs.get(2).getAlignment());
        }
    }

    @Test
    void replacesHyphenationButKeepsRealHyphens() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, LONG + " und Tren-").text(72, 112, "nung findet statt.");
            pdf.text(72, 200, LONG + " per Web-").text(72, 212, "Formular ist es auch.");
            List<XWPFParagraph> paragraphs = convert(pdf).getParagraphs();

            assertEquals(1, paragraphs.get(0).getCTP().getRArray(1).sizeOfSoftHyphenArray());
            assertTrue(paragraphs.get(0).getCTP().getRArray(0).getTArray(0).getStringValue().endsWith("Tren"));
            assertTrue(paragraphs.get(1).getText().endsWith("per Web-Formular ist es auch."));
        }
    }

    @Test
    void indentsListItems() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "1.").text(100, 100, LONG).text(100, 112, "und endet hier.").text(72, 124, "2.").text(100, 124, "Kurz");
            List<XWPFParagraph> paragraphs = convert(pdf).getParagraphs();

            assertEquals(2, paragraphs.size());
            assertEquals("1.\t" + LONG + " und endet hier.", paragraphs.getFirst().getText());
            assertEquals(560, paragraphs.getFirst().getIndentationHanging(), 2);
            assertEquals(560, paragraphs.getFirst().getIndentationLeft(), 2);
            assertEquals("2.\tKurz", paragraphs.getLast().getText());
        }
    }

    @Test
    void keepsGapAfterMarkerButNotInHeadings() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "1.").text(86, 100, "Kurz").text(72, 140, "1. Titel");

            assertEquals(List.of("1.\tKurz", "1. Titel"), texts(convert(pdf)));
        }
    }

    @Test
    void condensesLinesWithSqueezedBlanks() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.out.setWordSpacing(-1);
            pdf.text(72, 100, LONG).text(72, 112, LONG);
            pdf.out.setWordSpacing(0);
            pdf.text(72, 124, "und hier endet.");
            XWPFDocument docx = convert(pdf);

            assertEquals(List.of(LONG + " " + LONG + " und hier endet."), texts(docx));
            assertTrue(docx.getParagraphs().getFirst().getRuns().getFirst().getCharacterSpacing() < 0);
        }
    }

    @Test
    void usesTabStopForSingleLineWithGap() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, LONG).text(72, 140, "Datum:").text(200, 140, "24.12.2026");
            XWPFDocument docx = convert(pdf);

            assertEquals("Datum:\t24.12.2026", docx.getParagraphs().getLast().getText());
            assertTrue(docx.getTables().isEmpty());
        }
    }

    // ---- tables ----

    @Test
    void readsRuledTableWithMergedCellsAndShading() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.fill(100, 100, 300, 20, 0.8f, 0.8f, 0.8f);
            for (int y = 100; y <= 160; y += 20) {
                pdf.line(100, y, 400, y);
            }
            pdf.line(100, 100, 100, 160).line(400, 100, 400, 160);
            pdf.line(200, 120, 200, 160).line(300, 120, 300, 140);
            pdf.text(105, 114, "Titel").text(105, 134, "a").text(205, 134, "b").text(305, 134, "c").text(105, 154, "d").text(205, 154, "e");
            XWPFTable table = convert(pdf).getTables().getFirst();

            assertEquals(List.of(1, 3, 2), table.getRows().stream().map(r -> r.getTableCells().size()).toList());
            assertEquals("Titel", table.getRow(0).getCell(0).getText());
            assertEquals("CCCCCC", table.getRow(0).getCell(0).getColor());
            assertEquals(BigInteger.valueOf(3), table.getRow(0).getCell(0).getCTTc().getTcPr().getGridSpan().getVal());
            assertEquals("e", table.getRow(2).getCell(1).getText());
            assertEquals(BigInteger.TWO, table.getRow(2).getCell(1).getCTTc().getTcPr().getGridSpan().getVal());
            assertNotNull(table.getRow(1).getCell(0).getCTTc().getTcPr().getTcBorders().getRight());
        }
    }

    @Test
    void mergesRowsWithoutLineBetween() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.line(100, 100, 300, 100).line(200, 120, 300, 120).line(100, 140, 300, 140);
            pdf.line(100, 100, 100, 140).line(200, 100, 200, 140).line(300, 100, 300, 140);
            pdf.text(105, 114, "hoch").text(205, 114, "oben").text(205, 134, "unten");
            XWPFTable table = convert(pdf).getTables().getFirst();

            assertEquals("restart", table.getRow(0).getCell(0).getCTTc().getTcPr().getVMerge().getVal().toString());
            assertEquals("continue", table.getRow(1).getCell(0).getCTTc().getTcPr().getVMerge().getVal().toString());
            assertEquals("unten", table.getRow(1).getCell(1).getText());
        }
    }

    @Test
    void readsTableWithHorizontalLinesOnly() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "Artikel").rightText(300, 100, "Menge").rightText(400, 100, "Preis").line(72, 105, 400, 105);
            pdf.text(72, 120, "Tisch aus Holz,").rightText(300, 120, "2").rightText(400, 120, "150.00").text(72, 132, "geölt");
            pdf.text(72, 150, "Stuhl").rightText(300, 150, "12").rightText(400, 150, "80.00");
            pdf.text(72, 190, LONG);
            XWPFDocument docx = convert(pdf);
            XWPFTable table = docx.getTables().getFirst();

            assertEquals("150.00", table.getRow(1).getCell(2).getText());
            assertEquals(ParagraphAlignment.RIGHT, table.getRow(1).getCell(1).getParagraphs().getFirst().getAlignment());
            assertNotNull(table.getRow(0).getCell(0).getCTTc().getTcPr().getTcBorders().getBottom());
            assertEquals("80.00", table.getRows().getLast().getCell(2).getText());
            assertEquals(LONG, docx.getParagraphs().getLast().getText());
        }
    }

    @Test
    void separatesNarrowColumns() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            for (int y = 100; y <= 136; y += 12) {
                pdf.text(72, y, "Position").rightText(200, y, "140.00").rightText(200 + 8 + 38.9f, y, "1'750.00");
            }
            XWPFTable table = convert(pdf).getTables().getFirst();

            assertEquals(3, table.getRow(0).getTableCells().size());
            assertEquals("1'750.00", table.getRow(3).getCell(2).getText());
        }
    }

    @Test
    void placesTextNextToFramedBox() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "links eins").text(72, 112, "links zwei");
            pdf.line(300, 90, 450, 90).line(300, 130, 450, 130).line(300, 90, 300, 130).line(450, 90, 450, 130);
            pdf.text(310, 105, "im Kasten");
            XWPFTable outer = convert(pdf).getTables().getFirst();

            assertEquals(List.of("links eins", "links zwei"), outer.getRow(0).getCell(0).getParagraphs().stream().map(XWPFParagraph::getText).toList());
            assertEquals("im Kasten", outer.getRow(0).getCell(1).getTables().getFirst().getRow(0).getCell(0).getText());
        }
    }

    // ---- pages ----

    @Test
    void createsHeaderAndFooterWithPageFields() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            for (int page = 1; page <= 3; page++) {
                if (page > 1) {
                    pdf.page(PDRectangle.A4);
                }
                pdf.text(72, 40, "Vertrag 2026").line(72, 50, 500, 50).text(72, 100, "Inhalt " + "abc".charAt(page - 1));
                pdf.text(250, 810, "Seite " + page + "/3");
            }
            XWPFDocument docx = convert(pdf);

            assertEquals("Vertrag 2026", docx.getHeaderList().getFirst().getParagraphs().getFirst().getText());
            String footer = docx.getFooterList().getFirst()._getHdrFtr().xmlText();
            assertTrue(footer.contains(">PAGE<") && footer.contains(">NUMPAGES<"), footer);
            assertEquals(List.of("Inhalt a", "Inhalt b", "Inhalt c"), texts(docx));
            assertEquals(List.of(false, true, true), docx.getParagraphs().stream().map(Pdf2DocxTest::startsPage).toList());
            assertFalse(docx.getDocument().getBody().getSectPr().isSetTitlePg());
        }
    }

    @Test
    void leavesDifferentFirstPageInBody() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 60, "Briefkopf").text(72, 200, "Seite eins");
            for (int page = 2; page <= 3; page++) {
                pdf.page(PDRectangle.A4).text(72, 40, "Folgeseite").text(72, 200, page == 2 ? "zwei" : "drei");
            }
            XWPFDocument docx = convert(pdf);

            assertTrue(docx.getDocument().getBody().getSectPr().isSetTitlePg());
            assertEquals("Folgeseite", docx.getHeaderList().getFirst().getText().strip());
            assertEquals(List.of("Briefkopf", "Seite eins", "zwei", "drei"), texts(docx));
        }
    }

    @Test
    void startsSectionWhenPageSizeChanges() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "hoch").page(new PDRectangle(842, 595)).text(72, 100, "quer");
            XWPFDocument docx = convert(pdf);

            assertEquals(List.of("hoch", "quer"), texts(docx));
            assertEquals(16840, ((BigInteger) docx.getDocument().getBody().getSectPr().getPgSz().getW()).intValue());
            assertEquals(1, docx.getParagraphs().stream().filter(p -> p.getCTP().isSetPPr() && p.getCTP().getPPr().isSetSectPr()).count());
        }
    }

    @Test
    void keepsPicturesAndEmptyPages() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.out.drawImage(LosslessFactory.createFromImage(pdf.document, new BufferedImage(30, 40, BufferedImage.TYPE_INT_RGB)), 0, 0, 595, 842);
            pdf.page(PDRectangle.A4).page(PDRectangle.A4).text(72, 100, "Ende");
            XWPFDocument docx = convert(pdf);

            assertEquals(1, docx.getAllPictures().size());
            assertTrue(docx.getDocument().xmlText().contains("wp:anchor"));
            assertEquals(2, docx.getParagraphs().stream().filter(Pdf2DocxTest::startsPage).count());
        }
    }

    @Test
    void keepsColoredBandBehindText() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.fill(50, 80, 400, 40, 0, 0, 0.5f).text(72, 105, "auf Farbe");
            XWPFDocument docx = convert(pdf);

            assertEquals(1, docx.getAllPictures().size());
            assertTrue(docx.getDocument().xmlText().contains("behindDoc=\"1\""));
            assertEquals("auf Farbe", texts(docx).getFirst());
        }
    }

    @Test
    void keepsFormValuesAsText() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            PDAcroForm form = new PDAcroForm(pdf.document);
            pdf.document.getDocumentCatalog().setAcroForm(form);
            PDResources resources = new PDResources();
            resources.put(COSName.HELV, TestPdf.REGULAR);
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 10 Tf 0 g");
            PDTextField field = new PDTextField(form);
            field.setPartialName("name");
            field.setDefaultAppearance("/Helv 10 Tf 0 g");
            field.getWidgets().getFirst().setRectangle(new PDRectangle(72, 700, 200, 20));
            field.getWidgets().getFirst().setPage(pdf.document.getPage(0));
            pdf.document.getPage(0).getAnnotations().add(field.getWidgets().getFirst());
            form.getFields().add(field);
            field.setValue("Eingabe");

            assertEquals(List.of("Eingabe"), texts(convert(pdf)));
        }
    }

    // ---- errors ----

    @Test
    void doesNotTouchTargetIfConversionFails() throws IOException {
        Path pdf = Files.writeString(directory.resolve("broken.pdf"), "no pdf");
        Path docx = Files.writeString(directory.resolve("existing.docx"), "old");

        assertThrows(IOException.class, () -> Pdf2Docx.convert(pdf, docx));
        assertEquals("old", Files.readString(docx));
    }

    @Test
    void reportsPasswordProtection() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.text(72, 100, "geheim");
            pdf.document.protect(new StandardProtectionPolicy("owner", "user", new AccessPermission()));
            byte[] bytes = pdf.bytes();

            assertThrows(InvalidPasswordException.class, () -> Pdf2Docx.convert(new ByteArrayInputStream(bytes), new ByteArrayOutputStream()));
        }
    }

    @Test
    void convertsFiles() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            byte[] bytes = pdf.text(72, 100, "Datei").bytes();
            Path source = Files.write(directory.resolve("a.pdf"), bytes);
            Path target = directory.resolve("a.docx");
            Pdf2Docx.convert(source, target);

            try (XWPFDocument docx = new XWPFDocument(Files.newInputStream(target))) {
                assertEquals(List.of("Datei"), texts(docx));
            }
            assertArrayEquals(bytes, Files.readAllBytes(source));
        }
    }

    private static float pdfRight(String text) throws IOException {
        return 72 + TestPdf.REGULAR.getStringWidth(text) / 100;
    }

    private static XWPFDocument convert(TestPdf pdf) throws IOException {
        ByteArrayOutputStream docx = new ByteArrayOutputStream();
        Pdf2Docx.convert(new ByteArrayInputStream(pdf.bytes()), docx);
        return new XWPFDocument(new ByteArrayInputStream(docx.toByteArray()));
    }

    /** XWPFParagraph.isPageBreak() does not recognize the element without a value. */
    private static boolean startsPage(XWPFParagraph paragraph) {
        return paragraph.getCTP().isSetPPr() && paragraph.getCTP().getPPr().isSetPageBreakBefore();
    }

    private static List<String> texts(XWPFDocument docx) {
        return docx.getParagraphs().stream().map(XWPFParagraph::getText).filter(t -> !t.isBlank()).toList();
    }
}
