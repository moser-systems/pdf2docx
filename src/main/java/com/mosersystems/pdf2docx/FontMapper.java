package com.mosersystems.pdf2docx;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.fontbox.ttf.NamingTable;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDFontDescriptor;
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont;

/** Derives the font family and style a word processor understands from a PDF font. */
record FontMapper(String family, boolean bold, boolean italic) {

    /** Longest PostScript name the specification allows; longer ones would overflow the stack in the patterns below. */
    private static final int MAX_NAME_LENGTH = 127;
    private static final Pattern SUBSET = Pattern.compile("^[A-Z]{6}\\+");
    private static final Pattern BOLD = Pattern.compile("(?<!semi-?|demi-?|semi |demi )bold|(?<![a-z])bd(?![a-z])");
    private static final Pattern ITALIC = Pattern.compile("ital|oblique|(?<![a-z])it(?![a-z])");
    private static final Pattern STYLE_SUFFIX = Pattern.compile(
            "([-, ]*(Regular|Regu|Ital(?!ic)|(?<!New)Roman|Normal|(?<!Semi|Demi|Extra)Bold|Italic|Oblique|BoldMT|ItalicMT|BoldItalicMT|PSMT|MT|PS))+$");
    private static final Pattern CAMEL_CASE = Pattern.compile("(?<=[a-z])(?=[A-Z])");

    /** Names that the generic rules get wrong; the PDF standard fonts and their free clones map to their metric-compatible counterparts. */
    private static final Map<String, String> FAMILIES = Map.ofEntries(
            Map.entry("Helvetica", "Arial"),
            Map.entry("Times", "Times New Roman"),
            Map.entry("Courier", "Courier New"),
            Map.entry("DejaVuSans", "DejaVu Sans"),
            Map.entry("DejaVuSerif", "DejaVu Serif"),
            Map.entry("DejaVuSansMono", "DejaVu Sans Mono"),
            Map.entry("NimbusSanL", "Arial"),
            Map.entry("NimbusSans", "Arial"),
            Map.entry("NimbusRomNo9L", "Times New Roman"),
            Map.entry("NimbusRoman", "Times New Roman"),
            Map.entry("NimbusMonL", "Courier New"),
            Map.entry("NimbusMonoPS", "Courier New"),
            Map.entry("Liberation Sans", "Arial"),
            Map.entry("Liberation Serif", "Times New Roman"),
            Map.entry("Liberation Mono", "Courier New"));

    static FontMapper map(PDFont font) {
        PDFontDescriptor descriptor = font.getFontDescriptor();
        String family = descriptor == null ? null : descriptor.getFontFamily();
        if (family == null || family.isBlank()) {
            family = embeddedFamily(font);
        }
        FontMapper byName = map(font.getName() == null ? "" : font.getName(), family);
        if (descriptor == null) {
            return byName;
        }
        return new FontMapper(byName.family,
                byName.bold || descriptor.isForceBold() || descriptor.getFontWeight() >= 700,
                byName.italic || descriptor.isItalic());
    }

    /** {@code family} is the family recorded in the PDF, or null to derive it from the PostScript name. */
    static FontMapper map(String postScriptName, String family) {
        String name = SUBSET.matcher(postScriptName).replaceFirst("");
        name = name.substring(0, Math.min(name.length(), MAX_NAME_LENGTH));
        String style = name.replaceAll("(?<=[a-z])(?=[A-Z])", "-").toLowerCase(Locale.ROOT);
        if (family == null || family.isBlank()) {
            String base = STYLE_SUFFIX.matcher(name).replaceFirst("");
            family = base.isBlank() ? "Arial" : FAMILIES.getOrDefault(base, CAMEL_CASE.matcher(base).replaceAll(" ").replace('-', ' '));
        }
        return new FontMapper(FAMILIES.getOrDefault(family, family), BOLD.matcher(style).find(), ITALIC.matcher(style).find());
    }

    private static String embeddedFamily(PDFont font) {
        try {
            NamingTable names = font instanceof PDTrueTypeFont ttf && font.isEmbedded() ? ttf.getTrueTypeFont().getNaming() : null;
            return names == null ? null : names.getFontFamily();
        } catch (IOException e) {
            return null; // a damaged name table only costs the nicer name
        }
    }
}
