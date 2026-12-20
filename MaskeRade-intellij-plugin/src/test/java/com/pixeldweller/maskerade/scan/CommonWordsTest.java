package com.pixeldweller.maskerade.scan;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Everyday German words in all their forms — for the scanner only. */
class CommonWordsTest {

    private final CommonWords scan = CommonWords.forScan(List.of());

    @Test
    void inflectedGermanFormsAreEveryday() {
        for (var word : List.of(
                "Beschreibung", "Beschreibungen", "Lieferungen", "Kundinnen", "neuen", "neuester", "schnellste",
                "schnellere", "Mitarbeitern", "Namens", "Tagen", "wird", "liefert", "lieferte", "geliefert",
                "gelieferten", "berechnet", "berechnete", "erstellt", "erstellten", "zugeordnet", "zugeordneten",
                "ausgeliefert", "ausliefern", "laufende", "verwendet", "geprüft", "Ansprechpartnerin")) {
            assertTrue(scan.test(word), word + " must count as everyday");
        }
    }

    @Test
    void umlautsWrittenOut() {
        for (var word : List.of("fuer", "Groesse", "Strasse", "Aenderungen", "ueberprueft", "Pruefung")) {
            assertTrue(scan.test(word), word + " must count as everyday");
        }
    }

    @Test
    void namesStayCandidates() {
        for (var word : List.of("Falkenrath", "Kranich", "Wessling", "Osterkamp", "Jorinde", "Brunhild",
                "Fischer", "Weber", "Bauer", "Mueller", "Schreiber", "Seewald")) {
            assertFalse(scan.test(word), word + " must not count as everyday");
        }
    }

    @Test
    void exceptionWordsAreInflectedToo() {
        var withException = CommonWords.forScan(List.of("Zwischenlager"));
        assertFalse(scan.test("Zwischenlagern"));
        assertTrue(withException.test("Zwischenlagern"));
    }

    @Test
    void veilingKeepsTheExactList() {
        // a word part of a term is only treated as everyday when it is listed exactly
        assertFalse(CommonWords.builtIn().test("Beschreibungen"));
        assertFalse(CommonWords.with(List.of()).test("gelieferten"));
        assertTrue(CommonWords.builtIn().test("Beschreibung"));
    }
}
