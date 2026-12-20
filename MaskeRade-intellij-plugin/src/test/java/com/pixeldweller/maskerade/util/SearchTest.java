package com.pixeldweller.maskerade.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchTest {

    @Test
    void caseAndSeparatorsDoNotCount() {
        assertTrue(Search.matches("falkenrath", "Falkenrath Logistik"));
        assertTrue(Search.matches("FALKENRATH LOG", "falkenrath-logistik.de"));
        assertTrue(Search.matches("falkenrath logistik", "FalkenrathLogistik"));
        assertTrue(Search.matches("jwess", "jwessling"));
        assertTrue(Search.matches("@falkenrath", "j.wessling@falkenrath-logistik.de"));
        assertTrue(Search.matches("10.20", "10.20.30.40"));
    }

    @Test
    void anyFieldCounts() {
        assertTrue(Search.matches("veiled", "Kranich", "Veiled", "PROJECT", ""));
        assertTrue(Search.matches("customer", "Brunhild Osterkamp", "Gesa Harms", "CUSTOMER", null));
        assertTrue(Search.matches("contract", "Kranich", "Reiher", "PROJECT", "external contract"));
        assertFalse(Search.matches("wessling", "Kranich", "Reiher", "PROJECT", ""));
    }

    @Test
    void emptyQueryMatchesEverything() {
        assertTrue(Search.matches("  ", "Kranich"));
    }
}
