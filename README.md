# pdf2docx

Converts PDF documents to **editable** DOCX files in Java, staying as close as possible to the original layout and fonts.
Pure Java, no native tools, no Office installation. Based on [Apache PDFBox](https://pdfbox.apache.org) and
[Apache POI](https://poi.apache.org).

Text becomes real paragraphs, tables become real tables, and repeated page headers and footers become Word headers and
footers. The focus is on business documents: letters, invoices, quotes and contracts.

Not related to the Python project of the same name.

## Requirements

Java 25

## Installation

```xml
<dependency>
    <groupId>com.moser-systems</groupId>
    <artifactId>pdf2docx</artifactId>
    <version>0.1.1</version>
</dependency>
```

## Usage

```java
Pdf2Docx.convert(Path.of("invoice.pdf"), Path.of("invoice.docx"));

Pdf2Docx.convert(inputStream, outputStream); // closes neither stream
```

Damaged files cause an `IOException`, password-protected ones PDFBox's `InvalidPasswordException`. The target is only
written if the conversion succeeds.

## What is converted

| PDF | DOCX |
|---|---|
| Text | Paragraphs with font, size, color, bold, italic, underline, strikethrough, super- and subscript |
| Alignment and spacing | Left, right, centered, justified, indents, line spacing, distances between paragraphs |
| List items | Paragraphs with hanging indent (the marker stays text) |
| Hyphenated words | Soft hyphens that disappear when the text is edited |
| Tables with lines | Tables with borders, shading and merged cells |
| Tables without vertical lines | Tables, if at least two consecutive rows line up; otherwise tab stops |
| Repeated page headers and footers | Header and footer with page number fields, optionally with a different first page |
| Images | Images (JPEG data is kept as is) |
| Vector graphics, gradients, rotated text | PNG images with 300 dpi |
| Form fields | Their values as text |

## Limitations

- **Fonts are referenced, not embedded.** If a font is not installed, the word processor replaces it, and lines may break
  differently.
- No OCR: scanned pages are kept as images.
- Text in several columns that continues from one column to the next is not supported.
- Links, bookmarks, footnotes and right-to-left scripts are not converted.
- A paragraph that continues on the next page becomes two paragraphs.
- The files use the layout rules of Word 2010 on purpose, so Word shows "Compatibility Mode" in the title bar. Newer rules
  squeeze the blanks in justified text, which would move the line breaks.
- A PDF crafted to exhaust the memory can still do so. Convert files from unknown sources in a separate process with limited
  memory and time.

## Accuracy

`RoundTripTest` converts sample documents to DOCX, lets LibreOffice turn them back into PDF and compares the position of every
word. Requirements: same number of pages, no word lost or added, at least 95% of the words within 3 pt.

| Sample | Words within 3 pt |
|---|---|
| Letter | 100% |
| Invoice, table with lines | 100% |
| Quote, table without lines | 100% |
| Contract, 3 pages | 98.4% |

The samples were created with LibreOffice and use fonts that are installed. Other PDF producers and missing fonts give lower
values. Rendering in Microsoft Word is not covered by the tests.

## License

[Apache License 2.0](LICENSE)
