package com.mosersystems.pdf2docx;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;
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
import com.mosersystems.pdf2docx.PageContent.Fill;
import com.mosersystems.pdf2docx.PageContent.Glyph;
import com.mosersystems.pdf2docx.PageContent.Picture;
import com.mosersystems.pdf2docx.PageContent.Rule;
import com.mosersystems.pdf2docx.PageContent.Style;
import com.mosersystems.pdf2docx.TextLine.Segment;
import com.mosersystems.pdf2docx.TextLine.Word;

/** Recovers paragraphs and tables from positioned text, lines and fills. */
final class LayoutAnalyzer {

    /** Tolerance for edges that are meant to be aligned. */
    private static final float ALIGNED = 1.5f;
    /** Tolerance for table lines that are meant to touch. */
    private static final float TOUCHING = 2;
    /** Blank space that separates two columns. */
    private static final float COLUMN_GAP = 6;
    /** A table border may be this far away from the text of its row. */
    private static final float BORDER_DISTANCE = 12;
    /** Below this many times the font size a column is too narrow to tell wrapped text from separate lines. */
    private static final float MIN_WRAP_WIDTH = 14;
    /** Extra room for full lines, because kerning and ligatures differ between programs. */
    private static final float WRAP_RESERVE = 1.5f;

    private LayoutAnalyzer() {
    }

    static Layout analyze(List<PageContent> pages) throws IOException {
        pages = pages.stream().map(LayoutAnalyzer::markDecoratedText).toList();
        HeaderFooter running = HeaderFooter.detect(pages);
        List<Section> sections = new ArrayList<>();
        for (int from = 0, to; from < pages.size(); from = to) {
            PageContent first = pages.get(from);
            to = from + 1;
            while (to < pages.size() && Math.abs(pages.get(to).width() - first.width()) < 1
                    && Math.abs(pages.get(to).height() - first.height()) < 1) {
                to++;
            }
            Box body = body(running.bodies().subList(from, to));
            List<Flow> flows = new ArrayList<>();
            for (PageContent page : running.bodies().subList(from, to)) {
                flows.add(flow(page, body.left(), body.right()));
            }
            // line spacing and borders can start above the text
            float top = (float) flows.stream().flatMap(f -> f.blocks().stream()).mapToDouble(Block::top).min().orElse(body.top());
            float bottom = (float) flows.stream().flatMap(f -> f.blocks().stream()).mapToDouble(Block::bottom).max().orElse(body.bottom());
            body = new Box(body.left(), Math.max(0, top), body.right(), bottom);
            sections.add(new Section(first.width(), first.height(), body, flows));
        }
        Box body = sections.getFirst().body();
        return new Layout(sections,
                running.header() == null ? null : flow(running.header(), body.left(), body.right()),
                running.footer() == null ? null : flow(running.footer(), body.left(), body.right()),
                running.firstPageDiffers());
    }

    /** The area covered by text; falls back to 2 cm margins for pages without any. */
    private static Box body(List<PageContent> pages) {
        PageContent first = pages.getFirst();
        Box body = pages.stream().flatMap(p -> TextLine.of(p.glyphs()).stream()).map(TextLine::box).reduce(Box::union)
                .orElse(new Box(57, 57, first.width() - 57, first.height() - 57));
        if (body.width() < first.width() / 2) { // only short lines: assume symmetric margins
            body = new Box(body.left(), body.top(), Math.max(body.right(), first.width() - body.left()), body.bottom());
        }
        return body;
    }

    /** Turns lines that run along a text into underline and strikethrough. */
    private static PageContent markDecoratedText(PageContent page) {
        List<Glyph> glyphs = new ArrayList<>(page.glyphs());
        List<Rule> rules = new ArrayList<>();
        for (Rule rule : page.rules()) {
            boolean used = rule.horizontal() && (decorate(glyphs, rule, 0, 0.25f, true) || decorate(glyphs, rule, -0.4f, -0.15f, false));
            if (!used) {
                rules.add(rule);
            }
        }
        return new PageContent(page.width(), page.height(), glyphs, rules, page.fills(), page.pictures(), page.artwork());
    }

