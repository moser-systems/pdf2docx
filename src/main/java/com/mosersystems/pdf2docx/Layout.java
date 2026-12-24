package com.mosersystems.pdf2docx;

import java.util.List;

import com.mosersystems.pdf2docx.PageContent.Box;
import com.mosersystems.pdf2docx.PageContent.Picture;
import com.mosersystems.pdf2docx.PageContent.Rule;
import com.mosersystems.pdf2docx.PageContent.Style;

/**
 * The document structure recovered from the pages. Positions stay absolute page coordinates in points.
 * {@code header} and {@code footer} are null if there are none; {@code firstPageDiffers} means that page 1 shows neither.
 */
record Layout(List<Section> sections, Flow header, Flow footer, boolean firstPageDiffers) {

    /** Marks the current page number and the page count in a {@link Text}; Unicode noncharacters never occur in real text. */
    static final String PAGE = "\uFDD0";
    static final String PAGES = "\uFDD1";

    /** Consecutive pages of the same size; {@code body} is the area covered by their blocks. */
    record Section(float width, float height, Box body, List<Flow> pages) {
    }

    /** Blocks from top to bottom plus pictures at fixed positions. */
    record Flow(List<Block> blocks, List<Picture> pictures) {
    }

    sealed interface Block permits Paragraph, Table, Line {
        float top();

        float bottom();
    }

    enum Align { LEFT, RIGHT, CENTER, JUSTIFY }

    /**
     * {@code left}, {@code first} and {@code right} are the edges of the text, of its first line and the wrap limit.
     */
    record Paragraph(List<Inline> content, Align align, float left, float first, float right, List<TabStop> tabs,
                     float firstBaseline, float lastBaseline, float lineHeight) implements Block {

        /** Word processors put the baseline of a line with fixed height at 80% of that height. */
        static final float ASCENT = 0.8f;

        @Override
        public float top() {
            return firstBaseline - ASCENT * lineHeight;
        }

        @Override
        public float bottom() {
            return lastBaseline + (1 - ASCENT) * lineHeight;
        }
    }

    sealed interface Inline permits Text, Tab, SoftHyphen {
    }

    /** {@code raise} is the distance above the baseline, {@code spacing} the additional space after each character, both in points. */
    record Text(String text, Style style, float raise, float spacing) implements Inline {
    }

    record Tab() implements Inline {
    }

    record SoftHyphen() implements Inline {
    }

    record TabStop(float x, boolean right) {
    }

    /** A free-standing horizontal line. */
    record Line(Rule rule) implements Block {
        @Override
        public float top() {
            return rule.box().top();
        }

        @Override
        public float bottom() {
            return rule.box().top();
        }
    }

    /** {@code xs} and {@code ys} are the grid lines; cells cover the grid completely and may span several slots. */
    record Table(float[] xs, float[] ys, List<Cell> cells) implements Block {
        @Override
        public float top() {
            return ys[0];
        }

        @Override
        public float bottom() {
            return ys[ys.length - 1];
        }

        Box box() {
            return new Box(xs[0], top(), xs[xs.length - 1], bottom());
        }
    }

    /** Border rules and {@code fill} (RRGGBB) are null if absent. */
    record Cell(int row, int column, int rowSpan, int columnSpan, String fill, Rule topBorder, Rule leftBorder,
                Rule bottomBorder, Rule rightBorder, List<Block> blocks) {
    }
}
