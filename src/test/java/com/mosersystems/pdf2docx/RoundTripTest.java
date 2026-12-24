package com.mosersystems.pdf2docx;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.mosersystems.pdf2docx.TextLine.Word;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Converts the fixtures to DOCX, lets LibreOffice turn them back into PDF and compares the word positions.
 * The results stay in target/roundtrip for a visual check. Skipped if soffice is not installed.
 */
class RoundTripTest {

    private static final Path FIXTURES = Path.of("src/test/resources");
    private static final Path RESULT = Path.of("target/roundtrip");
    private static final float TOLERANCE = 3;

    private record PlacedWord(int page, String text, float x, float y) {
    }

    @BeforeAll
    static void convertFixtures() throws Exception {
        assumeTrue(Stream.of(System.getenv("PATH").split(":")).anyMatch(p -> Files.isExecutable(Path.of(p, "soffice"))),
                "LibreOffice is not installed");
        Files.createDirectories(RESULT);
        List<String> command = new ArrayList<>(List.of("soffice", "-env:UserInstallation=" + RESULT.resolve("profile").toAbsolutePath().toUri(),
                "--headless", "--convert-to", "pdf", "--outdir", RESULT.toString()));
        try (Stream<Path> files = Files.list(FIXTURES)) {
            for (Path pdf : files.filter(f -> f.toString().endsWith(".pdf")).toList()) {
                Path docx = RESULT.resolve(pdf.getFileName().toString().replace(".pdf", ".docx"));
                Pdf2Docx.convert(pdf, docx);
                command.add(docx.toString());
            }
        }
        Process soffice = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(RESULT.resolve("soffice.log").toFile()).start();
        assertTrue(soffice.waitFor(2, TimeUnit.MINUTES), "LibreOffice did not finish");
        assertEquals(0, soffice.exitValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"brief", "rechnung", "offerte", "vertrag"})
    void keepsWordPositions(String name) throws IOException {
        List<PlacedWord> original = words(FIXTURES.resolve(name + ".pdf"));
        List<PlacedWord> remaining = new ArrayList<>(words(RESULT.resolve(name + ".pdf")));
        int pages = original.getLast().page();
        int actualPages = remaining.getLast().page();

        int inPlace = 0;
        List<String> missing = new ArrayList<>();
        List<String> moved = new ArrayList<>();
        for (PlacedWord word : original) {
            PlacedWord match = remaining.stream().filter(w -> w.text().equals(word.text()))
                    .min((a, b) -> Double.compare(distance(a, word), distance(b, word))).orElse(null);
            if (match == null) {
                missing.add(word.text());
                continue;
            }
            remaining.remove(match);
            if (distance(match, word) <= TOLERANCE) {
                inPlace++;
            } else {
                moved.add("%s p%d (%.1f, %.1f)".formatted(word.text(), word.page(), match.x() - word.x(), match.y() - word.y()));
            }
        }
        double share = 100.0 * inPlace / original.size();
        System.out.printf("%s: %.1f%% of %d words within %.0f pt%n", name, share, original.size(), TOLERANCE);
        assertAll(
                () -> assertEquals(pages, actualPages, "pages"),
                () -> assertEquals(List.of(), missing, "missing words"),
                () -> assertEquals(List.of(), remaining, "additional words"),
                () -> assertTrue(share >= 95, share + "% in place, moved: " + moved));
    }

    private static double distance(PlacedWord a, PlacedWord b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y()) + 1000 * Math.abs(a.page() - b.page());
    }

    private static List<PlacedWord> words(Path pdf) throws IOException {
        List<PlacedWord> words = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            PageExtractor extractor = new PageExtractor(document);
            for (int page = 0; page < document.getNumberOfPages(); page++) {
                for (TextLine line : TextLine.of(extractor.extract(page).glyphs())) {
                    for (Word word : line.words()) {
                        words.add(new PlacedWord(page + 1, word.text(), word.left(), word.glyphs().getFirst().y()));
                    }
                }
            }
        }
        return words;
    }
}
