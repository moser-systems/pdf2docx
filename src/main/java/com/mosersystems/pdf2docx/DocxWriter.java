package com.mosersystems.pdf2docx;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.mosersystems.pdf2docx.Layout.Align;
import com.mosersystems.pdf2docx.Layout.Block;
import com.mosersystems.pdf2docx.Layout.Cell;
import com.mosersystems.pdf2docx.Layout.Flow;
import com.mosersystems.pdf2docx.Layout.Inline;
import com.mosersystems.pdf2docx.Layout.Line;
import com.mosersystems.pdf2docx.Layout.Paragraph;
import com.mosersystems.pdf2docx.Layout.Section;
import com.mosersystems.pdf2docx.Layout.SoftHyphen;
import com.mosersystems.pdf2docx.Layout.Tab;
import com.mosersystems.pdf2docx.Layout.TabStop;
import com.mosersystems.pdf2docx.Layout.Table;
import com.mosersystems.pdf2docx.Layout.Text;
import com.mosersystems.pdf2docx.PageContent.Box;
import com.mosersystems.pdf2docx.PageContent.Picture;
import com.mosersystems.pdf2docx.PageContent.Rule;
import com.mosersystems.pdf2docx.PageContent.Style;
import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.xwpf.model.XWPFHeaderFooterPolicy;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.XmlException;
import org.apache.xmlbeans.impl.xb.xmlschema.SpaceAttribute;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBody;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTDrawing;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFonts;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTHdrFtr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTInd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTP;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSettings;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTShd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSpacing;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTabStop;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTabs;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTbl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblCellMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTc;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcBorders;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STFldCharType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STHdrFtr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STHeightRule;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STJc;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STLineSpacingRule;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STPageOrientation;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STSectionMark;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STShd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTabJc;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STUnderline;

/** Writes a {@link Layout} as DOCX. Lengths are twips (1/20 pt) unless noted otherwise. */
final class DocxWriter {

    /** Height of the invisible paragraphs that carry pictures, page breaks and gaps. */
    private static final int SPACER = 20;
    /** Room at the end of a page that absorbs small differences between fonts, so that no extra page appears. */
    private static final int SLACK = 280;
    /** Text areas are half a point wider than measured, so that rounding does not wrap a full line. */
    private static final float WRAP_SLACK = 0.5f;
    private static final int EMU_PER_POINT = 12700;

    private final XWPFDocument document = new XWPFDocument();
    private int pictureId;

    static void write(Layout layout, OutputStream out) throws IOException {
        DocxWriter writer = new DocxWriter();
        try (writer.document) {
            writer.setCompatibilityMode();
            writer.writeSections(layout);
            writer.document.write(out);
        }
    }

    /**
     * Selects the layout rules of Word 2010. Since Word 2013 (mode 15) blanks in justified lines are squeezed to fit in
     * more words, which moves the line breaks away from those of the PDF.
     */
    private void setCompatibilityMode() {
        String w = CTSettings.type.getName().getNamespaceURI();
        // written as plain XML because poi-ooxml-lite does not contain the classes for these elements
        try (XmlCursor cursor = document.getSettings().getCTSettings().newCursor()) {
            cursor.toEndToken();
            cursor.beginElement("compat", w);
            cursor.beginElement("compatSetting", w);
            cursor.insertAttributeWithValue("name", w, "compatibilityMode");
            cursor.insertAttributeWithValue("uri", w, "http://schemas.microsoft.com/office/word");
            cursor.insertAttributeWithValue("val", w, "14");
        }
    }

    private interface PictureStore {
        String add(byte[] data, PictureType type) throws InvalidFormatException;
    }

    /** A place that takes paragraphs and tables between the page positions {@code left} and {@code right}. */
    private record Container(Supplier<CTP> paragraphs, Supplier<CTTbl> tables, PictureStore pictures, float left, float right) {
    }

    // ---- pages -------------------------------------------------------------------------------------------------------

