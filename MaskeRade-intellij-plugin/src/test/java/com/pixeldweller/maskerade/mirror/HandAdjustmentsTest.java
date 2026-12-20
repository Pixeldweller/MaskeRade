package com.pixeldweller.maskerade.mirror;

import com.pixeldweller.maskerade.SampleFixture;
import com.pixeldweller.maskerade.util.Globs;
import com.pixeldweller.maskerade.util.Processes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Changes made in the mirror by hand become its baseline, leave no trace in its history and survive a refresh. */
class HandAdjustmentsTest {

    private static final String NOTES = "src/main/java/de/falkenrath/kranich/tour/Notes.java";
    private static final String TRACE = "TICKET-HH-4711";

    private Path work;
    private Path original;
    private Path mirror;
    private Path store;

    @BeforeEach
    void setUp() throws Exception {
        work = Files.createTempDirectory("maskerade-adjust");
        original = SampleFixture.copySample(work.resolve("original"));
        mirror = work.resolve("veiled").resolve("basalt-123");
        store = work.resolve("config").resolve("adjustments");
        Files.writeString(original.resolve(NOTES), notes("// see " + TRACE, "int a = 1;", "int b = 2;"));
        Files.createDirectories(original.resolve("docs"));
        Files.writeString(original.resolve("docs/internal.md"), "Runbook of the " + TRACE + " office\n");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (work != null) SampleFixture.deleteRecursively(work);
    }

    private static String notes(String comment, String a, String b) {
        return "package de.falkenrath.kranich.tour;\n\n" + comment + "\nclass Notes {\n    " + a + "\n\n\n    " + b + "\n}\n";
    }

    private static MirrorOptions options() {
        return new MirrorOptions(List.of(), false, Set.of(), List.of(), false, true, true, 256 * 1024);
    }

