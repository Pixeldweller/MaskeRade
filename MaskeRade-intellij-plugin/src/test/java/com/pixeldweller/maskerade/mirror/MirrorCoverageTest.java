package com.pixeldweller.maskerade.mirror;

import com.pixeldweller.maskerade.SampleFixture;
import com.pixeldweller.maskerade.util.Globs;
import com.pixeldweller.maskerade.util.Processes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Why files are missing from the mirror, and filling them in afterwards without touching the model's changes. */
class MirrorCoverageTest {

    private static final String BUILD_PKG = "src/main/java/de/falkenrath/kranich/build";

    private Path work;
    private Path original;
    private Path mirror;

    @BeforeEach
    void setUp() throws Exception {
        Assumptions.assumeTrue(Git.available(), "git is not installed");
        work = Files.createTempDirectory("maskerade-coverage");
        original = SampleFixture.copySample(work.resolve("original"));
        mirror = work.resolve("veiled").resolve("basalt-123");
        // a source package named "build" — the default exclusion "build" matches any path segment
        Files.createDirectories(original.resolve(BUILD_PKG));
        Files.writeString(original.resolve(BUILD_PKG + "/BuildInfo.java"),
                "package de.falkenrath.kranich.build;\n\n/** Kranich build info. */\npublic class BuildInfo {}\n");
        Files.writeString(original.resolve(BUILD_PKG + "/Version.java"),
                "package de.falkenrath.kranich.build;\n\npublic class Version {}\n");
        Files.createDirectories(original.resolve(".idea"));
        Files.writeString(original.resolve(".idea/workspace.xml"), "<project/>\n");
        Files.writeString(original.resolve("src/main/resources/dump.sql"), "x".repeat(300 * 1024) + "\n");
        // a placeholder that already occurs in the original: cannot be veiled reversibly
        Files.writeString(original.resolve("src/main/resources/collision.txt"), "Seewald Spedition is a competitor\n");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (work != null) SampleFixture.deleteRecursively(work);
    }

    private static MirrorOptions options(List<String> excludes) {
        return new MirrorOptions(excludes, false, Set.of(), List.of(), false, true, true, 256 * 1024);
    }