    private static boolean decorate(List<Glyph> glyphs, Rule rule, float from, float to, boolean underline) {
        List<Integer> hits = new ArrayList<>();
        float left = Float.MAX_VALUE;
        float right = 0;
        for (int i = 0; i < glyphs.size(); i++) {
            Glyph g = glyphs.get(i);
            float distance = (rule.box().top() - g.y()) / g.style().size();
            float center = g.x() + g.width() / 2;
            if (distance > from && distance <= to && center > rule.box().left() && center < rule.box().right()) {
                hits.add(i);
                left = Math.min(left, g.x());
                right = Math.max(right, g.right());
            }
        }
        // a table border is longer than the text above it
        if (hits.isEmpty() || Math.abs(left - rule.box().left()) > 2 || Math.abs(right - rule.box().right()) > 2) {
            return false;
        }
        for (int i : hits) {
            Glyph g = glyphs.get(i);
            Style s = g.style();
            glyphs.set(i, new Glyph(g.text(), g.x(), g.y(), g.width(), g.spaceWidth(), new Style(s.font(), s.size(), s.bold(),
                    s.italic(), s.color(), s.underline() || underline, s.strike() || !underline)));
        }
        return true;
    }

    /** Analyzes a page, or a part of it, whose text may extend from {@code left} to {@code right}. */
    private static Flow flow(PageContent content, float left, float right) throws IOException {
        List<Rule> rules = new ArrayList<>(content.rules());
        List<Fill> fills = new ArrayList<>(content.fills());
        List<Block> blocks = blocks(content.glyphs(), rules, fills, left, right);

        // whatever did not become part of a table or a separator line stays visible as an image
        List<Box> leftovers = new ArrayList<>();
        fills.forEach(f -> leftovers.add(f.box()));
        rules.forEach(r -> leftovers.add(r.box().grow(Math.max(r.thickness(), 0.5f))));
        List<Picture> pictures = new ArrayList<>();
        for (Box box : PageExtractor.cluster(leftovers, 0)) {
            pictures.add(new Picture(box, content.artwork().png(box)));
        }
        pictures.addAll(content.pictures());
        return new Flow(blocks, pictures);
    }

    /** Removes the rules and fills that it uses from the given lists. */
    private static List<Block> blocks(List<Glyph> glyphs, List<Rule> rules, List<Fill> fills, float left, float right) {
        List<Block> blocks = new ArrayList<>();
        List<Glyph> free = new ArrayList<>(glyphs);
        List<Table> tables = ruledTables(free, rules, fills);
        List<TextLine> lines = new ArrayList<>(TextLine.of(free));

        while (!tables.isEmpty()) {
            Table table = tables.removeFirst();
            List<Object> band = band(table, tables, lines);
            if (band.size() == 1) {
                blocks.add(table);
                continue;
            }
            tables.removeAll(band);
            lines.removeAll(band);
            blocks.addAll(sideBySide(band, rules, fills, right));
        }

        blocks.sort(Comparator.comparingDouble(Block::top));
        List<Block> result = new ArrayList<>();
        for (int i = 0; i <= blocks.size(); i++) {
            float limit = i < blocks.size() ? blocks.get(i).top() : Float.MAX_VALUE;
            List<TextLine> above = lines.stream().filter(l -> l.box().centerY() < limit).toList();
            lines.removeAll(above);
            result.addAll(textBlocks(above, rules, fills, left, right));
            if (i < blocks.size()) {
                result.add(blocks.get(i));
            }
        }
        addSeparators(result, rules, left, right);
        return result;
    }

    // ---- tables with lines -------------------------------------------------------------------------------------------

    /** Finds tables by their lines and removes their text from {@code glyphs}. */
    private static List<Table> ruledTables(List<Glyph> glyphs, List<Rule> rules, List<Fill> fills) {
        List<Table> tables = new ArrayList<>();
        List<List<Rule>> components = connected(rules);
        // outer tables first, so that they take nested ones along
        components.sort(Comparator.comparingDouble((List<Rule> c) -> -area(bounds(c))));
        for (List<Rule> component : components) {
            if (!rules.containsAll(component)) {
                continue; // became part of a cell of an outer table
            }
            Table table = ruledTable(component, glyphs, rules, fills);
            if (table != null) {
                tables.add(table);
            }
        }
        tables.sort(Comparator.comparingDouble(Table::top));
        return tables;
    }