    private void writeSections(Layout layout) throws IOException {
        CTBody body = document.getDocument().getBody();
        int headerEnd = layout.header() == null ? 0 : twips(bottom(layout.header()));
        for (int s = 0; s < layout.sections().size(); s++) {
            Section section = layout.sections().get(s);
            boolean lastSection = s == layout.sections().size() - 1;
            Container container = new Container(body::addNewP, body::addNewTbl, document::addPictureData,
                    section.body().left(), section.body().right() + WRAP_SLACK);
            int top = twips(section.body().top());
            for (int p = 0; p < section.pages().size(); p++) {
                boolean hasHeader = headerEnd > top && !(s == 0 && p == 0 && layout.firstPageDiffers());
                Cursor cursor = new Cursor(hasHeader ? headerEnd : top, p > 0);
                writeFlow(container, section.pages().get(p), cursor);
                if (cursor.pageBreak) {
                    spacer(container, cursor); // an empty page
                }
            }
            CTSectPr properties = lastSection ? body.addNewSectPr() : body.addNewP().addNewPPr().addNewSectPr();
            if (!lastSection) {
                CTPPr last = body.getPArray(body.sizeOfPArray() - 1).getPPr();
                fixedLine(last.addNewSpacing(), 0, SPACER);
            }
            pageSetup(properties, section, layout);
        }
        writeHeaderAndFooter(layout, body);
    }

    private void pageSetup(CTSectPr properties, Section section, Layout layout) {
        properties.addNewType().setVal(STSectionMark.NEXT_PAGE);
        CTPageSz size = properties.addNewPgSz();
        size.setW(twips(section.width()));
        size.setH(twips(section.height()));
        if (section.width() > section.height()) {
            size.setOrient(STPageOrientation.LANDSCAPE);
        }
        int headerTop = layout.header() == null ? 0 : twips(top(layout.header()));
        int footerBottom = layout.footer() == null ? 0 : twips(section.height() - bottom(layout.footer()));
        CTPageMar margins = properties.addNewPgMar();
        margins.setTop(twips(section.body().top()));
        margins.setBottom(Math.max(0, twips(section.height() - section.body().bottom()) - SLACK));
        margins.setLeft(twips(section.body().left()));
        margins.setRight(Math.max(0, twips(section.width() - section.body().right() - WRAP_SLACK)));
        margins.setHeader(Math.max(0, headerTop));
        margins.setFooter(Math.max(0, footerBottom));
        margins.setGutter(0);
    }

    private void writeHeaderAndFooter(Layout layout, CTBody body) throws IOException {
        if (layout.header() == null && layout.footer() == null) {
            return;
        }
        Box area = layout.sections().getFirst().body();
        XWPFHeaderFooterPolicy policy = document.createHeaderFooterPolicy();
        if (layout.header() != null) {
            writePart(policy.createHeader(STHdrFtr.DEFAULT), layout.header(), area);
        }
        if (layout.footer() != null) {
            writePart(policy.createFooter(STHdrFtr.DEFAULT), layout.footer(), area);
        }
        if (layout.firstPageDiffers()) {
            body.getSectPr().addNewTitlePg();
        }
    }

    private void writePart(XWPFHeaderFooter part, Flow flow, Box area) throws IOException {
        CTHdrFtr xml = part._getHdrFtr();
        // POI has to know about the paragraphs, otherwise it appends an empty one
        Container container = new Container(() -> part.createParagraph().getCTP(), xml::addNewTbl, part::addPictureData, area.left(), area.right() + WRAP_SLACK);
        writeFlow(container, flow, new Cursor(twips(top(flow)), false));
    }

    private static float top(Flow flow) {
        return (float) flow.blocks().stream().mapToDouble(Block::top).min()
                .orElseGet(() -> flow.pictures().stream().mapToDouble(p -> p.box().top()).min().orElse(0));
    }

    private static float bottom(Flow flow) {
        return (float) flow.blocks().stream().mapToDouble(Block::bottom).max().orElse(0);
    }

    // ---- blocks ------------------------------------------------------------------------------------------------------