    private MirrorCoverage coverage(MirrorOptions options) {
        return new MirrorCoverage(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), options);
    }

    private static MirrorCoverage.Entry entry(MirrorCoverage.Result r, String path) {
        return r.missing().stream().filter(e -> e.path().equals(path)).findFirst()
                .orElseThrow(() -> new AssertionError(path + " not reported:\n" + r.toText()));
    }

    @Test
    void everyMissingFileHasItsReason() throws Exception {
        var options = options(List.of());
        new MirrorBuilder(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), options).build();
        // after the build: a new file in the original, and the agent deletes one in the mirror
        Files.writeString(original.resolve("src/main/java/de/falkenrath/kranich/tour/Detour.java"),
                "package de.falkenrath.kranich.tour;\n\nclass Detour {}\n");
        Files.delete(mirror.resolve("src/main/java/de/seewald/reiher/weather/Wind.java"));

        var r = coverage(options).analyze();
        assertEquals(r.originalFiles(), r.inMirror() + r.missingFiles(), r.toText());

        var build = entry(r, BUILD_PKG);
        assertEquals(MirrorCoverage.Status.EXCLUDED, build.status());
        assertTrue(build.folder());
        assertEquals(2, build.files());
        assertTrue(build.reason().contains("default exclusion \"build\""), build.reason());
        assertTrue(MirrorCoverage.fillable(build));

        assertEquals(MirrorCoverage.Status.EXCLUDED, entry(r, ".idea").status());
        assertEquals(MirrorCoverage.Status.BINARY, entry(r, "src/main/resources/logo.png").status());
        assertTrue(entry(r, "src/main/resources/logo.png").detail().contains("CONTAINS real terms"));
        assertEquals(MirrorCoverage.Status.TOO_LARGE, entry(r, "src/main/resources/dump.sql").status());
        var collision = entry(r, "src/main/resources/collision.txt");
        assertEquals(MirrorCoverage.Status.NOT_REVERSIBLE, collision.status());
        assertEquals("collision: placeholder \"seewald spedition\" already occurs in the original", collision.reason());
        assertTrue(collision.detail().contains("is the placeholder of \"Falkenrath Logistik\""), collision.detail());
        assertFalse(MirrorCoverage.fillable(collision));
        assertEquals(MirrorCoverage.Status.NEW, entry(r, "src/main/java/de/falkenrath/kranich/tour/Detour.java").status());
        assertEquals(MirrorCoverage.Status.DELETED_IN_MIRROR,
                entry(r, "src/main/java/de/falkenrath/kranich/weather/Wind.java").status());
        assertTrue(r.byReason().get(MirrorCoverage.Status.EXCLUDED).containsKey("default exclusion \"build\""), r.toText());
    }

    @Test
    void fillingInKeepsTheModelsChanges() throws Exception {
        var options = options(List.of());
        new MirrorBuilder(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), options).build();
        Files.writeString(original.resolve("src/main/java/de/falkenrath/kranich/tour/Detour.java"),
                "package de.falkenrath.kranich.tour;\n\n/** Kranich detour. */\nclass Detour {}\n");
        // the agent has been at work: a change, staged even
        var route = mirror.resolve("src/main/java/de/seewald/reiher/tour/Route.java");
        Files.writeString(route, Files.readString(route) + "// a change by the model\n");
        git("add", "src/main/java/de/seewald/reiher/tour/Route.java");

        var before = coverage(options).analyze();
        var chosen = List.of(entry(before, BUILD_PKG), entry(before, "src/main/java/de/falkenrath/kranich/tour/Detour.java"),
                entry(before, "src/main/resources/logo.png"));
        var rules = MirrorCoverage.includeRules(chosen);
        assertEquals(List.of("!" + BUILD_PKG), rules);

        var withRules = options(rules);
        var fresh = coverage(withRules).analyze();
        var files = MirrorCoverage.filesToFill(fresh, chosen.stream().map(MirrorCoverage.Entry::path).toList());
        assertEquals(List.of(BUILD_PKG + "/BuildInfo.java", BUILD_PKG + "/Version.java",
                "src/main/java/de/falkenrath/kranich/tour/Detour.java", "src/main/resources/logo.png"), files);

        var report = new MirrorBuilder(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), withRules).fill(files);
        assertTrue(report.irreversible.isEmpty(), report.toText());
        assertTrue(report.warnings.isEmpty(), report.toText());
        assertTrue(Files.readString(mirror.resolve("src/main/java/de/seewald/reiher/build/BuildInfo.java")).contains("Reiher build info"));
        assertTrue(Files.exists(mirror.resolve("src/main/resources/logo.png")), "a chosen binary file is copied unchanged");
        assertTrue(report.residues.stream().anyMatch(res -> res.path().endsWith("logo.png")), "and its real terms are reported");

        // the model's change is still the only change; the filled files are part of the baseline
        var changes = new UnveilCollector(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), withRules).collect();
        assertEquals(List.of("src/main/java/de/falkenrath/kranich/tour/Route.java"), changes.stream().map(c -> c.path).toList());
        var status = git("status", "--porcelain").out();
        assertEquals("M  src/main/java/de/seewald/reiher/tour/Route.java", status.strip(), "staging kept, nothing untracked");

        var after = coverage(withRules).analyze();
        assertTrue(after.missing().stream().noneMatch(e -> e.path().startsWith(BUILD_PKG)), after.toText());
        // filling again does not overwrite what is there
        var again = new MirrorBuilder(original, mirror, SampleFixture.engine(), SampleFixture.residueFinder(), withRules)
                .fill(List.of("src/main/java/de/falkenrath/kranich/tour/Route.java"));
        assertTrue(again.irreversible.getFirst().reason().contains("already has"), again.toText());
        assertTrue(Files.readString(route).contains("a change by the model"));
    }

    @Test
    void anIncludeRuleTakesBackWhatTheDefaultsExclude() {
        var globs = Globs.withDefaults(List.of("!" + BUILD_PKG, "!target/generated-sources/api"));
        assertFalse(globs.excludes(BUILD_PKG + "/BuildInfo.java"));
        assertTrue(globs.excludes("build/classes/A.class"));
        assertFalse(globs.excludesDirectory("target"), "the walk must go in to reach the included folder");
        assertTrue(globs.excludesDirectory("node_modules"));
        assertFalse(globs.excludes("target/generated-sources/api/Client.java"));
        assertTrue(globs.excludes("target/classes/A.class"));
        assertNull(Globs.withDefaults(List.of()).explain("src/main/java/A.java"));
        assertEquals(Globs.Source.DEFAULT, Globs.withDefaults(List.of()).explain("a/out/b.txt").source());
        assertEquals(Globs.Source.SETTINGS, Globs.withDefaults(List.of("docs/**")).explain("docs/x.md").source());
        assertEquals(Globs.Source.COMPACT, Globs.withDefaults(List.of(), true).explain(".github/ci.yml").source());
    }

    private Processes.Result git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        var empty = work.resolve("empty.gitconfig");
        if (!Files.exists(empty)) Files.writeString(empty, "");
        var result = Processes.run(mirror, command, Map.of("GIT_CONFIG_NOSYSTEM", "1", "GIT_CONFIG_GLOBAL", empty.toString()), 60);
        assertTrue(result.ok(), result.stderr());
        return result;
    }
}
