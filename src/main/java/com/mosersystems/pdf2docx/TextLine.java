package com.mosersystems.pdf2docx;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

import com.mosersystems.pdf2docx.PageContent.Box;
import com.mosersystems.pdf2docx.PageContent.Glyph;

/** Text on a common baseline, divided into segments by gaps that are wider than a word space. */
record TextLine(List<Segment> segments) {

    private static final Pattern MARKER = Pattern.compile("[•●○■□▪▫◦‣·–—*\\-\uF0B7\uF0A7]|\\(?(\\d{1,3}|[a-zA-Z]|[ivx]{1,5})[.)]|\\d{1,3}(\\.\\d{1,3})+\\.?");

    /** Glyphs without blanks between them. */
    record Word(List<Glyph> glyphs) {

        float left() {
            return glyphs.getFirst().x();
        }

        float right() {
            return glyphs.getLast().right();
        }

        String text() {
            StringBuilder text = new StringBuilder();
            glyphs.forEach(g -> text.append(g.text()));
            return text.toString();
        }
    }

    record Segment(List<Word> words, float baseline, float size) {

        float left() {
            return words.getFirst().left();
        }

        float right() {
            return words.getLast().right();
        }

        boolean isMarker() {
            return words.size() == 1 && MARKER.matcher(words.getFirst().text()).matches();
        }

        TextLine asLine() {
            return new TextLine(List.of(this));
        }
    }

    float left() {
        return segments.getFirst().left();
    }

    float right() {
        return segments.getLast().right();
    }

    float baseline() {
        return largest().baseline;
    }

    float size() {
        return largest().size;
    }

    private Segment largest() {
        return segments.stream().max(Comparator.comparingDouble(Segment::size)).orElseThrow();
    }

    Box box() {
        return new Box(left(), baseline() - 0.8f * size(), right(), baseline() + 0.2f * size());
    }

    List<Word> words() {
        return segments.stream().flatMap(s -> s.words.stream()).toList();
    }

    float spaceWidth() {
        return segments.getFirst().words.getFirst().glyphs.getFirst().spaceWidth();
    }

    /** True if the word spaces were adjusted to justify the line. */
    boolean isStretched() {
        List<Word> words = segments.getLast().words;
        float gaps = 0;
        for (int i = 1; i < words.size(); i++) {
            gaps += words.get(i).left() - words.get(i - 1).right();
        }
        return words.size() > 1 && Math.abs(gaps / (words.size() - 1) / spaceWidth() - 1) > 0.05f;
    }

    /** The width without any adjustment of word spaces. */
    float naturalWidth() {
        float width = 0;
        for (Word w : words()) {
            width += w.right() - w.left() + spaceWidth();
        }
        return width - spaceWidth();
    }

    int length() {
        return words().stream().mapToInt(w -> w.glyphs.size() + 1).sum() - 1;
    }

    /** A list item such as "• text" or "2.1 text", with or without a wide gap after the marker. */
    boolean startsWithMarker() {
        List<Word> words = words();
        return words.size() > 1 && segments.size() <= 2 && (segments.size() == 1 || segments.getFirst().isMarker())
                && MARKER.matcher(words.getFirst().text()).matches();
    }

    /** Tells list items from headings such as "1. Title". */
    boolean hasGapAfterMarker() {
        return words().get(1).left() - words().getFirst().right() > 1.4f * spaceWidth();
    }

    /** True if the line consists of several columns, not counting a list marker as one. */
    boolean hasColumns() {
        return segments.size() > 1 && !startsWithMarker();
    }

    static List<TextLine> of(List<Glyph> glyphs) {
        List<Segment> segments = new ArrayList<>();
        List<Glyph> open = new ArrayList<>();
        float baseline = 0;
        for (Glyph g : glyphs.stream().sorted(Comparator.comparingDouble(Glyph::y)).toList()) {
            if (!open.isEmpty() && g.y() - baseline > 0.15f * g.style().size()) {
                segments.addAll(segments(open));
                open.clear();
            }
            if (open.isEmpty()) {
                baseline = g.y();
            }
            open.add(g);
        }
        segments.addAll(segments(open));
        attachRaisedText(segments);

        segments.sort(Comparator.comparingDouble(Segment::baseline));
        List<List<Segment>> lines = new ArrayList<>();
        for (Segment s : segments) {
            List<Segment> line = lines.isEmpty() ? null : lines.getLast();
            if (line != null && s.baseline - line.getFirst().baseline <= 0.5f * Math.min(s.size, line.getFirst().size)
                    && line.stream().noneMatch(o -> o.left() < s.right() && s.left() < o.right())) {
                line.add(s);
            } else {
                lines.add(new ArrayList<>(List.of(s)));
            }
        }
        return lines.stream().map(l -> new TextLine(l.stream().sorted(Comparator.comparingDouble(Segment::left)).toList())).toList();
    }

    /** Moves superscripts, subscripts and shifted symbols into the segment they touch. */
    private static void attachRaisedText(List<Segment> segments) {
        for (int i = 0; i < segments.size(); i++) {
            Segment small = segments.get(i);
            for (int j = 0; j < segments.size(); j++) {
                Segment base = segments.get(j);
                float gap = Math.max(base.left() - small.right(), small.left() - base.right());
                boolean between = base.left() < small.left() && small.right() < base.right();
                boolean raised = small.size <= 0.8f * base.size || i != j && between && small.words.size() == 1;
                if (raised && Math.abs(small.baseline - base.baseline) <= 0.6f * base.size
                        && (between || Math.abs(gap) < 0.3f * base.size)) {
                    List<Glyph> all = new ArrayList<>();
                    base.words.forEach(w -> all.addAll(w.glyphs));
                    small.words.forEach(w -> all.addAll(w.glyphs));
                    List<Segment> merged = segments(all);
                    if (merged.size() == 1) {
                        segments.set(j, new Segment(merged.getFirst().words, base.baseline, base.size));
                        segments.remove(i--);
                        break;
                    }
                }
            }
        }
    }

    private static List<Segment> segments(List<Glyph> glyphs) {
        List<Segment> segments = new ArrayList<>();
        List<Word> words = new ArrayList<>();
        List<Glyph> word = new ArrayList<>();
        Glyph previous = null;
        boolean blank = false;
        for (Glyph g : glyphs.stream().sorted(Comparator.comparingDouble(Glyph::x)).toList()) {
            if (g.blank()) {
                blank = true;
                continue;
            }
            if (previous != null) {
                if (previous.text().equals(g.text()) && g.x() - previous.x() < 0.2f * g.width()) {
                    continue; // printed twice to look bold
                }
                float gap = g.x() - previous.right();
                float size = Math.max(g.style().size(), previous.style().size());
                if (blank || gap > 0.5f * Math.min(g.spaceWidth(), previous.spaceWidth())) {
                    words.add(new Word(word));
                    word = new ArrayList<>();
                }
                // justified text has wide gaps as well, but usually contains blanks
                if (gap > (blank ? 1.2f : 0.6f) * size) {
                    segments.add(segment(words));
                    words = new ArrayList<>();
                }
            }
            word.add(g);
            previous = g;
            blank = false;
        }
        if (!word.isEmpty()) {
            words.add(new Word(word));
            segments.add(segment(words));
        }
        return segments;
    }

    private static Segment segment(List<Word> words) {
        Glyph largest = words.stream().flatMap(w -> w.glyphs.stream())
                .max(Comparator.comparingDouble(g -> g.style().size())).orElseThrow();
        return new Segment(words, largest.y(), largest.style().size());
    }
}
