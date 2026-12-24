# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Java library (not an app) that converts PDF to editable DOCX close to the original layout. Pure Java 25, PDFBox 3 for
reading, POI for writing, no Spring. Maven coordinates: `com.moser-systems:pdf2docx`. The only public class is `Pdf2Docx`.

## Commands

```sh
mvn -B verify                              # what CI runs: compile, test, source + javadoc jars
mvn test -Dtest=Pdf2DocxTest               # functional tests, no LibreOffice needed
mvn test -Dtest=Pdf2DocxTest#detectsAlignment   # single test method
mvn test -Dtest=RoundTripTest              # layout accuracy, needs soffice, results in target/roundtrip
```

"Log4j API could not find a logging provider" in the output comes from POI and is harmless. The javadoc jar is part of the
default lifecycle, so broken javadoc on the public API fails `mvn verify`.

Releases: pushing a `v*` tag triggers `.github/workflows/release.yml`, which sets the version from the tag and runs
`mvn -P release deploy`. The `pom.xml` version stays at `-SNAPSHOT`.

## Architecture

`PageExtractor` → `PageContent` → `LayoutAnalyzer` → `Layout` → `DocxWriter`

- All positions are points with the origin at the top left of the upright page, y pointing down. `Glyph.y` is the baseline.
  Only `DocxWriter` converts to twips and EMU.
- `PageExtractor` runs two passes per page: `TextReader` (glyphs) and `GraphicsReader` (rules, fills, images). Whatever cannot
  become text, a rule, a fill or an image is a "drawing" and gets rendered as PNG **without** the editable text.
  `isEditable` decides this for text and has to be used by all three places that see glyphs.
- `TextLine` groups glyphs into words, segments (separated by wide gaps) and lines.
- `HeaderFooter` removes content that repeats on all pages (or on all but the first) before the bodies are analyzed. Page
  numbers become the marker characters `Layout.PAGE`/`PAGES`, which `DocxWriter` turns into fields.
- `LayoutAnalyzer.continues` decides whether two lines form one paragraph: only if the first word of the next line would not
  have fit on the previous one. Centered and right-aligned lines are never joined.
- `LayoutAnalyzer.blocks` is recursive: page → table cell → nested table. It removes the rules and fills it uses from the
  lists; the leftovers are rendered as pictures, so nothing disappears silently.
- `DocxWriter` tracks the absolute position in a `Cursor` and derives every distance from it, so rounding errors do not add up.
  Tables and pictures are preceded by invisible 1 pt paragraphs ("spacers").

## Keeping the line breaks of the PDF

One wrong break moves everything below it and can add a page, so three measures work together: `WRAP_RESERVE` and `WRAP_SLACK`
widen the wrap limit slightly, `LayoutAnalyzer.condense` tightens the character spacing of lines whose blanks were squeezed in
the PDF, and `DocxWriter.SLACK` leaves room at the end of each page.

## Word processor behavior the code relies on

- A line with exact height has its baseline at 80% of the height (`Paragraph.ASCENT`).
- Border thickness adds to the row height (`DocxWriter.thickness`).
- `compatibilityMode` must stay below 15, otherwise justified lines are squeezed and break differently.

These were verified with LibreOffice only, not with Microsoft Word.

## Testing conventions

- `TestPdf` builds small PDFs in memory; y is measured from the top.
- Fixtures in `src/test/resources` are fictional. The `.fodt` files are the sources of the PDFs:
  `soffice --headless --convert-to pdf *.fodt`.
- `RoundTripTest` only measures text. After layout changes also compare the pages visually, e.g. with
  `pdftoppm -r 70 -png target/roundtrip/brief.pdf /tmp/brief`; wrong font sizes, borders and pictures do not fail the test.
- The fixtures all come from LibreOffice. PDFs made with Typst and TeX exposed most of the bugs so far; PDFs from Word are untested.
- Do not lower the thresholds in `RoundTripTest` to make a change pass.

## POI pitfalls

- poi-ooxml-lite lacks some schema classes (e.g. `CTCompat`). If one is missing, write the XML with an `XmlCursor`.
- Header and footer paragraphs have to be created with `part.createParagraph()`, otherwise POI appends an empty one.
- `XWPFParagraph.isPageBreak()` returns false for a valid `<w:pageBreakBefore/>` without a value.
