package com.pixeldweller.maskerade.veil;

import com.pixeldweller.maskerade.model.Term;
import com.pixeldweller.maskerade.model.TermKind;
import com.pixeldweller.maskerade.scan.CommonWords;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** "it" → "org": replaced in every comment, and every "apache.org" in the original collides. */
class EverydayWordTest {

    @Test
    void everydayTermAndPlaceholderAreReported() {
        var problems = TermValidator.everydayWordProblems(List.of(Term.of("it", "org", TermKind.OTHER)), CommonWords.builtIn());
        assertEquals(2, problems.size(), problems.toString());
        assertTrue(problems.get(0).startsWith("\"it\" is an everyday word"), problems.toString());
        assertTrue(problems.get(1).startsWith("placeholder \"org\""), problems.toString());

        var pom = "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n";
        var engine = VeilEngine.of(List.of(Term.of("it", "org", TermKind.OTHER)), CommonWords.builtIn());
        assertEquals("<project xmlns=\"http://maven.apache.it/POM/4.0.0\">\n", engine.unveil(engine.veil(pom)), "the collision");
        assertEquals("org", Collisions.find(engine, "pom.xml", pom).getFirst().found());
    }

    @Test
    void madeUpNamesAreFine() {
        var terms = List.of(Term.of("Falkenrath Logistik", "Seewald Spedition", TermKind.COMPANY),
                Term.of("Kranich", "Reiher", TermKind.PROJECT));
        assertEquals(List.of(), TermValidator.everydayWordProblems(terms, CommonWords.builtIn()));
    }
}