    private static Table ruledTable(List<Rule> component, List<Glyph> glyphs, List<Rule> rules, List<Fill> fills) {
        List<Rule> horizontal = component.stream().filter(Rule::horizontal).toList();
        List<Rule> vertical = component.stream().filter(r -> !r.horizontal()).toList();
        Box bounds = bounds(component);
        List<Glyph> inside = glyphs.stream().filter(g -> g.centerIn(bounds)).toList();
        if (horizontal.isEmpty() || vertical.isEmpty() || inside.stream().allMatch(Glyph::blank)) {
            return null;
        }
        float[] xs = positions(vertical.stream().map(r -> r.box().left()),
                horizontal.stream().flatMap(r -> Stream.of(r.box().left(), r.box().right())));
        float[] ys = positions(horizontal.stream().map(r -> r.box().top()),
                vertical.stream().flatMap(r -> Stream.of(r.box().top(), r.box().bottom())));
        if (xs.length < 2 || ys.length < 2) {
            return null;
        }
        rules.removeAll(component);
        glyphs.removeAll(new HashSet<>(inside));

        int rows = ys.length - 1;
        int columns = xs.length - 1;
        boolean[][] taken = new boolean[rows][columns];
        List<Cell> cells = new ArrayList<>();
        List<Fill> used = new ArrayList<>();
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < columns; c++) {
                if (taken[r][c]) {
                    continue;
                }
                int right = c + 1;
                while (right < columns && !taken[r][right] && verticalBorder(vertical, xs, ys, right, r) == null) {
                    right++;
                }
                int bottom = r + 1;
                while (bottom < rows && isOpenBelow(horizontal, vertical, xs, ys, bottom, c, right)) {
                    bottom++;
                }
                for (int i = r; i < bottom; i++) {
                    for (int j = c; j < right; j++) {
                        taken[i][j] = true;
                    }
                }
                Box box = new Box(xs[c], ys[r], xs[right], ys[bottom]);
                cells.add(new Cell(r, c, bottom - r, right - c, fill(box, bounds, fills, used),
                        horizontalBorder(horizontal, xs, ys, r, c), verticalBorder(vertical, xs, ys, c, r),
                        horizontalBorder(horizontal, xs, ys, bottom, c), verticalBorder(vertical, xs, ys, right, r),
                        cellBlocks(box, inside, rules, fills)));
            }
        }
        fills.removeAll(used);
        return new Table(xs, ys, cells);
    }

    private static List<Block> cellBlocks(Box box, List<Glyph> glyphs, List<Rule> rules, List<Fill> fills) {
        List<Glyph> own = glyphs.stream().filter(g -> g.centerIn(box)).toList();
        List<Rule> ownRules = new ArrayList<>(rules.stream().filter(r -> box.contains(r.box())).toList());
        rules.removeAll(ownRules);
        // the padding is not visible, but it is the same on both sides and text reaches it on at least one
        float padding = own.stream().filter(g -> !g.blank()).map(g -> Math.min(g.x() - box.left(), box.right() - g.right()))
                .min(Float::compare).orElse(0f);
        List<Block> blocks = blocks(own, ownRules, fills, box.left(), box.right() - Math.clamp(padding, 0, 10));
        rules.addAll(ownRules);
        return blocks;
    }

    private static boolean isOpenBelow(List<Rule> horizontal, List<Rule> vertical, float[] xs, float[] ys, int row, int from, int to) {
        for (int c = from; c < to; c++) {
            if (horizontalBorder(horizontal, xs, ys, row, c) != null || c > from && verticalBorder(vertical, xs, ys, c, row) != null) {
                return false;
            }
        }
        // the sides have to continue as well, otherwise the cell below is wider or narrower
        return (verticalBorder(vertical, xs, ys, from, row) == null) == (verticalBorder(vertical, xs, ys, from, row - 1) == null)
                && (verticalBorder(vertical, xs, ys, to, row) == null) == (verticalBorder(vertical, xs, ys, to, row - 1) == null);
    }

    private static Rule horizontalBorder(List<Rule> rules, float[] xs, float[] ys, int row, int column) {
        return rules.stream().filter(r -> Math.abs(r.box().top() - ys[row]) <= TOUCHING
                && r.box().left() <= xs[column] + TOUCHING && r.box().right() >= xs[column + 1] - TOUCHING).findFirst().orElse(null);
    }

    private static Rule verticalBorder(List<Rule> rules, float[] xs, float[] ys, int column, int row) {
        return rules.stream().filter(r -> Math.abs(r.box().left() - xs[column]) <= TOUCHING
                && r.box().top() <= ys[row] + TOUCHING && r.box().bottom() >= ys[row + 1] - TOUCHING).findFirst().orElse(null);
    }

    /** The topmost fill behind the center of a cell, except for backgrounds that are larger than the table. */
    private static String fill(Box cell, Box table, List<Fill> fills, List<Fill> used) {
        String color = null;
        for (Fill fill : fills) {
            if (fill.box().containsPoint(cell.centerX(), cell.centerY()) && table.grow(BORDER_DISTANCE).contains(fill.box())) {
                color = fill.color();
                used.add(fill);
            }
        }
        return "FFFFFF".equals(color) ? null : color;
    }

    /** Grid positions: the lines themselves plus line ends that do not coincide with a line. */
    private static float[] positions(Stream<Float> lines, Stream<Float> ends) {
        TreeSet<Float> result = new TreeSet<>();
        Stream.concat(lines.sorted(), ends.sorted()).forEach(p -> {
            if (result.subSet(p - TOUCHING * 1.5f, true, p + TOUCHING * 1.5f, true).isEmpty()) {
                result.add(p);
            }
        });
        return toArray(result);
    }

    private static List<List<Rule>> connected(List<Rule> rules) {
        List<List<Rule>> components = new ArrayList<>();
        for (Rule rule : rules) {
            List<Rule> merged = new ArrayList<>(List.of(rule));
            components.removeIf(c -> {
                boolean touches = c.stream().anyMatch(o -> o.box().grow(TOUCHING).intersects(rule.box()));
                if (touches) {
                    merged.addAll(c);
                }
                return touches;
            });
            components.add(merged);
        }
        return components;
    }

    private static Box bounds(List<Rule> rules) {
        return rules.stream().map(Rule::box).reduce(Box::union).orElseThrow();
    }

    private static float area(Box box) {
        return box.width() * box.height();
    }

    // ---- content next to a table -------------------------------------------------------------------------------------

    /** The table together with all lines and tables that overlap it vertically. */
    private static List<Object> band(Table table, List<Table> tables, List<TextLine> lines) {
        List<Object> band = new ArrayList<>(List.of(table));
        Box area = table.box();
        for (boolean grown = true; grown; ) {
            grown = false;
            for (Object o : Stream.concat(tables.stream(), lines.stream()).toList()) {
                Box box = boxOf(o);
                if (!band.contains(o) && box.top() < area.bottom() - TOUCHING && box.bottom() > area.top() + TOUCHING) {
                    band.add(o);
                    area = area.union(box);
                    grown = true;
                }
            }
        }
        return band;
    }

    private static Box boxOf(Object o) {
        return o instanceof Table t ? t.box() : ((TextLine) o).box();
    }

    /** Places the parts of a band next to each other in a table without borders. */
    private static List<Block> sideBySide(List<Object> band, List<Rule> rules, List<Fill> fills, float right) {
        List<Object> parts = new ArrayList<>();
        for (Object o : band) {
            if (o instanceof TextLine l) {
                l.segments().forEach(s -> parts.add(s.asLine()));
            } else {
                parts.add(o);
            }
        }
        List<float[]> columns = List.of();
        for (Object part : parts) {
            columns = merge(columns, boxOf(part).left(), boxOf(part).right());
        }
        float top = (float) parts.stream().mapToDouble(p -> boxOf(p).top()).min().orElseThrow();
        float bottom = (float) parts.stream().mapToDouble(p -> boxOf(p).bottom()).max().orElseThrow();
        float[] xs = columnEdges(columns, right);
        List<Cell> cells = new ArrayList<>();
        for (int c = 0; c < columns.size(); c++) {
            float[] column = columns.get(c);
            List<Object> own = parts.stream().filter(p -> boxOf(p).centerX() >= column[0] && boxOf(p).centerX() <= column[1]).toList();
            List<Block> blocks = new ArrayList<>(own.stream().filter(Table.class::isInstance).map(Block.class::cast).toList());
            List<TextLine> lines = own.stream().filter(TextLine.class::isInstance).map(TextLine.class::cast).toList();
            blocks.addAll(paragraphs(lines, xs[c], column[1], xs[c + 1], null));
            blocks.sort(Comparator.comparingDouble(Block::top));
            cells.add(new Cell(0, c, 1, 1, null, null, null, null, null, blocks));
        }
        return columns.size() == 1 ? cells.getFirst().blocks() : List.of(new Table(xs, new float[] {top, bottom}, cells));
    }

    // ---- text and tables without vertical lines ----------------------------------------------------------------------

    private static List<Block> textBlocks(List<TextLine> lines, List<Rule> rules, List<Fill> fills, float left, float right) {
        List<Block> blocks = new ArrayList<>();
        List<TextLine> plain = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            int end = lines.get(i).hasColumns() ? alignedColumnsEnd(lines, i, rules) : i;
            if (end == i) {
                plain.add(lines.get(i));
                continue;
            }
            blocks.addAll(paragraphs(plain, left, right, right, null));
            plain.clear();
            blocks.add(alignedTable(lines.subList(i, end), rules, fills, i == 0 ? 0 : lines.get(i - 1).box().bottom(),
                    end == lines.size() ? Float.MAX_VALUE : lines.get(end).box().top(), right));
            i = end - 1;
        }
        blocks.addAll(paragraphs(plain, left, right, right, null));
        return blocks;
    }

    /** Returns the end of the run of lines whose blank gaps line up, or {@code start} if there is no such run. */
    private static int alignedColumnsEnd(List<TextLine> lines, int start, List<Rule> rules) {
        List<float[]> columns = List.of();
        int end = start;
        for (int i = start; i < lines.size(); i++) {
            TextLine line = lines.get(i);
            if (i > start) {
                Box above = lines.get(i - 1).box();
                float gap = line.box().top() - above.bottom();
                boolean ruled = rules.stream().anyMatch(r -> r.horizontal() && r.box().top() > above.bottom() - TOUCHING
                        && r.box().top() < line.box().centerY());
                if (gap > (ruled ? 3 : 1.5f) * line.size()) {
                    break;
                }
            }
            List<float[]> merged = columns;
            for (Segment s : line.segments()) {
                merged = merge(merged, s.left(), s.right());
            }
            if (merged.size() < Math.max(columns.size(), 2)) {
                break;
            }
            columns = merged;
            end = i + 1;
        }
        // text below the table often starts at the first column
        while (end > start && lines.get(end - 1).segments().size() == 1 && lines.get(end - 1).left() < columns.getFirst()[1]) {
            end--;
        }
        long rows = lines.subList(start, end).stream().filter(TextLine::hasColumns).count();
        return rows < 2 ? start : end;
    }

    /** Adds an interval, joining all intervals that are not separated by a column gap. */
    private static List<float[]> merge(List<float[]> intervals, float left, float right) {
        List<float[]> result = new ArrayList<>();
        for (float[] i : intervals) {
            if (i[0] < right + COLUMN_GAP && left < i[1] + COLUMN_GAP) {
                left = Math.min(left, i[0]);
                right = Math.max(right, i[1]);
            } else {
                result.add(i);
            }
        }
        result.add(new float[] {left, right});
        result.sort(Comparator.comparingDouble(i -> i[0]));
        return result;
    }

    /** Column edges sit just left of the next column, which leaves edited text the most room. */
    private static float[] columnEdges(List<float[]> columns, float right) {
        float[] xs = new float[columns.size() + 1];
        xs[0] = columns.getFirst()[0];
        for (int c = 1; c < columns.size(); c++) {
            xs[c] = columns.get(c)[0] - Math.min((columns.get(c)[0] - columns.get(c - 1)[1]) / 2, COLUMN_GAP);
        }
        xs[columns.size()] = Math.max(right, columns.getLast()[1]);
        return xs;
    }

    private static Table alignedTable(List<TextLine> lines, List<Rule> rules, List<Fill> fills, float above, float below, float right) {
        List<float[]> columns = List.of();
        for (TextLine line : lines) {
            for (Segment s : line.segments()) {
                columns = merge(columns, s.left(), s.right());
            }
        }
        float firstColumnEnd = columns.getFirst()[1];

        List<List<TextLine>> rows = new ArrayList<>();
        float bottom = 0;
        for (TextLine line : lines) {
            boolean startsRow = line.segments().size() > 1 || line.left() < firstColumnEnd;
            if (rows.isEmpty() || startsRow && line.box().top() >= bottom - 0.1f * line.size()) {
                rows.add(new ArrayList<>());
            }
            rows.getLast().add(line);
            bottom = Math.max(bottom, line.box().bottom());
        }

        Box area = lines.stream().map(TextLine::box).reduce(Box::union).orElseThrow();
        float[] ys = new float[rows.size() + 1];
        ys[0] = edge(rules, fills, area, Math.max(above, area.top() - BORDER_DISTANCE), area.top() + 1, area.top());
        for (int r = 1; r < rows.size(); r++) {
            float top = rows.get(r).getFirst().box().top();
            ys[r] = edge(rules, fills, area, box(rows.get(r - 1)).bottom() - 1, top + 1, top);
        }
        ys[rows.size()] = edge(rules, fills, area, area.bottom() - 1, Math.min(below, area.bottom() + BORDER_DISTANCE), area.bottom());

        List<Rule> borders = rules.stream().filter(r -> r.horizontal() && overlaps(r.box(), area) && indexOf(ys, r.box().top()) >= 0).toList();
        float[] xs = columnEdges(columns, right);
        for (Rule border : borders) {
            xs[0] = Math.min(xs[0], border.box().left());
            xs[xs.length - 1] = Math.max(xs[xs.length - 1], border.box().right());
        }

        Align[] aligns = new Align[columns.size()];
        for (int c = 0; c < aligns.length; c++) {
            aligns[c] = columnAlign(lines, columns.get(c));
        }
        Box bounds = new Box(xs[0], ys[0], xs[xs.length - 1], ys[ys.length - 1]);
        List<Cell> cells = new ArrayList<>();
        List<Fill> used = new ArrayList<>();
        for (int r = 0; r < rows.size(); r++) {
            for (int c = 0; c < columns.size(); c++) {
                float[] column = columns.get(c);
                List<TextLine> own = segmentsIn(rows.get(r), column);
                Box box = new Box(xs[c], ys[r], xs[c + 1], ys[r + 1]);
                cells.add(new Cell(r, c, 1, 1, fill(box, bounds, fills, used), border(borders, ys[r], column), null,
                        border(borders, ys[r + 1], column), null, paragraphs(own, box.left(), column[1], box.right(), aligns[c])));
            }
        }
        fills.removeAll(used);
        rules.removeAll(borders);
        return new Table(xs, ys, cells);
    }

    private static Box box(List<TextLine> lines) {
        return lines.stream().map(TextLine::box).reduce(Box::union).orElseThrow();
    }

    private static List<TextLine> segmentsIn(List<TextLine> lines, float[] column) {
        return lines.stream()
                .map(l -> new TextLine(l.segments().stream().filter(s -> s.left() >= column[0] - 0.1f && s.right() <= column[1] + 0.1f).toList()))
                .filter(l -> !l.segments().isEmpty()).sorted(Comparator.comparingDouble(TextLine::baseline)).toList();
    }

    /** The position of a line, or else of the edge of a fill, between two rows. */
    private static float edge(List<Rule> rules, List<Fill> fills, Box area, float from, float to, float fallback) {
        return Stream.concat(
                rules.stream().filter(r -> r.horizontal() && overlaps(r.box(), area)).map(r -> r.box().top()),
                fills.stream().filter(f -> overlaps(f.box(), area)).flatMap(f -> Stream.of(f.box().top(), f.box().bottom())))
                .filter(y -> y >= from && y <= to).findFirst().orElse(fallback);
    }

    private static boolean overlaps(Box a, Box b) {
        return a.left() < b.right() && b.left() < a.right();
    }

    private static int indexOf(float[] values, float value) {
        for (int i = 0; i < values.length; i++) {
            if (Math.abs(values[i] - value) < 0.1f) {
                return i;
            }
        }
        return -1;
    }

    private static Rule border(List<Rule> borders, float y, float[] column) {
        return borders.stream().filter(r -> Math.abs(r.box().top() - y) < 0.1f
                && Math.min(r.box().right(), column[1]) - Math.max(r.box().left(), column[0]) > (column[1] - column[0]) / 2)
                .findFirst().orElse(null);
    }

    private static Align columnAlign(List<TextLine> lines, float[] column) {
        List<TextLine> own = segmentsIn(lines, column);
        if (own.stream().allMatch(l -> l.left() - column[0] <= ALIGNED)) {
            return Align.LEFT;
        }
        if (own.stream().allMatch(l -> column[1] - l.right() <= ALIGNED)) {
            return Align.RIGHT;
        }
        float center = (column[0] + column[1]) / 2;
        return own.stream().allMatch(l -> Math.abs(l.box().centerX() - center) <= ALIGNED) ? Align.CENTER : Align.LEFT;
    }

    // ---- paragraphs --------------------------------------------------------------------------------------------------

    /**
     * Joins lines into paragraphs.
     *
     * @param limit where the text wraps
     * @param right the right edge of the surrounding page body or cell
     * @param align the alignment of single lines, or null to derive it from their position
     */
    private static List<Block> paragraphs(List<TextLine> lines, float left, float limit, float right, Align align) {
        List<Block> result = new ArrayList<>();
        List<TextLine> open = new ArrayList<>();
        for (TextLine line : lines) {
            if (!open.isEmpty() && !continues(open, line, left, limit)) {
                result.add(paragraph(open, left, limit, right, align));
                open.clear();
            }
            open.add(line);
        }
        if (!open.isEmpty()) {
            result.add(paragraph(open, left, limit, right, align));
        }
        return result;
    }

    /**
     * Decides whether a line only starts because the previous one was full. Lines that are not aligned at the left are
     * kept apart: centered and right-aligned text is hardly ever wrapped automatically.
     */
    private static boolean continues(List<TextLine> paragraph, TextLine next, float left, float limit) {
        TextLine first = paragraph.getFirst();
        TextLine last = paragraph.getLast();
        float pitch = next.baseline() - last.baseline();
        if (next.segments().size() > 1 || first.hasColumns() || Math.abs(next.size() - last.size()) > 0.6f
                || pitch < 0.9f * next.size() || pitch > 2 * next.size()
                || next.startsWithMarker() && next.left() < textStart(first) - ALIGNED) {
            return false;
        }
        boolean aligned;
        if (paragraph.size() == 1) {
            float indent = first.left() - next.left();
            aligned = Math.abs(indent) <= ALIGNED && !first.startsWithMarker()
                    || first.startsWithMarker() && Math.abs(textStart(first) - next.left()) <= ALIGNED
                    || indent > 0 && indent < 45 && !first.startsWithMarker() && Math.abs(next.left() - left) <= ALIGNED;
        } else {
            aligned = Math.abs(last.left() - next.left()) <= ALIGNED
                    && Math.abs(pitch - (last.baseline() - paragraph.get(paragraph.size() - 2).baseline())) <= 1;
        }
        float needed = last.spaceWidth() + next.words().getFirst().right() - next.words().getFirst().left();
        return aligned && limit - last.left() >= MIN_WRAP_WIDTH * next.size() && last.right() + needed > limit;
    }

    private static float textStart(TextLine line) {
        return line.startsWithMarker() ? line.words().get(1).left() : line.left();
    }

    private static Paragraph paragraph(List<TextLine> lines, float left, float limit, float right, Align hint) {
        TextLine first = lines.getFirst();
        TextLine last = lines.getLast();
        float lineHeight = lines.size() == 1 ? 1.15f * first.size() : (last.baseline() - first.baseline()) / (lines.size() - 1);
        boolean list = first.startsWithMarker() && (lines.size() > 1 || first.hasGapAfterMarker());
        List<TextLine> rest = lines.subList(1, lines.size());
        float indent = rest.isEmpty() ? textStart(first) : (float) rest.stream().mapToDouble(TextLine::left).min().orElseThrow();
        float start = rest.isEmpty() && !list ? first.left() : indent;

        Align align;
        float wrap = right;
        if (lines.size() == 1) {
            align = hint != null ? hint : first.hasColumns() || list ? Align.LEFT : singleLineAlign(first, left, limit);
        } else {
            List<TextLine> full = lines.subList(0, lines.size() - 1);
            float maxRight = (float) lines.stream().mapToDouble(TextLine::right).max().orElseThrow();
            boolean sameRight = full.stream().allMatch(l -> maxRight - l.right() <= 0.3f * l.size()); // punctuation may hang
            align = sameRight && (full.size() > 1 || first.isStretched()) ? Align.JUSTIFY : Align.LEFT;
            wrap = align == Align.JUSTIFY ? maxRight : Math.max(limit, maxRight);
        }
        float reserve = align == Align.JUSTIFY ? WRAP_RESERVE : 0;
        if (align == Align.LEFT) {
            wrap += WRAP_RESERVE;
        }
        List<TabStop> tabs = new ArrayList<>();
        if (align == Align.CENTER) {
            // indent one side so that the center of the area is the center of the text
            float center = first.box().centerX();
            start = Math.max(left, 2 * center - right);
            wrap = Math.min(right, 2 * center - left);
        } else if (align == Align.RIGHT) {
            start = left;
            wrap = first.right();
        } else {
            for (Segment s : first.segments().subList(1, first.segments().size())) {
                boolean atRight = !list && limit - s.right() <= ALIGNED;
                tabs.add(new TabStop(atRight ? s.right() : s.left(), atRight));
            }
            if (list && first.segments().size() == 1) {
                tabs.add(new TabStop(indent, false));
            }
        }
        float firstEdge = align == Align.CENTER || align == Align.RIGHT ? start : first.left();
        return new Paragraph(inlines(lines, list, wrap - reserve), align, start, firstEdge, wrap, tabs, first.baseline(), last.baseline(), lineHeight);
    }

    private static Align singleLineAlign(TextLine line, float left, float right) {
        if (line.left() - left <= 10) {
            return Align.LEFT;
        }
        if (Math.abs(right - line.right()) <= ALIGNED) {
            return Align.RIGHT;
        }
        return Math.abs(line.box().centerX() - (left + right) / 2) <= ALIGNED ? Align.CENTER : Align.LEFT;
    }

    private static List<Inline> inlines(List<TextLine> lines, boolean list, float wrap) {
        List<Inline> result = new ArrayList<>();
        for (int l = 0; l < lines.size(); l++) {
            TextLine line = lines.get(l);
            boolean firstWord = true;
            float spacing = lines.size() == 1 ? 0 : condense(line, wrap);
            for (int s = 0; s < line.segments().size(); s++) {
                Segment segment = line.segments().get(s);
                for (int w = 0; w < segment.words().size(); w++) {
                    Word word = segment.words().get(w);
                    if (w == 0 && s > 0 || list && l == 0 && s == 0 && w == 1) {
                        result.add(new Tab());
                    } else if (!firstWord || l > 0 && !hyphenate(result, word)) {
                        appendBlank(result, word.glyphs().getFirst().style(), spacing);
                    }
                    firstWord = false;
                    for (Glyph g : word.glyphs()) {
                        float raise = line.baseline() - g.y();
                        append(result, g.text(), g.style(), Math.abs(raise) < 0.5f ? 0 : raise, spacing);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Some programs squeeze word spaces to fit another word into a line. Word processors do not, and would wrap earlier.
     * Returns the character spacing that makes the line fit, in steps of 1/20 pt.
     */
    private static float condense(TextLine line, float wrap) {
        float excess = line.segments().size() > 1 ? 0 : line.naturalWidth() - (wrap - line.left());
        return excess <= 0 ? 0 : (float) -Math.ceil(excess * 20 / line.length()) / 20;
    }

    /** Replaces the hyphen of a word that was divided at the end of a line. */
    private static boolean hyphenate(List<Inline> content, Word next) {
        if (content.getLast() instanceof Text t && t.text().length() > 1 && "-\u00AD\u2010".indexOf(t.text().charAt(t.text().length() - 1)) >= 0
                && Character.isLetter(t.text().charAt(t.text().length() - 2))) {
            if (Character.isLowerCase(next.text().codePointAt(0))) {
                content.set(content.size() - 1, new Text(t.text().substring(0, t.text().length() - 1), t.style(), t.raise(), t.spacing()));
                content.add(new SoftHyphen());
            }
            return true;
        }
        return false;
    }

    /** The blank belongs to the text before it, unless that would extend an underline or a superscript. */
    private static void appendBlank(List<Inline> content, Style next, float spacing) {
        boolean plain = content.getLast() instanceof Text t && t.raise() == 0 && !t.style().underline() && !t.style().strike();
        append(content, " ", plain ? ((Text) content.getLast()).style() : next, 0, spacing);
    }

    private static void append(List<Inline> content, String text, Style style, float raise, float spacing) {
        if (!content.isEmpty() && content.getLast() instanceof Text t && t.style().equals(style) && t.spacing() == spacing && Math.abs(t.raise() - raise) < 0.25f) {
            content.set(content.size() - 1, new Text(t.text() + text, style, raise, spacing));
        } else {
            content.add(new Text(text, style, raise, spacing));
        }
    }

    // ---- separator lines ---------------------------------------------------------------------------------------------

    /** Adds long horizontal lines between two blocks; all other remaining lines are left in {@code rules}. */
    private static void addSeparators(List<Block> blocks, List<Rule> rules, float left, float right) {
        for (Rule rule : List.copyOf(rules)) {
            float y = rule.box().top();
            boolean free = rule.horizontal() && rule.box().width() >= 72 && rule.box().left() >= left - 20 && rule.box().right() <= right + 20
                    && blocks.stream().noneMatch(b -> b.top() < y - 1 && b.bottom() > y + 1)
                    && rules.stream().noneMatch(o -> o != rule && Math.abs(o.box().top() - y) < 3);
            if (free) {
                rules.remove(rule);
                blocks.add(new Line(rule));
            }
        }
        blocks.sort(Comparator.comparingDouble(Block::top));
    }

    private static float[] toArray(Collection<Float> values) {
        float[] result = new float[values.size()];
        int i = 0;
        for (float value : values) {
            result[i++] = value;
        }
        return result;
    }
}
