package com.pixeldweller.maskerade.mirror;

import com.pixeldweller.maskerade.scan.Contracts;
import com.pixeldweller.maskerade.scan.SourceSplitter;
import com.pixeldweller.maskerade.util.Globs;
import com.pixeldweller.maskerade.util.TextCodec;
import com.pixeldweller.maskerade.veil.Collisions;
import com.pixeldweller.maskerade.veil.ResidueFinder;
import com.pixeldweller.maskerade.veil.VeilEngine;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Creates the pseudonymized mirror of a project: contents and paths veiled, every file checked for
 * {@code unveil(veil(x)) == x} byte for byte before it is written, binary files left out, agent guards written,
 * a fresh git repository with a "baseline" commit, and finally a residue search over the whole mirror.
 * The original is only read.
 */
public final class MirrorBuilder {

    /** Marker inside the mirror's .git: only such folders are ever cleared. */
    public static final String MARKER = "maskerade-mirror";
    /** Files written by MaskeRade into the mirror; ignored when unveiling. */
    public static final String GUARD_DIR = ".claude";

    private final Path original;
    private final Path mirror;
    private final VeilEngine engine;
    private final ResidueFinder residueFinder;
    private final MirrorOptions options;
    private BooleanSupplier cancelled = () -> false;
    private Consumer<String> progress = s -> {};
    private HandAdjustments adjustments = HandAdjustments.none();

    public MirrorBuilder(Path original, Path mirror, VeilEngine engine, ResidueFinder residueFinder, MirrorOptions options) {
        this.original = original.toAbsolutePath().normalize();
        this.mirror = mirror.toAbsolutePath().normalize();
        this.engine = engine;
        this.residueFinder = residueFinder;
        this.options = options;
    }

    public MirrorBuilder cancelledBy(BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        return this;
    }

    public MirrorBuilder progressTo(Consumer<String> progress) {
        this.progress = progress;
        return this;
    }

    /** The user's hand adjustments: applied again on {@link #build}, updated by {@link #fill} and {@link #keep}. */
    public MirrorBuilder handAdjustments(HandAdjustments adjustments) {
        this.adjustments = adjustments;
        return this;
    }

    public MirrorReport build() throws IOException {
        long started = System.currentTimeMillis();
        var report = new MirrorReport();
        report.mirrorPath = mirror.toString();
        checkLocations();
        progress.accept("Preparing " + mirror);
        prepareDirectory(mirror);

        var globs = options.globs();
        var skipped = new ArrayList<String>();
        var files = listFiles(original, globs, skipped);
        skipped.forEach(s -> report.warnings.add("left out — " + s));
        if (options.compact()) report.compactSkipped = listFiles(original, options.unveilGlobs()).size() - files.size();
        var veiledPaths = new HashMap<String, String>();
        int done = 0;
        for (var rel : files) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            progress.accept("Veiling " + (++done) + "/" + files.size());
            processFile(rel, report, veiledPaths, Mode.BUILD);
        }

