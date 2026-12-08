package com.pixeldweller.maskerade.veil;

import com.pixeldweller.maskerade.SampleFixture;
import com.pixeldweller.maskerade.model.Term;
import com.pixeldweller.maskerade.model.TermKind;
import com.pixeldweller.maskerade.scan.CommonWords;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnippetVeilerTest {

    @Test
    void singleClassIsVeiledWithPathMarksAndChecks() throws Exception {
        var rel = "src/main/java/de/falkenrath/kranich/tour/FalkenrathTourPlanner.java";
        var text = Files.readString(SampleFixture.sampleRoot().resolve(rel));
        var r = SnippetVeiler.veil(SampleFixture.engine(), SampleFixture.residueFinder(), text, rel);

        assertEquals("src/main/java/de/seewald/reiher/tour/SeewaldTourPlanner.java", r.path());
        assertTrue(r.text().contains("class SeewaldTourPlanner"), r.text());
        assertFalse(r.text().toLowerCase().contains("falkenrath"));
        assertTrue(r.reversible());
        assertTrue(r.residues().isEmpty(), r.residues().toString());
        assertFalse(r.marks().isEmpty());
        // every mark points at its placeholder in the veiled text
        for (var m : r.marks()) assertEquals(m.to(), r.text().substring(m.start(), m.end()));
        assertEquals(r.marks().size(), r.counts().values().stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    void selectionWithoutPathAndCollisionIsReported() {
        var engine = VeilEngine.of(List.of(Term.of("Falkenrath", "Nordwind", TermKind.COMPANY)), CommonWords.builtIn());
        var finder = new ResidueFinder(engine.terms(), CommonWords.builtIn());
        var r = SnippetVeiler.veil(engine, finder, "// Falkenrath, not Nordwind\nvar NORDWIND = 1;", null);
        assertNull(r.path());
        assertFalse(r.reversible());
        assertEquals(1, r.counts().get("Falkenrath → Nordwind"));
    }
}
