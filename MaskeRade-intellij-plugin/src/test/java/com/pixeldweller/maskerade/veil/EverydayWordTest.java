package com.pixeldweller.maskerade.veil;

import com.pixeldweller.maskerade.model.Term;
import com.pixeldweller.maskerade.model.TermKind;
import com.pixeldweller.maskerade.scan.CommonWords;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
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

    /** "item29198.example" is made of the everyday words "item" and "example", but the number makes it unique. */
    @Test
    void placeholdersWithDigitsAreNoEverydayWords() {
        var terms = List.of(Term.of("jdbc:h2:mem:test_mem", "item29198.example", TermKind.HOST));
        assertEquals(List.of(), TermValidator.everydayWordProblems(terms, CommonWords.builtIn()));
        assertTrue(TermValidator.onlyEverydayWords("item.example", CommonWords.builtIn()));
    }

    @Test
    void issuesNameTheTermToFixAndWhetherANewPlaceholderHelps() {
        var first = Term.of("Falkenrath", "Seewald", TermKind.COMPANY);
        var shared = Term.of("Kranich", "Seewald", TermKind.PROJECT);
        var twice = Term.of("falkenrath", "Lindgrund", TermKind.COMPANY);
        var everyday = Term.of("data", "Basalt", TermKind.OTHER);
        var issues = TermValidator.issues(List.of(first, shared, twice, everyday), CommonWords.builtIn());

        var sharedIssue = issues.stream().filter(i -> i.message().contains("share the placeholder")).findFirst().orElseThrow();
        assertSame(shared, sharedIssue.term(), "fixed at the later term of the pair");
        assertTrue(sharedIssue.newPlaceholderHelps());

        var twiceIssue = issues.stream().filter(i -> i.message().contains("in the list twice")).findFirst().orElseThrow();
        assertSame(twice, twiceIssue.term());
        assertFalse(twiceIssue.newPlaceholderHelps(), "another placeholder does not make a duplicate term unique");

        var everydayIssue = issues.stream().filter(i -> i.term() == everyday).findFirst().orElseThrow();
        assertFalse(everydayIssue.newPlaceholderHelps(), "the term itself is the everyday word");
        assertTrue(issues.stream().noneMatch(i -> i.term() == first), issues.toString());
    }

    @Test
    void madeUpNamesAreFine() {
        var terms = List.of(Term.of("Falkenrath Logistik", "Seewald Spedition", TermKind.COMPANY),
                Term.of("Kranich", "Reiher", TermKind.PROJECT));
        assertEquals(List.of(), TermValidator.everydayWordProblems(terms, CommonWords.builtIn()));
    }
}
