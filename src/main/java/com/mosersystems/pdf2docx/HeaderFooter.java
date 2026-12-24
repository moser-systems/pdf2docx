package com.mosersystems.pdf2docx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import com.mosersystems.pdf2docx.PageContent.Box;
import com.mosersystems.pdf2docx.PageContent.Fill;
import com.mosersystems.pdf2docx.PageContent.Glyph;
import com.mosersystems.pdf2docx.PageContent.Picture;
import com.mosersystems.pdf2docx.PageContent.Rule;
import com.mosersystems.pdf2docx.TextLine.Word;

/** Separates content that repeats at the same position of every page from the page bodies. */
record HeaderFooter(List<PageContent> bodies, PageContent header, PageContent footer, boolean firstPageDiffers) {

    /** Headers and footers lie in the outer quarters of the page. */
    private static final float ZONE = 0.25f;
    private static final float TOLERANCE = 1.5f;
    private static final Pattern OF = Pattern.compile("von|of|de|di|sur|/|\\|", Pattern.CASE_INSENSITIVE);

    static HeaderFooter detect(List<PageContent> pages) {
        HeaderFooter none = new HeaderFooter(pages, null, null, false);
        boolean sameSize = pages.stream().allMatch(p -> Math.abs(p.width() - pages.getFirst().width()) < 1
                && Math.abs(p.height() - pages.getFirst().height()) < 1);
        if (pages.size() < 2 || !sameSize) {
            return none;
        }
        List<List<TextLine>> lines = pages.stream().map(p -> TextLine.of(p.glyphs())).toList();
        Running all = running(pages, lines, 0);
        if (!all.isEmpty()) {
            return all.split(pages, false);
        }
        Running rest = pages.size() < 3 ? all : running(pages, lines, 1);
        return rest.isEmpty() ? none : rest.split(pages, true);
    }

    /** Lines, rules, fills and pictures of each page that belong to the header ({@code top}) or footer. */
    private record Running(List<Set<Object>> top, List<Set<Object>> bottom, Map<Glyph, String> fields, int from) {

        boolean isEmpty() {
            return top.getLast().isEmpty() && bottom.getLast().isEmpty();
        }

        HeaderFooter split(List<PageContent> pages, boolean firstPageDiffers) {
            List<PageContent> bodies = new ArrayList<>();
            for (int p = 0; p < pages.size(); p++) {
                Set<Object> upper = top.get(p);
                Set<Object> lower = bottom.get(p);
                bodies.add(select(pages.get(p), o -> !upper.contains(o) && !lower.contains(o)));
            }
            PageContent template = pages.get(from);
            return new HeaderFooter(bodies, part(template, top.get(from)), part(template, bottom.get(from)), firstPageDiffers);
        }

        private PageContent part(PageContent page, Set<Object> content) {
            if (content.isEmpty()) {
                return null;
            }
            PageContent part = select(page, content::contains);
            List<Glyph> glyphs = new ArrayList<>();
            for (Glyph g : part.glyphs()) {
                String text = fields.getOrDefault(g, g.text());
                if (!text.isEmpty()) {
                    glyphs.add(new Glyph(text, g.x(), g.y(), g.width(), g.spaceWidth(), g.style()));
                }
            }
            return new PageContent(page.width(), page.height(), glyphs, part.rules(), part.fills(), part.pictures(), page.artwork());
        }
    }

    private static PageContent select(PageContent p, Predicate<Object> filter) {
        return new PageContent(p.width(), p.height(), p.glyphs().stream().filter(filter).toList(), p.rules().stream().filter(filter).toList(),
                p.fills().stream().filter(filter).toList(), p.pictures().stream().filter(filter).toList(), p.artwork());
    }