    /** The vertical position reached so far. Following it exactly keeps rounding errors from adding up. */
    private static final class Cursor {
        private int y;
        private boolean pageBreak;
        /** Without a paragraph in between, word processors merge consecutive tables. */
        private boolean afterTable;

        Cursor(int y, boolean pageBreak) {
            this.y = y;
            this.pageBreak = pageBreak;
        }
    }

    private void writeFlow(Container container, Flow flow, Cursor cursor) throws IOException {
        List<Picture> pictures = new ArrayList<>(flow.pictures().stream().sorted(Comparator.comparingDouble(p -> p.box().top())).toList());
        for (Block block : flow.blocks()) {
            List<Picture> due = pictures.stream().filter(p -> p.box().top() < block.bottom()).toList();
            writePictures(container, due, flow, cursor);
            pictures.removeAll(due);
            writeBlock(container, block, cursor);
        }
        writePictures(container, pictures, flow, cursor);
        if (flow.blocks().isEmpty() ? pictures.isEmpty() : flow.blocks().getLast() instanceof Table && pictures.isEmpty()) {
            spacer(container, cursor); // Word requires a paragraph at the end
        }
    }

    private void writeBlocks(Container container, List<Block> blocks, Cursor cursor) {
        for (Block block : blocks) {
            writeBlock(container, block, cursor);
        }
        if (blocks.isEmpty() || blocks.getLast() instanceof Table) {
            spacer(container, cursor);
        }
    }

    private void writeBlock(Container container, Block block, Cursor cursor) {
        switch (block) {
            case Paragraph p -> writeParagraph(container, p, cursor);
            case Table t -> writeTable(container, t, cursor);
            case Line l -> writeLine(container, l, cursor);
        }
    }

    private CTP spacer(Container container, Cursor cursor) {
        return spacer(container, cursor, cursor.y);
    }

    /** Adds an invisible paragraph that ends at {@code bottom}, or as close to it as possible. */
    private CTP spacer(Container container, Cursor cursor, int bottom) {
        CTP p = container.paragraphs.get();
        cursor.afterTable = false;
        CTPPr properties = p.addNewPPr();
        pageBreak(properties, cursor);
        int before = Math.max(0, bottom - SPACER - cursor.y);
        fixedLine(properties.addNewSpacing(), before, SPACER);
        CTRPr mark = p.addNewR().addNewRPr();
        mark.addNewSz().setVal(BigInteger.TWO);
        cursor.y += before + SPACER;
        return p;
    }

    private static void pageBreak(CTPPr properties, Cursor cursor) {
        if (cursor.pageBreak) {
            properties.addNewPageBreakBefore();
            cursor.pageBreak = false;
        }
    }

    private static void fixedLine(CTSpacing spacing, int before, int height) {
        spacing.setBefore(before);
        spacing.setAfter(0);
        spacing.setLine(height);
        spacing.setLineRule(STLineSpacingRule.EXACT);
    }

    private void writeLine(Container container, Line line, Cursor cursor) {
        Rule rule = line.rule();
        CTP p = spacer(container, cursor, twips(rule.box().top()));
        CTPPr properties = p.getPPr();
        CTBorder border = properties.addNewPBdr().addNewBottom();
        border(border, rule);
        CTInd indent = properties.addNewInd();
        indent.setLeft(twips(rule.box().left() - container.left));
        indent.setRight(twips(container.right - rule.box().right()));
    }

