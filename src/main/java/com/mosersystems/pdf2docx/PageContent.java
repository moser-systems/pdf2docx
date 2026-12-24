package com.mosersystems.pdf2docx;

import java.io.IOException;
import java.util.List;

/** Everything visible on one upright page. All coordinates are points with the origin at the top left, y pointing down. */
record PageContent(float width, float height, List<Glyph> glyphs, List<Rule> rules, List<Fill> fills,
                   List<Picture> pictures, Artwork artwork) {

    /** Renders a region of the page without its upright text, as a transparent PNG. */
    interface Artwork {
        byte[] png(Box region) throws IOException;
    }

    record Box(float left, float top, float right, float bottom) {

        static Box of(java.awt.geom.Rectangle2D r) {
            return new Box((float) r.getMinX(), (float) r.getMinY(), (float) r.getMaxX(), (float) r.getMaxY());
        }

        float width() {
            return right - left;
        }

        float height() {
            return bottom - top;
        }

        float centerX() {
            return (left + right) / 2;
        }

        float centerY() {
            return (top + bottom) / 2;
        }

        Box grow(float d) {
            return new Box(left - d, top - d, right + d, bottom + d);
        }

        Box union(Box o) {
            return new Box(Math.min(left, o.left), Math.min(top, o.top), Math.max(right, o.right), Math.max(bottom, o.bottom));
        }

        Box intersection(Box o) {
            return new Box(Math.max(left, o.left), Math.max(top, o.top), Math.min(right, o.right), Math.min(bottom, o.bottom));
        }

        boolean intersects(Box o) {
            return left <= o.right && o.left <= right && top <= o.bottom && o.top <= bottom;
        }

        boolean contains(Box o) {
            return left <= o.left && top <= o.top && right >= o.right && bottom >= o.bottom;
        }

        boolean containsPoint(float x, float y) {
            return left <= x && x <= right && top <= y && y <= bottom;
        }
    }

    /** Character formatting; {@code color} is RRGGBB. */
    record Style(String font, float size, boolean bold, boolean italic, String color, boolean underline, boolean strike) {
    }

    /** {@code y} is the baseline. {@code spaceWidth} is the width of a blank in the same font and size. */
    record Glyph(String text, float x, float y, float width, float spaceWidth, Style style) {

        float right() {
            return x + width;
        }

        boolean blank() {
            return text.isBlank() || text.equals("\u00a0");
        }

        boolean centerIn(Box box) {
            return box.containsPoint(x + width / 2, y - style.size() * 0.3f);
        }
    }

    /** A horizontal or vertical line; {@code box} is its center line and has no thickness. */
    record Rule(Box box, float thickness, String color) {

        boolean horizontal() {
            return box.width() >= box.height();
        }
    }

    record Fill(Box box, String color) {
    }

    /** PNG or JPEG data. */
    record Picture(Box box, byte[] data) {

        boolean jpeg() {
            return data[0] == (byte) 0xFF;
        }
    }
}
