package com.mosersystems.pdf2docx;

import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import com.mosersystems.pdf2docx.PageContent.Box;
import com.mosersystems.pdf2docx.PageContent.Fill;
import com.mosersystems.pdf2docx.PageContent.Glyph;
import com.mosersystems.pdf2docx.PageContent.Picture;
import com.mosersystems.pdf2docx.PageContent.Rule;
import com.mosersystems.pdf2docx.PageContent.Style;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColor;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColorN;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor;
import org.apache.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDSimpleFont;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.color.PDPattern;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.PDGraphicsState;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

/** Reads the positioned text, lines, fills and images of PDF pages. */
final class PageExtractor {

    private static final float ARTWORK_DPI = 300;
    /** Upper bound for the longer side of a rendered page, so that poster sizes do not exhaust the heap. */
    private static final float MAX_ARTWORK_PIXELS = 5000;
    /** Larger images are scaled down while decoding; an A4 scan with 600 dpi still fits. */
    private static final double MAX_IMAGE_PIXELS = 40_000_000;
    private static final float MAX_RULE_THICKNESS = 3;
    private static final float MIN_RULE_LENGTH = 8;
    /** Shapes closer than this belong to the same drawing. */
    private static final float ARTWORK_GAP = 6;

    private final PDDocument document;
    private final PDFRenderer renderer;
    private final Map<PDFont, FontMapper> fonts = new IdentityHashMap<>();
    /** Encoded images of the document, because the same one is often drawn on every page. */
    private final Map<COSBase, byte[]> images = new IdentityHashMap<>();
    private int renderedPage = -1;
    private BufferedImage rendered;

