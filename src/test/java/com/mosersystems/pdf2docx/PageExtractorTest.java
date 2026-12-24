package com.mosersystems.pdf2docx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;

import com.mosersystems.pdf2docx.PageContent.Box;
import com.mosersystems.pdf2docx.PageContent.Glyph;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;

class PageExtractorTest {

    @Test
    void readsPositionStyleAndColor() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.out.setNonStrokingColor(1f, 0f, 0f);
            pdf.text(72, 100, TestPdf.BOLD, 14, "A");
            Glyph glyph = pdf.extract().glyphs().getFirst();

            assertEquals(72, glyph.x(), 0.1);
            assertEquals(100, glyph.y(), 0.1);
            assertEquals(new PageContent.Style("Arial", 14, true, false, "FF0000", false, false), glyph.style());
        }
    }

    @Test
    void ignoresInvisibleTextButKeepsRotatedTextAsPicture() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.out.beginText();
            pdf.out.setFont(TestPdf.REGULAR, 10);
            pdf.out.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 100, 400));
            pdf.out.showText("rotated");
            pdf.out.endText();
            pdf.out.setRenderingMode(RenderingMode.NEITHER);
            pdf.text(72, 100, "ocr");
            PageContent page = pdf.extract();

            assertEquals("", text(page));
            assertEquals(1, page.pictures().size());
            Box box = page.pictures().getFirst().box();
            assertTrue(box.height() > 25 && box.width() < 20, box.toString());
            assertTrue(hasInk(page.pictures().getFirst().data()));
        }
    }

    @Test
    void normalizesPageRotationAndCropBox() throws IOException {
        for (int rotation : new int[] {0, 90, 180, 270}) {
            try (TestPdf pdf = new TestPdf()) {
                var page = pdf.document.getPage(0);
                page.setCropBox(new PDRectangle(50, 40, 400, 600));
                page.setRotation(rotation);
                // 30 pt right of and 60 pt below the visible top left corner, upright for the reader
                float[] at = switch (rotation) {
                    case 90 -> new float[] {50 + 60, 40 + 30};
                    case 180 -> new float[] {450 - 30, 40 + 60};
                    case 270 -> new float[] {450 - 60, 640 - 30};
                    default -> new float[] {50 + 30, 640 - 60};
                };
                pdf.out.transform(Matrix.getRotateInstance(Math.toRadians(rotation), at[0], at[1]));
                pdf.out.beginText();
                pdf.out.setFont(TestPdf.REGULAR, 10);
                pdf.out.showText("X");
                pdf.out.endText();
                pdf.out.moveTo(0, 0);
                pdf.out.lineTo(100, 0);
                pdf.out.stroke();
                PageContent content = pdf.extract();

                String message = "rotation " + rotation;
                assertEquals(rotation % 180 == 0 ? 400 : 600, content.width(), 0.1, message);
                assertEquals(30, content.glyphs().getFirst().x(), 0.1, message);
                assertEquals(60, content.glyphs().getFirst().y(), 0.1, message);
                Box rule = content.rules().getFirst().box();
                assertEquals(30, rule.left(), 0.1, message);
                assertEquals(130, rule.right(), 0.1, message);
                assertEquals(60, rule.top(), 0.1, message);
            }
        }
    }

    @Test
    void separatesRulesFillsAndDrawings() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            pdf.line(50, 100, 300, 100);
            pdf.fill(50, 200, 200, 0.5f, 0, 0, 0);          // a line painted as a thin rectangle
            pdf.fill(50, 300, 200, 40, 0.8f, 0.9f, 1);
            pdf.fill(0, 0, 595.3f, 841.9f, 1, 1, 1);          // white paper
            pdf.out.moveTo(400, 500);
            pdf.out.curveTo(420, 520, 440, 520, 460, 500);
            pdf.out.fill();
            pdf.text(420, 338, "logo text");
            PageContent page = pdf.extract();

            assertEquals(2, page.rules().size());
            assertEquals(1, page.fills().size());
            assertEquals("CCE6FF", page.fills().getFirst().color());
            assertEquals(1, page.pictures().size());
            assertTrue(hasInk(page.pictures().getFirst().data()));
            assertEquals("logotext", text(page));
        }
    }

    @Test
    void keepsJpegBytesAndConvertsOtherImages() throws IOException {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB), "jpg", jpeg);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_ARGB), "png", png);
        try (TestPdf pdf = new TestPdf()) {
            pdf.out.drawImage(PDImageXObject.createFromByteArray(pdf.document, jpeg.toByteArray(), "a"), 100, 600, 40, 20);
            pdf.out.drawImage(PDImageXObject.createFromByteArray(pdf.document, png.toByteArray(), "b"), 200, 600, 40, 20);
            PageContent page = pdf.extract();

            assertEquals(2, page.pictures().size());
            assertArrayEquals(jpeg.toByteArray(), page.pictures().getFirst().data());
            assertTrue(page.pictures().getFirst().jpeg());
            assertEquals(20, ImageIO.read(new ByteArrayInputStream(page.pictures().getLast().data())).getWidth());
        }
    }

    @Test
    void shrinksHugeImagesAndEncodesRepeatedOnesOnce() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            PDImageXObject image = new PDImageXObject(pdf.document, new ByteArrayInputStream(new byte[1000 * 8000]), null,
                    8000, 8000, 1, PDDeviceGray.INSTANCE);
            pdf.out.drawImage(image, 100, 600, 40, 40);
            pdf.out.drawImage(image, 200, 600, 40, 40);
            PageContent page = pdf.extract();

            assertEquals(2, page.pictures().size());
            assertTrue(page.pictures().getFirst().data() == page.pictures().getLast().data(), "encoded twice");
            assertEquals(4000, ImageIO.read(new ByteArrayInputStream(page.pictures().getFirst().data())).getWidth());
        }
    }

    @Test
    void shrinksImagesThatOnlyGetHugeTogetherWithTheirMask() throws IOException {
        try (TestPdf pdf = new TestPdf()) {
            PDImageXObject wide = new PDImageXObject(pdf.document, new ByteArrayInputStream(new byte[1000 * 8]), null,
                    8000, 8, 1, PDDeviceGray.INSTANCE);
            PDImageXObject tall = new PDImageXObject(pdf.document, new ByteArrayInputStream(new byte[8000]), null,
                    8, 8000, 1, PDDeviceGray.INSTANCE);
            wide.getCOSObject().setItem(COSName.SMASK, tall);
            pdf.out.drawImage(wide, 100, 600, 40, 40);

            BufferedImage image = ImageIO.read(new ByteArrayInputStream(pdf.extract().pictures().getFirst().data()));
            assertEquals(4000, image.getWidth());
            assertEquals(4000, image.getHeight());
        }
    }

    private static String text(PageContent page) {
        return page.glyphs().stream().filter(g -> !g.blank()).map(Glyph::text).collect(Collectors.joining());
    }

    private static boolean hasInk(byte[] png) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (image.getRGB(x, y) >>> 24 > 128) {
                    return true;
                }
            }
        }
        return false;
    }
}
