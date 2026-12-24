package com.mosersystems.pdf2docx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FontMapperTest {

    @ParameterizedTest
    @CsvSource({
            "ArialMT,Arial,false,false",
            "'Arial,BoldItalic',Arial,true,true",
            "ABCDEF+Arial-BoldMT,Arial,true,false",
            "TimesNewRomanPSMT,Times New Roman,false,false",
            "TimesNewRomanPS-BoldItalicMT,Times New Roman,true,true",
            "Times-Roman,Times New Roman,false,false",
            "Helvetica-Oblique,Arial,false,true",
            "Courier-Bold,Courier New,true,false",
            "BAAAAA+LiberationSans-Bold,Arial,true,false",
            "LiberationSerif-Italic,Times New Roman,false,true",
            "LiberationMono,Courier New,false,false",
            "DejaVuSansMono,DejaVu Sans Mono,false,false",
            "Calibri,Calibri,false,false",
            "Calibri-Light,Calibri Light,false,false",
            "SegoeUI-Semibold,Segoe UI Semibold,false,false",
            "Arial-Black,Arial Black,false,false",
            "TWYWUS+NimbusRomNo9L-ReguItal,Times New Roman,false,true",
            "NimbusSanL-Bold,Arial,true,false",
            "Merriweather,Merriweather,false,false",
            "Titillium,Titillium,false,false"})
    void mapsPostScriptNames(String name, String family, boolean bold, boolean italic) {
        assertEquals(new FontMapper(family, bold, italic), FontMapper.map(name, null));
    }

    @Test
    void mapsRecordedFamilies() {
        assertEquals(new FontMapper("Arial", true, false), FontMapper.map("LiberationSans-Bold", "Liberation Sans"));
    }

    @Test
    void survivesAbsurdlyLongNames() {
        assertTrue(FontMapper.map("Arial" + "BoldItalic".repeat(10_000), null).bold());
    }
}