    PageExtractor(PDDocument document) {
        this.document = document;
        this.renderer = new PDFRenderer(document) {
            @Override
            protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
                return new ArtworkDrawer(parameters);
            }
        };
        renderer.setSubsamplingAllowed(true);
    }

    PageContent extract(int index) throws IOException {
        PDPage page = document.getPage(index);
        PDRectangle crop = page.getCropBox();
        boolean landscape = page.getRotation() % 180 != 0;
        float width = landscape ? crop.getHeight() : crop.getWidth();
        float height = landscape ? crop.getWidth() : crop.getHeight();

        TextReader text = new TextReader(page);
        text.setStartPage(index + 1);
        text.setEndPage(index + 1);
        text.writeText(document, Writer.nullWriter());

        PageContent.Artwork artwork = region -> render(index, region, width, height);
        GraphicsReader graphics = new GraphicsReader(page, width, height, images);
        graphics.processPage(page);
        List<Picture> pictures = new ArrayList<>();
        List<Box> drawings = cluster(graphics.drawings, ARTWORK_GAP);
        for (Box drawing : drawings) {
            Box region = drawing.grow(1).intersection(new Box(0, 0, width, height));
            pictures.add(new Picture(region, artwork.png(region)));
        }
        graphics.pictures.stream().filter(p -> drawings.stream().noneMatch(d -> d.grow(1).contains(p.box()))).forEach(pictures::add);
        graphics.rules.removeIf(r -> drawings.stream().anyMatch(d -> d.grow(1).contains(r.box())));
        graphics.fills.removeIf(f -> drawings.stream().anyMatch(d -> d.grow(1).contains(f.box())));
        return new PageContent(width, height, text.glyphs, graphics.rules, graphics.fills, pictures, artwork);
    }

    /** Merges boxes that are closer to each other than {@code gap}. */
    static List<Box> cluster(List<Box> boxes, float gap) {
        List<Box> clusters = new ArrayList<>();
        for (Box box : boxes) {
            Box merged = box;
            for (int i = 0; i < clusters.size(); i++) {
                if (clusters.get(i).grow(gap).intersects(merged)) {
                    merged = merged.union(clusters.remove(i));
                    i = -1; // the grown box may now touch clusters that were checked before
                }
            }
            clusters.add(merged);
        }
        return clusters;
    }

    private byte[] render(int index, Box region, float width, float height) throws IOException {
        float scale = Math.min(ARTWORK_DPI / 72, MAX_ARTWORK_PIXELS / Math.max(width, height));
        if (renderedPage != index) {
            rendered = renderer.renderImage(index, scale, ImageType.ARGB);
            renderedPage = index;
        }
        int x = Math.clamp((int) (region.left() * scale), 0, rendered.getWidth() - 1);
        int y = Math.clamp((int) (region.top() * scale), 0, rendered.getHeight() - 1);
        int w = Math.clamp((int) Math.ceil(region.width() * scale), 1, rendered.getWidth() - x);
        int h = Math.clamp((int) Math.ceil(region.height() * scale), 1, rendered.getHeight() - y);
        return png(rendered.getSubimage(x, y, w, h));
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /** True for text that becomes editable; everything else (rotated, no Unicode mapping) is kept as artwork. */
    private static boolean isEditable(Matrix textRenderingMatrix, PDFont font, int code, int pageRotation) {
        double angle = Math.toDegrees(Math.atan2(textRenderingMatrix.getShearY(), textRenderingMatrix.getScaleX()));
        double deviation = Math.abs(((angle - pageRotation) % 360 + 540) % 360 - 180);
        return deviation < 2 && (font instanceof PDSimpleFont || font.toUnicode(code) != null);
    }

    private static boolean isVisible(PDGraphicsState state) {
        RenderingMode mode = state.getTextState().getRenderingMode();
        return mode != RenderingMode.NEITHER && mode != RenderingMode.NEITHER_CLIP;
    }

    /** Returns RRGGBB, blended with white if the color is translucent, or null for patterns. */
    private static String hex(PDColor color, double alpha) throws IOException {
        if (color.getColorSpace() instanceof PDPattern) {
            return null;
        }
        int rgb = color.toRGB();
        int result = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            result |= (int) Math.round(255 - alpha * (255 - (rgb >> shift & 0xFF))) << shift;
        }
        return String.format("%06X", result);
    }

    /** Draws a page without the text that is converted to editable text. */
    private static final class ArtworkDrawer extends PageDrawer {

        ArtworkDrawer(PageDrawerParameters parameters) throws IOException {
            super(parameters);
        }

        @Override
        protected void showGlyph(Matrix matrix, PDFont font, int code, Vector displacement) throws IOException {
            if (!isEditable(matrix, font, code, getPage().getRotation())) {
                super.showGlyph(matrix, font, code, displacement);
            }
        }
    }

    private final class TextReader extends PDFTextStripper {

        private final List<Glyph> glyphs = new ArrayList<>();
        private final PDPage page;

        TextReader(PDPage page) {
            this.page = page;
            addOperator(new SetNonStrokingColorSpace(this));
            addOperator(new SetNonStrokingColor(this));
            addOperator(new SetNonStrokingColorN(this));
            addOperator(new SetNonStrokingDeviceGrayColor(this));
            addOperator(new SetNonStrokingDeviceRGBColor(this));
            addOperator(new SetNonStrokingDeviceCMYKColor(this));
        }

        @Override
        protected void processTextPosition(TextPosition t) {
            PDGraphicsState state = getGraphicsState();
            if (!isVisible(state) || !isEditable(t.getTextMatrix(), t.getFont(), t.getCharacterCodes()[0], page.getRotation())) {
                return;
            }
            String color;
            try {
                color = hex(state.getNonStrokingColor(), 1);
            } catch (IOException e) {
                color = null; // unreadable color space: the text matters more than its color
            }
            FontMapper font = fonts.computeIfAbsent(t.getFont(), FontMapper::map);
            float size = Math.round(t.getYScale() * 2) / 2f;
            Style style = new Style(font.family(), Math.max(size, 1), font.bold(), font.italic(),
                    color == null ? "000000" : color, false, false);
            glyphs.add(new Glyph(t.getUnicode(), t.getXDirAdj(), t.getYDirAdj(), t.getWidthDirAdj(), spaceWidth(t, size), style));
        }
    }

    /** PDFBox reports the average character width if a subset font contains no blank; typical values are closer. */
    private static float spaceWidth(TextPosition t, float size) {
        boolean fixedPitch = t.getFont().getFontDescriptor() != null && t.getFont().getFontDescriptor().isFixedPitch();
        float space = t.getWidthOfSpace();
        return fixedPitch ? 0.6f * size : space > 0 && space <= 0.35f * size ? space : 0.27f * size;
    }

    private static final class GraphicsReader extends PDFGraphicsStreamEngine {

        private final List<Rule> rules = new ArrayList<>();
        private final List<Fill> fills = new ArrayList<>();
        private final List<Picture> pictures = new ArrayList<>();
        /** Areas that can only be kept as an image: curves, gradients, rotated text and the like. */
        private final List<Box> drawings = new ArrayList<>();

        private final Map<COSBase, byte[]> images;
        private final Box pageBox;
        private final AffineTransform toPage;
        private final GeneralPath path = new GeneralPath();
        private int clipRule = -1;

        GraphicsReader(PDPage page, float width, float height, Map<COSBase, byte[]> images) {
            super(page);
            this.images = images;
            pageBox = new Box(0, 0, width, height);
            PDRectangle crop = page.getCropBox();
            toPage = switch (page.getRotation()) {
                case 90 -> new AffineTransform(0, 1, 1, 0, -crop.getLowerLeftY(), -crop.getLowerLeftX());
                case 180 -> new AffineTransform(-1, 0, 0, 1, crop.getUpperRightX(), -crop.getLowerLeftY());
                case 270 -> new AffineTransform(0, -1, -1, 0, crop.getUpperRightY(), crop.getUpperRightX());
                default -> new AffineTransform(1, 0, 0, -1, -crop.getLowerLeftX(), crop.getUpperRightY());
            };
        }

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            path.moveTo(p0.getX(), p0.getY());
            path.lineTo(p1.getX(), p1.getY());
            path.lineTo(p2.getX(), p2.getY());
            path.lineTo(p3.getX(), p3.getY());
            path.closePath();
        }

        @Override
        public void moveTo(float x, float y) {
            path.moveTo(x, y);
        }

        @Override
        public void lineTo(float x, float y) {
            if (path.getCurrentPoint() == null) {
                path.moveTo(x, y);
            }
            path.lineTo(x, y);
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
            if (path.getCurrentPoint() == null) {
                path.moveTo(x3, y3);
            }
            path.curveTo(x1, y1, x2, y2, x3, y3);
        }

        @Override
        public Point2D getCurrentPoint() {
            return path.getCurrentPoint();
        }

        @Override
        public void closePath() {
            if (path.getCurrentPoint() != null) {
                path.closePath();
            }
        }

        @Override
        public void clip(int windingRule) {
            clipRule = windingRule;
        }

        @Override
        public void endPath() {
            if (clipRule != -1) {
                path.setWindingRule(clipRule);
                getGraphicsState().intersectClippingPath(path);
                clipRule = -1;
            }
            path.reset();
        }

        @Override
        public void strokePath() throws IOException {
            stroke();
            endPath();
        }

        @Override
        public void fillPath(int windingRule) throws IOException {
            fill();
            endPath();
        }

        @Override
        public void fillAndStrokePath(int windingRule) throws IOException {
            fill();
            stroke();
            endPath();
        }

        @Override
        public void shadingFill(COSName shadingName) {
            addDrawing(clipBox());
        }

        private Box clipBox() {
            Rectangle2D clip = getGraphicsState().getCurrentClippingPath().getBounds2D();
            return Box.of(toPage.createTransformedShape(clip).getBounds2D()).intersection(pageBox);
        }

        private void addDrawing(Box box) {
            Box visible = box.intersection(clipBox());
            if (visible.width() >= 0 && visible.height() >= 0 && visible.width() + visible.height() > 0.5f) {
                drawings.add(visible);
            }
        }

        private void addRule(Box box, float thickness, String color) {
            Box visible = box.intersection(clipBox().grow(thickness));
            if (visible.width() >= 0 && visible.height() >= 0) {
                rules.add(new Rule(visible, thickness, color));
            }
        }

        private void fill() throws IOException {
            String color = hex(getGraphicsState().getNonStrokingColor(), getGraphicsState().getNonStrokeAlphaConstant());
            for (Subpath s : subpaths()) {
                Box box = s.box();
                if (color == null || s.curved) {
                    addDrawing(box);
                } else if (Math.min(box.width(), box.height()) <= MAX_RULE_THICKNESS
                        && Math.max(box.width(), box.height()) >= MIN_RULE_LENGTH) {
                    boolean horizontal = box.width() >= box.height();
                    addRule(horizontal ? new Box(box.left(), box.centerY(), box.right(), box.centerY())
                            : new Box(box.centerX(), box.top(), box.centerX(), box.bottom()),
                            Math.min(box.width(), box.height()), color);
                } else if (!s.isRectangle() || Math.max(box.width(), box.height()) < MIN_RULE_LENGTH) {
                    addDrawing(box);
                } else {
                    Box visible = box.intersection(clipBox());
                    boolean paper = color.equals("FFFFFF") && visible.grow(1).contains(pageBox);
                    if (visible.width() > 0 && visible.height() > 0 && !paper) {
                        fills.add(new Fill(visible, color));
                    }
                }
            }
        }

        private void stroke() throws IOException {
            PDGraphicsState state = getGraphicsState();
            String color = hex(state.getStrokingColor(), state.getAlphaConstant());
            Matrix ctm = state.getCurrentTransformationMatrix();
            float thickness = (float) (state.getLineWidth() * Math.sqrt(Math.abs(ctm.createAffineTransform().getDeterminant())));
            for (Subpath s : subpaths()) {
                Box box = s.box();
                if (color == null || !s.isAxisAligned() || thickness > MAX_RULE_THICKNESS
                        || Math.max(box.width(), box.height()) < MIN_RULE_LENGTH) {
                    addDrawing(box.grow(thickness / 2));
                    continue;
                }
                for (int i = 1; i < s.points.size(); i++) {
                    Point2D a = s.points.get(i - 1);
                    Point2D b = s.points.get(i);
                    if (a.distance(b) > 0.1) {
                        Rectangle2D line = new Rectangle2D.Double(a.getX(), a.getY(), 0, 0);
                        line.add(b);
                        addRule(Box.of(line), thickness, color);
                    }
                }
            }
        }

        private record Subpath(List<Point2D> points, boolean curved) {

            Box box() {
                Rectangle2D bounds = new Rectangle2D.Double(points.getFirst().getX(), points.getFirst().getY(), 0, 0);
                points.forEach(bounds::add);
                return Box.of(bounds);
            }

            boolean isAxisAligned() {
                for (int i = 1; i < points.size(); i++) {
                    Point2D a = points.get(i - 1);
                    Point2D b = points.get(i);
                    if (Math.abs(a.getX() - b.getX()) > 0.3 && Math.abs(a.getY() - b.getY()) > 0.3) {
                        return false;
                    }
                }
                return !curved;
            }

            boolean isRectangle() {
                Box box = box();
                return isAxisAligned() && points.size() <= 6 && points.stream().allMatch(p ->
                        (Math.abs(p.getX() - box.left()) < 0.5 || Math.abs(p.getX() - box.right()) < 0.5)
                                && (Math.abs(p.getY() - box.top()) < 0.5 || Math.abs(p.getY() - box.bottom()) < 0.5));
            }
        }

        private List<Subpath> subpaths() {
            List<Subpath> result = new ArrayList<>();
            List<Point2D> points = new ArrayList<>();
            boolean curved = false;
            float[] c = new float[6];
            for (PathIterator it = path.getPathIterator(toPage); !it.isDone(); it.next()) {
                switch (it.currentSegment(c)) {
                    case PathIterator.SEG_MOVETO -> {
                        if (points.size() > 1) {
                            result.add(new Subpath(points, curved));
                        }
                        points = new ArrayList<>(List.of(new Point2D.Float(c[0], c[1])));
                        curved = false;
                    }
                    case PathIterator.SEG_LINETO -> points.add(new Point2D.Float(c[0], c[1]));
                    case PathIterator.SEG_CLOSE -> points.add(points.getFirst());
                    default -> {
                        for (int i = 0; i < 6; i += 2) {
                            points.add(new Point2D.Float(c[i], c[i + 1]));
                        }
                        curved = true;
                    }
                }
            }
            if (points.size() > 1) {
                result.add(new Subpath(points, curved));
            }
            return result;
        }

        @Override
        protected void showGlyph(Matrix matrix, PDFont font, int code, Vector displacement) {
            if (isVisible(getGraphicsState()) && !isEditable(matrix, font, code, getPage().getRotation())) {
                AffineTransform at = matrix.createAffineTransform();
                at.preConcatenate(toPage);
                Rectangle2D glyph = new Rectangle2D.Float(0, -0.25f, Math.max(displacement.getX(), 0.1f), 1.15f);
                addDrawing(Box.of(at.createTransformedShape(glyph).getBounds2D()));
            }
        }

        @Override
        public void drawImage(PDImage image) throws IOException {
            AffineTransform at = getGraphicsState().getCurrentTransformationMatrix().createAffineTransform();
            at.preConcatenate(toPage);
            Box box = Box.of(at.createTransformedShape(new Rectangle2D.Float(0, 0, 1, 1)).getBounds2D());
            boolean upright = at.getScaleX() > 0 && at.getScaleY() < 0
                    && Math.abs(at.getShearX()) + Math.abs(at.getShearY()) < 0.01 * box.width();
            if (upright && !image.isStencil() && clipBox().grow(1).contains(box)) {
                byte[] data = images.get(image.getCOSObject());
                if (data == null) {
                    data = encode(image);
                    images.put(image.getCOSObject(), data);
                }
                pictures.add(new Picture(box, data));
            } else {
                addDrawing(box);
            }
        }

        private static byte[] encode(PDImage image) throws IOException {
            if (image instanceof PDImageXObject x && "jpg".equals(x.getSuffix()) && x.getColorSpace().getNumberOfComponents() != 4
                    && x.getSoftMask() == null && x.getMask() == null && x.getColorKeyMask() == null && x.getDecode() == null) {
                try (InputStream in = x.createInputStream(List.of(COSName.DCT_DECODE.getName()))) {
                    return in.readAllBytes(); // the original JPEG, neither bigger nor recompressed
                }
            }
            double width = image.getWidth();
            double height = image.getHeight();
            if (image instanceof PDImageXObject x) {
                for (PDImageXObject mask : new PDImageXObject[] {x.getSoftMask(), x.getMask()}) {
                    if (mask != null) { // the result is as wide as the wider and as high as the higher one
                        width = Math.max(width, mask.getWidth());
                        height = Math.max(height, mask.getHeight());
                    }
                }
            }
            return png(image.getImage(null, Math.max(1, (int) Math.ceil(Math.sqrt(width * height / MAX_IMAGE_PIXELS)))));
        }
    }
}