    private void writeParagraph(Container container, Paragraph paragraph, Cursor cursor) {
        int height = twips(paragraph.lineHeight());
        int baseline = twips(paragraph.firstBaseline());
        int before = baseline - Math.round(Paragraph.ASCENT * height) - cursor.y;
        if (before < 0 && paragraph.firstBaseline() == paragraph.lastBaseline()) {
            // little room above: a lower line keeps the baseline in place
            int lower = Math.round((baseline - cursor.y) / Paragraph.ASCENT);
            height = Math.max(lower, Math.round(0.9f * height));
        }
        before = Math.max(0, before);

        CTP p = container.paragraphs.get();
        cursor.afterTable = false;
        CTPPr properties = p.addNewPPr();
        pageBreak(properties, cursor);
        if (!paragraph.tabs().isEmpty()) {
            CTTabs tabs = properties.addNewTabs();
            for (TabStop stop : paragraph.tabs()) {
                CTTabStop tab = tabs.addNewTab();
                tab.setVal(stop.right() ? STTabJc.RIGHT : STTabJc.LEFT);
                tab.setPos(twips(stop.x() - container.left));
            }
        }
        fixedLine(properties.addNewSpacing(), before, height);
        CTInd indent = properties.addNewInd();
        int left = twips(paragraph.left() - container.left);
        int first = twips(paragraph.first() - container.left) - left;
        indent.setLeft(left);
        if (first > 0) {
            indent.setFirstLine(first);
        } else if (first < 0) {
            indent.setHanging(-first);
        }
        indent.setRight(twips(container.right - paragraph.right() - WRAP_SLACK));
        if (paragraph.align() != Align.LEFT) {
            properties.addNewJc().setVal(switch (paragraph.align()) {
                case RIGHT -> STJc.RIGHT;
                case CENTER -> STJc.CENTER;
                default -> STJc.BOTH;
            });
        }
        paragraph.content().forEach(i -> writeInline(p, i));
        int lines = Math.round((paragraph.lastBaseline() - paragraph.firstBaseline()) / paragraph.lineHeight()) + 1;
        cursor.y += before + lines * height;
    }

    private static void writeInline(CTP p, Inline inline) {
        switch (inline) {
            case Tab() -> p.addNewR().addNewTab();
            case SoftHyphen() -> p.addNewR().addNewSoftHyphen();
            case Text(String text, Style style, float raise, float spacing) -> {
                switch (text) {
                    case Layout.PAGE -> writeField(p, "PAGE", style);
                    case Layout.PAGES -> writeField(p, "NUMPAGES", style);
                    default -> writeText(p, text, style, raise, spacing);
                }
            }
        }
    }

    private static void writeText(CTP p, String text, Style style, float raise, float spacing) {
        // page number markers can be surrounded by text in the same style
        String[] parts = text.split("(?<=[" + Layout.PAGE + Layout.PAGES + "])|(?=[" + Layout.PAGE + Layout.PAGES + "])");
        if (parts.length > 1) {
            for (String part : parts) {
                writeInline(p, new Text(part, style, raise, spacing));
            }
            return;
        }
        CTR run = p.addNewR();
        CTRPr properties = run.addNewRPr();
        format(properties, style);
        if (spacing != 0) {
            properties.addNewSpacing().setVal(twips(spacing));
        }
        if (raise != 0) {
            properties.addNewPosition().setVal(BigInteger.valueOf(Math.round(raise * 2)));
        }
        var t = run.addNewT();
        t.setStringValue(text.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\uFFFE\uFFFF]", "")); // not allowed in XML
        t.setSpace(SpaceAttribute.Space.PRESERVE);
    }

    private static void writeField(CTP p, String instruction, Style style) {
        fieldPart(p, style).addNewFldChar().setFldCharType(STFldCharType.BEGIN);
        fieldPart(p, style).addNewInstrText().setStringValue(instruction);
        fieldPart(p, style).addNewFldChar().setFldCharType(STFldCharType.SEPARATE);
        fieldPart(p, style).addNewT().setStringValue("1"); // replaced by the word processor
        fieldPart(p, style).addNewFldChar().setFldCharType(STFldCharType.END);
    }

    private static CTR fieldPart(CTP p, Style style) {
        CTR run = p.addNewR();
        format(run.addNewRPr(), style);
        return run;
    }