    private MirrorBuilder builder() throws Exception {
        return new MirrorBuilder(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), options())
                .handAdjustments(HandAdjustments.load(store));
    }

    private List<FileChange> changes() throws Exception {
        return new UnveilCollector(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), options())
                .handAdjustments(HandAdjustments.load(store)).collect();
    }

    // ── three-way merge ─────────────────────────────────────────────────────────

    @Test
    void mergeTakesBothSidesAndRefusesTouchingChanges() {
        var base = bytes("a\r\nb\r\nc\r\nd\r\ne\r\n");
        var ours = bytes("a\r\nB\r\nc\r\nd\r\ne\r\n");
        var theirs = bytes("a\r\nb\r\nc\r\nd\r\nE\r\nf\r\n");
        assertArrayEquals(bytes("a\r\nB\r\nc\r\nd\r\nE\r\nf\r\n"), Merge3.merge(base, ours, theirs));
        assertNull(Merge3.merge(base, ours, bytes("a\r\nb\r\nC\r\nd\r\ne\r\n")), "changes next to each other conflict");
        assertNull(Merge3.merge(base, ours, bytes("a\r\nX\r\nc\r\nd\r\ne\r\n")), "different changes of one line conflict");
        assertArrayEquals(ours, Merge3.merge(base, ours, ours), "the same change on both sides is no conflict");
        assertArrayEquals(bytes("x\na\nb\ny\n"), Merge3.merge(bytes("a\nb\n"), bytes("x\na\nb\n"), bytes("a\nb\ny\n")));
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // ── keep, unveil, compare, refresh ──────────────────────────────────────────

    @Test
    void handAdjustmentsBecomeTheBaselineAndSurviveARefresh() throws Exception {
        Assumptions.assumeTrue(Git.available(), "git is not installed");
        var engine = SampleFixture.engine();
        builder().build();
        var notes = engine.veilPath(NOTES);
        assertTrue(Files.readString(mirror.resolve(notes)).contains(TRACE));

        // by hand: a trace removed, a file removed, a file added
        Files.writeString(mirror.resolve(notes), Files.readString(mirror.resolve(notes)).replace("// see " + TRACE, "// see the ticket"));
        Files.delete(mirror.resolve("docs/internal.md"));
        Files.writeString(mirror.resolve("docs/mirror.md"), "Mirror notes\n");
        var mine = changes();
        assertEquals(3, mine.size(), mine.toString());
        assertTrue(git("log", "-p", "--all").out().contains(TRACE), "before: the agent could read the trace in the history");

        var kept = builder().keep(List.of(notes, "docs/internal.md", "docs/mirror.md"));
        assertTrue(kept.warnings.isEmpty(), kept.toText());
        assertEquals(List.of(), changes(), "kept adjustments are no changes");
        assertEquals("", git("status", "--porcelain").out().strip());
        assertNoTrace("after keeping");
        assertEquals(3, HandAdjustments.load(store).size());

        // the model changes the adjusted file: only its change is unveiled, the trace stays in the original
        Files.writeString(mirror.resolve(notes), Files.readString(mirror.resolve(notes)).replace("int b = 2;", "int b = 3;"));
        var model = changes();
        assertEquals(1, model.size(), model.toString());
        var change = model.getFirst();
        assertFalse(change.conflict(), change.toString());
        assertEquals(notes("// see " + TRACE, "int a = 1;", "int b = 3;"), new String(change.result, StandardCharsets.UTF_8));

        // the folder comparison shows the model's change only
        var diff = new FolderDiff(FolderDiff.Side.plain(original), new FolderDiff.Side(mirror, engine),
                Globs.withDefaults(List.of()), SampleFixture.residueFinder())
                .withAdjustmentsOnRight(HandAdjustments.load(store)).compare();
        // (logo.png: a binary file, not in the mirror)
        assertEquals(List.of(NOTES, "src/main/resources/logo.png"), diff.entries().stream().map(FolderDiff.Entry::path).toList());
        assertEquals(notes("// see " + TRACE, "int a = 1;", "int b = 3;"),
                new String(diff.entries().getFirst().right(), StandardCharsets.UTF_8));

        // the original changes elsewhere — the refresh applies the adjustments again, without any trace
        Files.writeString(original.resolve(NOTES), notes("// see " + TRACE, "int a = 5;", "int b = 2;"));
        var refreshed = builder().build();
        assertEquals(3, refreshed.adjustmentsApplied, refreshed.toText());
        assertEquals(notes("// see the ticket", "int a = 5;", "int b = 2;").replace("kranich", "reiher").replace("falkenrath", "seewald"),
                Files.readString(mirror.resolve(notes)));
        assertFalse(Files.exists(mirror.resolve("docs/internal.md")));
        assertTrue(Files.exists(mirror.resolve("docs/mirror.md")));
        assertEquals(List.of(), changes());
        assertNoTrace("after the refresh");

        // the original changes the adjusted line itself: the file stays out rather than bringing the trace back
        Files.writeString(original.resolve(NOTES), notes("// see " + TRACE + " and TICKET-HH-4712", "int a = 5;", "int b = 2;"));
        var conflicting = builder().build();
        assertFalse(Files.exists(mirror.resolve(notes)));
        assertTrue(conflicting.irreversible.stream().anyMatch(i -> i.path().equals(NOTES) && i.reason().contains("no longer fits")),
                conflicting.toText());
        assertNoTrace("after a refresh that does not fit");
        var coverage = new MirrorCoverage(original, mirror, engine, SampleFixture.residueFinder(), options())
                .handAdjustments(HandAdjustments.load(store)).analyze();
        assertTrue(coverage.missing().stream().anyMatch(e -> e.path().equals(NOTES)
                && e.status() == MirrorCoverage.Status.REMOVED_BY_HAND), coverage.toText());
        assertTrue(coverage.missing().stream().anyMatch(e -> e.path().equals("docs/internal.md")
                && e.status() == MirrorCoverage.Status.REMOVED_BY_HAND), coverage.toText());
    }

    /** Neither the files nor any object of the mirror's git hold the trace. */
    private void assertNoTrace(String when) throws Exception {
        for (var rel : MirrorBuilder.listFiles(mirror, new Globs(List.of(".git")))) {
            assertFalse(Files.readString(mirror.resolve(rel), StandardCharsets.ISO_8859_1).contains(TRACE), when + ": " + rel);
        }
        assertFalse(git("log", "-p", "--all").out().contains(TRACE), when + ": history");
        assertEquals("", git("fsck", "--unreachable", "--no-reflogs").out().strip(), when + ": unreachable objects");
        assertEquals("1", git("rev-list", "--all", "--count").out().strip(), when + ": one commit");
    }

    private Processes.Result git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        var empty = work.resolve("empty.gitconfig");
        if (!Files.exists(empty)) Files.writeString(empty, "");
        var result = Processes.run(mirror, command, Map.of("GIT_CONFIG_NOSYSTEM", "1", "GIT_CONFIG_GLOBAL", empty.toString()), 60);
        assertTrue(result.ok(), String.join(" ", args) + ": " + result.stderr());
        return result;
    }
}