    /** Finds the content shared by all pages starting with page {@code from}. */
    private static Running running(List<PageContent> pages, List<List<TextLine>> lines, int from) {
        List<Set<Object>> top = new ArrayList<>();
        List<Set<Object>> bottom = new ArrayList<>();
        for (int p = 0; p < pages.size(); p++) {
            top.add(new HashSet<>());
            bottom.add(new HashSet<>());
        }
        Map<Glyph, String> fields = new HashMap<>();
        float height = pages.getFirst().height();
        float upperEnd = ZONE * height;
        float lowerStart = (1 - ZONE) * height;

        List<TextLine> template = lines.get(from);
        for (TextLine line : template) {
            if (line.baseline() > upperEnd || !collect(line, lines, from, top, fields)) {
                break;
            }
        }
        for (TextLine line : template.reversed()) {
            if (line.baseline() < lowerStart || !collect(line, lines, from, bottom, fields)) {
                break;
            }
        }
        // graphics count only outside of the area that the body text of any page uses
        for (int p = from; p < pages.size(); p++) {
            Set<Object> upper = top.get(p);
            Set<Object> lower = bottom.get(p);
            for (TextLine line : lines.get(p)) {
                Glyph g = line.words().getFirst().glyphs().getFirst();
                if (!upper.contains(g) && !lower.contains(g)) {
                    upperEnd = Math.min(upperEnd, line.box().top());
                    lowerStart = Math.max(lowerStart, line.box().bottom());
                }
            }
        }
        for (Object o : graphics(pages.get(from))) {
            Box box = box(o);
            List<Set<Object>> target = box.bottom() <= upperEnd ? top : box.top() >= lowerStart ? bottom : null;
            if (target == null) {
                continue;
            }
            List<Object> matches = new ArrayList<>();
            for (int p = from; p < pages.size(); p++) {
                graphics(pages.get(p)).stream().filter(other -> other.getClass() == o.getClass() && same(box, box(other)))
                        .findFirst().ifPresent(matches::add);
            }
            if (matches.size() == pages.size() - from) {
                for (int p = from; p < pages.size(); p++) {
                    target.get(p).add(matches.get(p - from));
                }
            }
        }
        return new Running(top, bottom, fields, from);
    }

    private static Collection<Object> graphics(PageContent page) {
        List<Object> all = new ArrayList<>(page.rules());
        all.addAll(page.fills());
        all.addAll(page.pictures());
        return all;
    }

    private static Box box(Object graphic) {
        return switch (graphic) {
            case Rule r -> r.box();
            case Fill f -> f.box();
            case Picture p -> p.box();
            default -> throw new IllegalArgumentException(graphic.toString());
        };
    }

    private static boolean same(Box a, Box b) {
        return Math.abs(a.left() - b.left()) < TOLERANCE && Math.abs(a.right() - b.right()) < TOLERANCE
                && Math.abs(a.top() - b.top()) < TOLERANCE && Math.abs(a.bottom() - b.bottom()) < TOLERANCE;
    }

    /** Registers the line on all pages if it repeats, allowing for the page number to change. */
    private static boolean collect(TextLine line, List<List<TextLine>> pages, int from, List<Set<Object>> target, Map<Glyph, String> fields) {
        List<TextLine> matches = new ArrayList<>();
        for (int p = from; p < pages.size(); p++) {
            pages.get(p).stream().filter(l -> Math.abs(l.baseline() - line.baseline()) < TOLERANCE
                    && l.words().size() == line.words().size()).findFirst().ifPresent(matches::add);
        }
        if (matches.size() < pages.size() - from) {
            return false;
        }
        Map<Glyph, String> found = new HashMap<>();
        boolean afterPage = false;
        List<Word> words = line.words();
        for (int w = 0; w < words.size(); w++) {
            int index = w;
            List<List<String>> tokens = matches.stream().map(m -> tokens(m.words().get(index).text())).toList();
            List<String> expected = tokens.getFirst();
            int glyph = 0;
            for (int t = 0; t < expected.size(); t++) {
                String token = expected.get(t);
                boolean constant = true;
                boolean pageNumber = true;
                for (int m = 0; m < tokens.size(); m++) {
                    String other = tokens.get(m).size() == expected.size() ? tokens.get(m).get(t) : "";
                    constant &= other.equals(token);
                    pageNumber &= other.equals(String.valueOf(from + m + 1));
                }
                if (!constant && !pageNumber) {
                    return false;
                }
                boolean pageCount = constant && afterPage && token.equals(String.valueOf(pages.size()));
                List<Glyph> glyphs = words.get(w).glyphs();
                for (int length = 0; length < token.length() && glyph < glyphs.size(); glyph++) {
                    if (pageNumber || pageCount) {
                        found.put(glyphs.get(glyph), length > 0 ? "" : pageNumber ? Layout.PAGE : Layout.PAGES);
                    }
                    length += glyphs.get(glyph).text().length();
                }
                afterPage = pageNumber || afterPage && OF.matcher(token).matches();
            }
        }
        fields.putAll(found);
        for (int p = from; p < pages.size(); p++) {
            Set<Object> set = target.get(p);
            matches.get(p - from).words().forEach(w -> set.addAll(w.glyphs()));
        }
        return true;
    }

    /** Splits "3/12" into "3", "/" and "12". */
    private static List<String> tokens(String word) {
        return List.of(word.split("(?<=\\d)(?=\\D)|(?<=\\D)(?=\\d)"));
    }
}