    private static void format(CTRPr properties, Style style) {
        CTFonts fonts = properties.addNewRFonts();
        fonts.setAscii(style.font());
        fonts.setHAnsi(style.font());
        fonts.setCs(style.font());
        fonts.setEastAsia(style.font());
        if (style.bold()) {
            properties.addNewB();
        }
        if (style.italic()) {
            properties.addNewI();
        }
        if (style.strike()) {
            properties.addNewStrike();
        }
        properties.addNewColor().setVal(style.color());
        BigInteger halfPoints = BigInteger.valueOf(Math.round(style.size() * 2));
        properties.addNewSz().setVal(halfPoints);
        properties.addNewSzCs().setVal(halfPoints);
        if (style.underline()) {
            properties.addNewU().setVal(STUnderline.SINGLE);
        }
    }

    // ---- tables ------------------------------------------------------------------------------------------------------

    private void writeTable(Container container, Table table, Cursor cursor) {
        int top = twips(table.top());
        if (cursor.pageBreak || cursor.afterTable || top - cursor.y >= SPACER) {
            spacer(container, cursor, top);
        }
        float[] xs = table.xs();
        float[] ys = table.ys();
        CTTbl xml = container.tables.get();
        CTTblPr properties = xml.addNewTblPr();
        width(properties.addNewTblW(), twips(xs[xs.length - 1]) - twips(xs[0]));
        width(properties.addNewTblInd(), twips(xs[0] - container.left));
        properties.addNewTblLayout().setType(STTblLayoutType.FIXED);
        CTTblCellMar margins = properties.addNewTblCellMar();
        width(margins.addNewTop(), 0);
        width(margins.addNewLeft(), 0);
        width(margins.addNewBottom(), 0);
        width(margins.addNewRight(), 0);
        var grid = xml.addNewTblGrid();
        for (int c = 1; c < xs.length; c++) {
            grid.addNewGridCol().setW(BigInteger.valueOf(twips(xs[c]) - twips(xs[c - 1])));
        }
        for (int r = 0; r + 1 < ys.length; r++) {
            CTRow row = xml.addNewTr();
            var height = row.addNewTrPr().addNewTrHeight();
            int current = r;
            int borders = thickness(table.cells().stream().filter(c -> c.row() == current).map(Cell::topBorder))
                    + (r + 2 < ys.length ? 0 : thickness(table.cells().stream().map(Cell::bottomBorder)));
            height.setVal(BigInteger.valueOf(Math.max(1, twips(ys[r + 1]) - twips(ys[r]) - borders)));
            height.setHRule(STHeightRule.AT_LEAST);
            for (int c = 0; c + 1 < xs.length; ) {
                Cell cell = cellAt(table, r, c);
                writeCell(row.addNewTc(), table, cell, r, container.pictures);
                c = cell.column() + cell.columnSpan();
            }
        }
        cursor.y = twips(table.bottom());
        cursor.afterTable = true;
    }

    /** Borders add to the row height, so their thickness has to be subtracted from the distance between two lines. */
    private static int thickness(Stream<Rule> borders) {
        return twips((float) borders.filter(Objects::nonNull).mapToDouble(Rule::thickness).max().orElse(0));
    }

    private static Cell cellAt(Table table, int row, int column) {
        return table.cells().stream().filter(c -> c.row() <= row && row < c.row() + c.rowSpan()
                && c.column() <= column && column < c.column() + c.columnSpan()).findFirst().orElseThrow();
    }

    private void writeCell(CTTc tc, Table table, Cell cell, int row, PictureStore pictures) {
        float left = table.xs()[cell.column()];
        float right = table.xs()[cell.column() + cell.columnSpan()];
        CTTcPr properties = tc.addNewTcPr();
        width(properties.addNewTcW(), twips(right) - twips(left));
        if (cell.columnSpan() > 1) {
            properties.addNewGridSpan().setVal(BigInteger.valueOf(cell.columnSpan()));
        }
        if (cell.rowSpan() > 1) {
            properties.addNewVMerge().setVal(row == cell.row() ? STMerge.RESTART : STMerge.CONTINUE);
        }
        CTTcBorders borders = properties.addNewTcBorders();
        if (cell.topBorder() != null && row == cell.row()) {
            border(borders.addNewTop(), cell.topBorder());
        }
        if (cell.leftBorder() != null) {
            border(borders.addNewLeft(), cell.leftBorder());
        }
        if (cell.bottomBorder() != null && row == cell.row() + cell.rowSpan() - 1) {
            border(borders.addNewBottom(), cell.bottomBorder());
        }
        if (cell.rightBorder() != null) {
            border(borders.addNewRight(), cell.rightBorder());
        }
        if (cell.fill() != null) {
            CTShd shading = properties.addNewShd();
            shading.setVal(STShd.CLEAR);
            shading.setColor("auto");
            shading.setFill(cell.fill());
        }
        Container container = new Container(tc::addNewP, tc::addNewTbl, pictures, left, right);
        int top = twips(table.ys()[row]) + thickness(Stream.of(cell).map(Cell::topBorder));
        writeBlocks(container, row == cell.row() ? cell.blocks() : List.of(), new Cursor(top, false));
    }