        if (options.writeGuards()) writeGuards(report);
        // before the first commit: the pure veil of an adjusted file must never be part of the mirror's history
        if (!adjustments.isEmpty()) applyAdjustments(report);
        if (options.initGit()) {
            progress.accept("Creating the baseline commit");
            new Git(mirror).initWithBaseline();
        }
        if (!residueFinder.isEmpty()) {
            progress.accept("Searching the mirror for residues");
            findResidues(report);
        }
        report.millis = System.currentTimeMillis() - started;
        return report;
    }

    /**
     * How {@link #processFile} treats one file. BUILD: as when creating the mirror. DRY_RUN: the same checks, nothing
     * is written (to explain why a file is missing). FILL: written on explicit request — the size limit does not
     * apply and a binary file is copied unchanged.
     */
    enum Mode { BUILD, DRY_RUN, FILL }

    /**
     * Veils one file of the original into the mirror. Returns the veiled path when the file is (or, in a dry run,
     * would be) in the mirror; otherwise null, and the reason is in the report (too large, not readable,
     * not reversible, binary file left out).
     *
     * @param veiledPaths lower-case veiled path → original path of the files placed so far (clash check)
     */
    String processFile(String rel, MirrorReport report, Map<String, String> veiledPaths, Mode mode) throws IOException {
        byte[] bytes;
        try {
            long size = Files.size(original.resolve(rel));
            if (mode != Mode.FILL && options.tooLarge(size)) {
                report.tooLarge.add(new MirrorReport.TooLarge(rel, size));
                return null;
            }
            bytes = Files.readAllBytes(original.resolve(rel));
        } catch (IOException e) {
            // locked by another process, no permission, cloud placeholder … — leave it out, don't abort
            report.warnings.add("not readable, left out: " + rel + " (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
            return null;
        }
        var veiledPath = engine.veilPath(rel);
        if (!engine.unveilPath(veiledPath).equals(rel)) {
            report.irreversible.add(new MirrorReport.Irreversible(rel, "path does not unveil to itself: " + veiledPath));
            return null;
        }
        var previous = veiledPaths.putIfAbsent(veiledPath.toLowerCase(Locale.ROOT), rel);
        if (previous != null && !previous.equals(rel)) {
            report.irreversible.add(new MirrorReport.Irreversible(rel, "veiled path " + veiledPath + " clashes with " + previous));
            return null;
        }
        if (!veiledPath.equals(rel)) report.renamedPaths++;

        if (TextCodec.isBinary(rel, bytes)) {
            var hits = residueFinder.findInBytes(bytes);
            boolean copy = mode == Mode.FILL || options.copyBinaries() || options.releasedBinaries().contains(rel);
            if (copy && mode != Mode.DRY_RUN) write(mirror.resolve(veiledPath), bytes);
            report.binaries.add(new MirrorReport.BinaryFile(rel, bytes.length, copy, hits));
            return copy ? veiledPath : null;
        }
        var veiled = veilText(rel, bytes, report);
        if (veiled == null) return null;
        if (mode != Mode.DRY_RUN) write(mirror.resolve(veiledPath), veiled);
        report.textFiles++;
        return veiledPath;
    }

    /**
     * Veils the given files of the original into the existing mirror — files that are missing there (see
     * {@link MirrorCoverage}) — and adds them to the baseline, so that they do not count as the model's changes.
     * Changes the model made meanwhile stay as they are. Exclusions and the size limit do not apply here (the files
     * were chosen one by one), and binary files among them are copied unchanged.
     */
    public MirrorReport fill(List<String> files) throws IOException {
        long started = System.currentTimeMillis();
        var report = new MirrorReport();
        report.mirrorPath = mirror.toString();
        var git = new Git(mirror);
        if (!git.hasBaseline()) throw new IOException("No mirror baseline in " + mirror);
        // every path already in the mirror (baseline or created by the model) is taken: a filled file must not clash
        var veiledPaths = new HashMap<String, String>();
        for (var p : git.baselineBlobs().keySet()) veiledPaths.put(p.toLowerCase(Locale.ROOT), engine.unveilPath(p));
        for (var p : listFiles(mirror, options.unveilGlobs())) veiledPaths.putIfAbsent(p.toLowerCase(Locale.ROOT), engine.unveilPath(p));
        var written = new ArrayList<String>();
        int done = 0;
        for (var rel : files) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            progress.accept("Filling in " + (++done) + "/" + files.size());
            var veiledPath = engine.veilPath(rel);
            var taken = veiledPaths.get(veiledPath.toLowerCase(Locale.ROOT));
            if (taken != null || Files.exists(mirror.resolve(veiledPath))) {
                report.irreversible.add(new MirrorReport.Irreversible(rel, "the mirror already has " + veiledPath
                        + (taken != null && !taken.equals(rel) ? " (from " + taken + ")" : "") + " — left as it is"));
                continue;
            }
            var path = processFile(rel, report, veiledPaths, Mode.FILL);
            if (path != null) written.add(path);
        }
        if (!written.isEmpty()) {
            progress.accept("Adding " + written.size() + " file(s) to the baseline");
            if (!git.addToBaseline(written)) {
                report.warnings.add("The agent has committed in the mirror: the filled files are part of the baseline tag "
                        + "(\"Unveil Changes…\" ignores them), but git status in the mirror lists them as untracked.");
            }
            // a file removed by hand and filled in again is no longer removed
            boolean changed = false;
            for (var p : written) {
                if (adjustments.get(p) != null) {
                    adjustments.remove(p);
                    changed = true;
                }
            }
            if (changed) adjustments.save();
        }
        if (!residueFinder.isEmpty()) {
            progress.accept("Searching the filled files for residues");
            findResidues(report, written);
        }
        report.millis = System.currentTimeMillis() - started;
        return report;
    }

    // ── hand adjustments ────────────────────────────────────────────────────────

    /**
     * Keeps what the user changed in the mirror by hand: the working-tree state of these files (changed, added or
     * deleted) becomes the baseline, and the pure veil goes to {@link HandAdjustments} — out of the mirror, its git
     * history included. The adjustments are not unveiled into the original and "Refresh Baseline" applies them again.
     *
     * @param veiledPaths files of the mirror, relative, '/'-separated
     */
    public MirrorReport keep(List<String> veiledPaths) throws IOException {
        long started = System.currentTimeMillis();
        var report = new MirrorReport();
        report.mirrorPath = mirror.toString();
        var git = new Git(mirror);
        if (!git.hasBaseline()) throw new IOException("No mirror baseline in " + mirror);
        var baseline = new java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        baseline.putAll(git.baselineBlobs());
        var paths = new ArrayList<String>();
        for (var p : veiledPaths) {
            if (p.startsWith(GUARD_DIR + "/")) {
                report.warnings.add(p + ": MaskeRade's own guard files are written anew with every mirror — not kept");
                continue;
            }
            var file = mirror.resolve(p);
            byte[] kept = Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
            var prior = adjustments.get(p);
            byte[] veil;
            String originalPath;
            if (prior != null && prior.matches(baseline.get(p))) {
                veil = prior.veil();
                originalPath = prior.original();
            } else {
                var blob = baseline.get(p);
                veil = blob == null ? null : git.blob(blob);
                originalPath = engine.unveilPath(p);
            }
            adjustments.put(p, originalPath, veil, kept);
            paths.add(p);
            if (kept != null) {
                for (var hit : TextCodec.isBinary(p, kept) ? residueFinder.findInBytes(kept)
                        : residueFinder.findInText(TextCodec.decode(kept).text())) {
                    report.residues.add(new MirrorReport.Residue(p, hit));
                }
            }
        }
        // the store first: once the baseline moves, the pure veil exists nowhere else
        adjustments.save();
        progress.accept("Taking " + paths.size() + " file(s) into the baseline");
        if (!git.keepInBaseline(paths)) {
            report.warnings.add("The agent has committed in the mirror: its commits still carry the earlier versions in their "
                    + "history (git log -p). Unveil its changes and use \"Refresh Baseline\" to get rid of them.");
        }
        report.millis = System.currentTimeMillis() - started;
        return report;
    }

    /**
     * Applies the kept hand adjustments to the freshly veiled files, before anything is committed. An adjustment
     * that no longer fits — the original changed in the same place — leaves the file out of the mirror: what was
     * removed by hand must not come back unnoticed. The store is brought up to date with the new veil.
     */
    private void applyAdjustments(MirrorReport report) throws IOException {
        progress.accept("Applying " + adjustments.size() + " hand adjustment(s)");
        for (var a : adjustments.all()) {
            adjustments.remove(a.path());
            var path = engine.veilPath(a.original());
            var file = mirror.resolve(path);
            byte[] veil = Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
            switch (a.kind()) {
                case CHANGED -> {
                    if (veil == null) {
                        report.adjustments.add(a.original() + ": no longer in the mirror (deleted in the original or left "
                                + "out) — the hand adjustment is dropped");
                        continue;
                    }
                    var merged = Arrays.equals(veil, a.veil()) ? a.kept() : Merge3.merge(a.veil(), veil, a.kept());
                    if (merged == null) {
                        delete(file);
                        adjustments.put(path, a.original(), veil, null);
                        report.irreversible.add(new MirrorReport.Irreversible(a.original(), "your hand adjustment no longer "
                                + "fits — the original changed in the same place. Left out of the mirror so that nothing you "
                                + "removed comes back: fill it in (\"Missing Files…\"), adjust it again and keep it"));
                        continue;
                    }
                    write(file, merged);
                    adjustments.put(path, a.original(), veil, merged);
                    report.adjustmentsApplied++;
                }
                case REMOVED -> {
                    if (veil == null) continue; // gone from the original as well
                    delete(file);
                    adjustments.put(path, a.original(), veil, null);
                    report.adjustmentsApplied++;
                }
                case ADDED -> {
                    if (veil != null) {
                        report.adjustments.add(path + ": the original now has a file there — the file you added by hand "
                                + "is dropped");
                        continue;
                    }
                    write(file, a.kept());
                    adjustments.put(path, a.original(), null, a.kept());
                    report.adjustmentsApplied++;
                }
            }
        }
        adjustments.save();
    }

    /** Deletes a file of the mirror and the folders it leaves empty. */
    private void delete(Path file) throws IOException {
        Files.deleteIfExists(file);
        for (var dir = file.getParent(); dir != null && !dir.equals(mirror) && dir.startsWith(mirror); dir = dir.getParent()) {
            try (var s = Files.list(dir)) {
                if (s.findAny().isPresent()) break;
            }
            Files.delete(dir);
        }
    }

    /** Veils one text file; null (and an entry in the report) when it is not reversible byte for byte. */
    private byte[] veilText(String rel, byte[] bytes, MirrorReport report) {
        var decoded = TextCodec.decode(bytes);
        var text = decoded.text();
        var contracts = new ArrayList<MirrorReport.Contract>();
        var segments = SourceSplitter.split(rel, text);
        int[] count = {0};
        // each line is evaluated once, however many replacements it has — a minified file is one huge line, and
        // evaluating it again for every replacement made veiling quadratic
        var lineStarts = lineStarts(text);
        int[] cachedLine = {-1};
        Contracts.Line[] cached = {null};
        var veiled = engine.veil(text, r -> {
            count[0]++;
            if (SourceSplitter.inComment(segments, r.start())) return; // comments do not change behaviour
            int line = lineIndex(lineStarts, r.start());
            int lineStart = lineStarts[line];
            if (line != cachedLine[0]) {
                int lineEnd = line + 1 < lineStarts.length ? lineStarts[line + 1] - 1 : text.length();
                cached[0] = Contracts.line(rel, text.substring(lineStart, lineEnd));
                cachedLine[0] = line;
            }
            var reason = cached[0].reasonAt(r.start() - lineStart);
            if (reason != null) {
                contracts.add(new MirrorReport.Contract(rel, line + 1, r.from(), reason, isTest(rel)));
            }
        });
        var unveiled = engine.unveil(veiled);
        if (!unveiled.equals(text)) {
            report.irreversible.add(explainDifference(rel, text, unveiled));
            return null;
        }
        byte[] out;
        byte[] back;
        try {
            out = decoded.encode(veiled);
            back = decoded.encode(unveiled);
        } catch (CharacterCodingException e) {
            report.irreversible.add(new MirrorReport.Irreversible(rel, "a placeholder cannot be written in " + decoded.charset()));
            return null;
        }
        if (!Arrays.equals(back, bytes)) {
            report.irreversible.add(new MirrorReport.Irreversible(rel, "encoding does not round-trip (" + decoded.charset() + ")"));
            return null;
        }
        report.replacements += count[0];
        // one entry per line and reason is enough
        var seen = new HashSet<String>();
        for (var c : contracts) {
            if (seen.add(c.line() + "|" + c.reason())) report.contracts.add(c);
        }
        for (var hit : residueFinder.findEncoded(text)) report.encoded.add(new MirrorReport.Encoded(rel, hit));
        return out;
    }

    /**
     * Typical cause: a placeholder already occurs in the original (collision) — unveiling would turn it into the
     * real term. Names the placeholder, the term and the place; otherwise shows the first difference.
     */
    private MirrorReport.Irreversible explainDifference(String rel, String original, String roundTrip) {
        var collisions = Collisions.find(engine, rel, original);
        if (!collisions.isEmpty()) {
            var c = collisions.getFirst();
            long same = collisions.stream().filter(x -> x.found().equalsIgnoreCase(c.found())).count();
            var others = collisions.stream().map(x -> x.found().toLowerCase(Locale.ROOT)).distinct().count() - 1;
            return new MirrorReport.Irreversible(rel, "collision: \"" + c.found() + "\" already occurs in the original ("
                    + same + "×, first in line " + c.line() + ": " + c.snippet() + ") and is the placeholder of \""
                    + c.term().real + "\" — unveiling would turn it into \"" + c.term().real + "\""
                    + (others > 0 ? "; " + others + " more placeholder(s) collide in this file" : ""),
                    c.found().toLowerCase(Locale.ROOT));
        }
        int i = 0;
        while (i < original.length() && i < roundTrip.length() && original.charAt(i) == roundTrip.charAt(i)) i++;
        int line = TextCodec.lineOf(original, i);
        var was = TextCodec.snippet(original, i, Math.min(original.length(), i + 1));
        var became = TextCodec.snippet(roundTrip, i, Math.min(roundTrip.length(), i + 1));
        return new MirrorReport.Irreversible(rel, "line " + line + " does not unveil to itself: \"" + was + "\" would become \""
                + became + "\"");
    }

    /** Start offsets of the lines ('\n'-separated). */
    static int[] lineStarts(String text) {
        int n = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') n++;
        var starts = new int[n];
        int k = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') starts[k++] = i + 1;
        return starts;
    }

    /** 0-based line of an offset. */
    static int lineIndex(int[] lineStarts, int offset) {
        int pos = Arrays.binarySearch(lineStarts, offset);
        return pos >= 0 ? pos : -pos - 2;
    }

    private static boolean isTest(String rel) {
        var lower = rel.toLowerCase(Locale.ROOT);
        return lower.contains("/test/") || lower.startsWith("test/") || lower.contains("/tests/");
    }

    // ── guards for the agent ────────────────────────────────────────────────────

    private void writeGuards(MirrorReport report) throws IOException {
        var paths = new ArrayList<Path>();
        paths.add(original);
        paths.addAll(options.denyReadPaths());
        var deny = denyRules(paths, mirror, Path.of(System.getProperty("user.home")));
        var json = new StringBuilder("{\n  \"permissions\": {\n    \"deny\": [\n");
        for (int i = 0; i < deny.size(); i++) {
            json.append("      \"").append(jsonEscape(deny.get(i))).append('"').append(i < deny.size() - 1 ? ",\n" : "\n");
        }
        json.append("    ]\n  }\n}\n");
        var claudeMd = """
                # Working rules

                - Work only inside this folder. Do not read, list or search files outside of it.
                - Names in this project are placeholders and intentional — keep them as they are and use them
                  consistently in new code, comments and file names.
                """;
        var settings = mirror.resolve(GUARD_DIR).resolve("settings.json");
        var md = mirror.resolve(GUARD_DIR).resolve("CLAUDE.md");
        write(settings, json.toString().getBytes(StandardCharsets.UTF_8));
        write(md, claudeMd.getBytes(StandardCharsets.UTF_8));
        if (!residueFinder.findInText(json.toString()).isEmpty()) {
            report.warnings.add(GUARD_DIR + "/settings.json names a real term in a denied path. Claude Code does not send "
                    + "deny rules to the model, but the file itself is readable inside the mirror.");
        }
    }

    /**
     * Deny rules for the agent. When everything to protect lies in the home folder and the mirror does not
     * (default: C:\veiled), "~/**" covers it without naming the project or the user in a file the agent can read;
     * otherwise the paths are listed one by one.
     */
    static List<String> denyRules(List<Path> protect, Path mirror, Path home) {
        var h = home.toAbsolutePath().normalize();
        var m = mirror.toAbsolutePath().normalize();
        boolean homeCoversAll = !m.startsWith(h) && protect.stream().allMatch(p -> p.toAbsolutePath().normalize().startsWith(h));
        var rules = new ArrayList<String>();
        if (homeCoversAll) {
            rules.add("Read(~/**)");
            rules.add("Edit(~/**)");
            return rules;
        }
        for (var p : protect) {
            var rule = claudePath(p);
            rules.add("Read(" + rule + "/**)");
            rules.add("Edit(" + rule + "/**)");
        }
        return rules;
    }

    /** Claude Code permission paths: "//c/Users/x" on Windows, "//home/x" elsewhere. */
    static String claudePath(Path p) {
        var s = p.toAbsolutePath().normalize().toString().replace('\\', '/');
        if (s.length() >= 2 && s.charAt(1) == ':') s = "/" + Character.toLowerCase(s.charAt(0)) + s.substring(2);
        return "/" + s;
    }

    private static String jsonEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // ── residues ────────────────────────────────────────────────────────────────

    private void findResidues(MirrorReport report) throws IOException {
        findResidues(report, listFiles(mirror, new Globs(List.of(".git"))));
    }

    /** @param veiledPaths files of the mirror, relative */
    private void findResidues(MirrorReport report, List<String> veiledPaths) throws IOException {
        for (var rel : veiledPaths) {
            for (var hit : residueFinder.findInText(rel)) {
                report.residues.add(new MirrorReport.Residue(rel, new ResidueFinder.Hit(hit.term(), hit.needle(), hit.form(), 0,
                        "(path) " + hit.snippet())));
            }
            var bytes = Files.readAllBytes(mirror.resolve(rel));
            var hits = TextCodec.isBinary(rel, bytes) ? residueFinder.findInBytes(bytes)
                    : residueFinder.findInText(TextCodec.decode(bytes).text());
            for (var hit : hits) report.residues.add(new MirrorReport.Residue(rel, hit));
        }
    }

    // ── files ───────────────────────────────────────────────────────────────────

    private void checkLocations() throws IOException {
        if (!Files.isDirectory(original)) throw new IOException("Not a folder: " + original);
        if (mirror.startsWith(original)) throw new IOException("The mirror must not be inside the project: " + mirror);
        if (original.startsWith(mirror)) throw new IOException("The project must not be inside the mirror folder: " + mirror);
    }

    /** Clears a previous mirror; refuses folders that are neither empty nor a MaskeRade mirror. */
    static void prepareDirectory(Path dir) throws IOException {
        if (Files.exists(dir)) {
            boolean empty;
            try (var s = Files.list(dir)) {
                empty = s.findAny().isEmpty();
            }
            if (!empty && !Files.exists(dir.resolve(".git").resolve(MARKER))) {
                throw new IOException("Refusing to overwrite " + dir + ": it is not empty and not a MaskeRade mirror");
            }
            deleteContents(dir);
        }
        Files.createDirectories(dir);
    }

    public static void deleteMirror(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        if (!Files.exists(dir.resolve(".git").resolve(MARKER))) {
            throw new IOException("Refusing to delete " + dir + ": not a MaskeRade mirror");
        }
        deleteContents(dir);
        Files.delete(dir);
    }

    private static void deleteContents(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (var p : walk.sorted(Comparator.reverseOrder()).toList()) {
                if (p.equals(dir)) continue;
                var dos = Files.getFileAttributeView(p, DosFileAttributeView.class);
                if (dos != null) dos.setReadOnly(false); // git objects are read-only on Windows
                Files.delete(p);
            }
        }
    }

    /** '/'-separated relative paths of all files that are not excluded, sorted. */
    static List<String> listFiles(Path root, Globs globs) throws IOException {
        return listFiles(root, globs, new ArrayList<>());
    }

    /**
     * @param skipped collects files / folders that could not be visited and links that are not followed (they are
     *                left out, not fatal) — one self-explaining line each
     */
    static List<String> listFiles(Path root, Globs globs, List<String> skipped) throws IOException {
        var out = new ArrayList<String>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                if (file.equals(root)) return FileVisitResult.TERMINATE;
                skipped.add("not readable: " + rel(root, file) + " (" + e.getClass().getSimpleName() + ")");
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(root)) return FileVisitResult.CONTINUE;
                return globs.excludesDirectory(rel(root, dir)) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                var rel = rel(root, file);
                if (globs.excludes(rel)) return FileVisitResult.CONTINUE;
                if (attrs.isRegularFile()) out.add(rel);
                else skipped.add(linkKind(attrs) + ", not followed: " + rel);
                return FileVisitResult.CONTINUE;
            }
        });
        out.sort(null);
        return out;
    }

    static String linkKind(BasicFileAttributes attrs) {
        return attrs.isSymbolicLink() ? "symbolic link" : "not a regular file (junction, device …)";
    }

    static String rel(Path root, Path p) {
        return root.relativize(p).toString().replace('\\', '/');
    }

    private static void write(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Files.write(target, bytes);
    }
}