    private static void width(CTTblWidth width, int twips) {
        width.setType(STTblWidth.DXA);
        width.setW(twips);
    }

    private static void border(CTBorder border, Rule rule) {
        border.setVal(STBorder.SINGLE);
        border.setSz(BigInteger.valueOf(Math.clamp(Math.round(rule.thickness() * 8), 2, 96))); // eighths of a point
        border.setSpace(BigInteger.ZERO);
        border.setColor(rule.color());
    }

    // ---- pictures ----------------------------------------------------------------------------------------------------

    /** Anchors pictures to an invisible paragraph, so that they move along with the text around them. */
    private void writePictures(Container container, List<Picture> pictures, Flow flow, Cursor cursor) throws IOException {
        if (pictures.isEmpty()) {
            return;
        }
        int anchor = cursor.y;
        CTP p = spacer(container, cursor);
        for (Picture picture : pictures) {
            boolean behind = flow.blocks().stream().anyMatch(b -> b instanceof Paragraph text
                    && text.top() < picture.box().bottom() && text.bottom() > picture.box().top()
                    && text.left() < picture.box().right() && text.right() > picture.box().left());
            try {
                String id = container.pictures.add(picture.data(), picture.jpeg() ? PictureType.JPEG : PictureType.PNG);
                CTDrawing drawing = CTDrawing.Factory.parse(anchorXml(picture.box(), id, ++pictureId, anchor, behind));
                p.addNewR().addNewDrawing().set(drawing);
            } catch (InvalidFormatException | XmlException e) {
                throw new IOException("Cannot embed picture", e);
            }
        }
    }

    private static String anchorXml(Box box, String relation, int id, int anchor, boolean behind) {
        return """
                <xml-fragment xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                    xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                    xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"
                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="%1$d" behindDoc="%2$d"
                    locked="0" layoutInCell="1" allowOverlap="1">
                <wp:simplePos x="0" y="0"/>
                <wp:positionH relativeFrom="page"><wp:posOffset>%3$d</wp:posOffset></wp:positionH>
                <wp:positionV relativeFrom="paragraph"><wp:posOffset>%4$d</wp:posOffset></wp:positionV>
                <wp:extent cx="%5$d" cy="%6$d"/><wp:effectExtent l="0" t="0" r="0" b="0"/><wp:wrapNone/>
                <wp:docPr id="%1$d" name="Picture %1$d"/><wp:cNvGraphicFramePr/>
                <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic>
                <pic:nvPicPr><pic:cNvPr id="%1$d" name="Picture %1$d"/><pic:cNvPicPr/></pic:nvPicPr>
                <pic:blipFill><a:blip r:embed="%7$s"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>
                <pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="%5$d" cy="%6$d"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>
                </pic:pic></a:graphicData></a:graphic></wp:anchor></xml-fragment>
                """.formatted(id, behind ? 1 : 0, emu(box.left()), emu(box.top() - anchor / 20f),
                Math.max(1, emu(box.width())), Math.max(1, emu(box.height())), relation);
    }

    private static int emu(float points) {
        return Math.round(points * EMU_PER_POINT);
    }

    private static int twips(float points) {
        return Math.round(points * 20);
    }
}
