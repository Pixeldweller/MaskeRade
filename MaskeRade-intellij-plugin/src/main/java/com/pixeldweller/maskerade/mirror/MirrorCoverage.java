package com.pixeldweller.maskerade.mirror;

import com.pixeldweller.maskerade.util.Globs;
import com.pixeldweller.maskerade.veil.ResidueFinder;
import com.pixeldweller.maskerade.veil.VeilEngine;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The delta between the original and its mirror: every file of the original that is not in the mirror, each with
 * the reason — excluded (by which rule), binary, too large, not reversible, not readable, a link, deleted in the
 * mirror, or new since the mirror was built. The reasons come from the same checks {@link MirrorBuilder} makes
 * (a dry run), so they are exactly why the file is missing. Some of them can be filled in afterwards with
 * {@link MirrorBuilder#fill}.
 */
public final class MirrorCoverage {

    public enum Status {
        NEW("not in the mirror yet", true),
        REMOVED_BY_HAND("removed from the mirror by hand", true),
        EXCLUDED("excluded", true),
        BINARY("binary file, not copied", true),
        TOO_LARGE("larger than the size limit", true),
        NOT_REVERSIBLE("not reversible", false),
        NOT_READABLE("not readable", false),
        LINK("link, not followed", false),
        DELETED_IN_MIRROR("deleted in the mirror", false);

        public final String label;
        /** Can be filled into the mirror (excluded: after a '!' rule takes it back in). */
        public final boolean fillable;

        Status(String label, boolean fillable) {
            this.label = label;
            this.fillable = fillable;
        }
    }

    /**
     * One missing file, or a whole excluded folder ({@code files} > 1, {@code folder} true).
     *
     * @param reason short and shared by many entries (e.g. the exclusion rule) — for the summary
     * @param detail what exactly happened to this file and what helps
     */
    public record Entry(String path, Status status, String reason, String detail, int files, boolean folder) {}

    public record Result(int originalFiles, int inMirror, List<Entry> missing, boolean hasBaseline) {
        public int missingFiles() {
            return missing.stream().mapToInt(Entry::files).sum();
        }

        /** status → reason → number of files, largest first. */
        public Map<Status, Map<String, Integer>> byReason() {
            var out = new EnumMap<Status, Map<String, Integer>>(Status.class);
            for (var e : missing) out.computeIfAbsent(e.status, s -> new HashMap<>()).merge(e.reason, e.files, Integer::sum);
            var sorted = new EnumMap<Status, Map<String, Integer>>(Status.class);
            out.forEach((status, reasons) -> {
                var m = new LinkedHashMap<String, Integer>();
                reasons.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                        .forEach(r -> m.put(r.getKey(), r.getValue()));
                sorted.put(status, m);
            });
            return sorted;
        }

        public String summary() {
            return originalFiles + " files in the original, " + inMirror + " in the mirror, " + missingFiles() + " missing";
        }

        /** Plain text: the summary by reason, then every missing file. Contains real names — not for the mirror. */
        public String toText() {
            var sb = new StringBuilder(summary()).append('\n');
            if (!hasBaseline) sb.append("(the mirror has no git baseline — files deleted in the mirror cannot be told apart)\n");
            var reasons = byReason();
            for (var e : reasons.entrySet()) {
                int sum = e.getValue().values().stream().mapToInt(Integer::intValue).sum();
                sb.append("\n").append(e.getKey().label).append(": ").append(sum).append('\n');
                e.getValue().forEach((reason, n) -> sb.append(String.format("  %6d  %s%n", n, reason)));
            }
            sb.append("\nMissing files\n");
            for (var e : missing) {
                sb.append("  [").append(e.status.label).append("] ").append(e.path).append(e.folder ? "/  (" + e.files + " files)" : "")
                        .append("  — ").append(e.detail).append('\n');
            }
            return sb.toString();
        }
    }

    private final Path original;
    private final Path mirror;
    private final VeilEngine engine;
    private final ResidueFinder residueFinder;
    private final MirrorOptions options;
    private BooleanSupplier cancelled = () -> false;
    private Consumer<String> progress = s -> {};

    public MirrorCoverage(Path original, Path mirror, VeilEngine engine, ResidueFinder residueFinder, MirrorOptions options) {
        this.original = original.toAbsolutePath().normalize();
        this.mirror = mirror.toAbsolutePath().normalize();
        this.engine = engine;
        this.residueFinder = residueFinder;
        this.options = options;
    }

    public MirrorCoverage cancelledBy(BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        return this;
    }

    public MirrorCoverage progressTo(Consumer<String> progress) {
        this.progress = progress;
        return this;
    }

    /** Files the user removed from the mirror by hand are reported as such. */
    public MirrorCoverage handAdjustments(HandAdjustments adjustments) {
        this.adjustments = adjustments;
        return this;
    }

    private HandAdjustments adjustments = HandAdjustments.none();

    public Result analyze() throws IOException {
        progress.accept("Listing the original");
        var globs = options.globs();
        var missing = new ArrayList<Entry>();
        var candidates = new ArrayList<String>();
        int[] total = {0};
        Files.walkFileTree(original, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (cancelled.getAsBoolean()) throw new CancellationException();
                if (dir.equals(original)) return FileVisitResult.CONTINUE;
                var rel = MirrorBuilder.rel(original, dir);
                if (!globs.excludesDirectory(rel)) return FileVisitResult.CONTINUE;
                int n = countFiles(dir);
                total[0] += n;
                if (n > 0) missing.add(excluded(rel, globs.explain(rel), n, true));
                return FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                total[0]++;
                var rel = MirrorBuilder.rel(original, file);
                var match = globs.explain(rel);
                if (match != null) {
                    missing.add(excluded(rel, match, 1, false));
                } else if (!attrs.isRegularFile()) {
                    missing.add(new Entry(rel, Status.LINK, MirrorBuilder.linkKind(attrs),
                            MirrorBuilder.linkKind(attrs) + " — the mirror never follows links; copy the target into the project "
                                    + "if the agent needs it", 1, false));
                } else {
                    candidates.add(rel);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                if (file.equals(original)) return FileVisitResult.TERMINATE;
                total[0]++;
                missing.add(new Entry(MirrorBuilder.rel(original, file), Status.NOT_READABLE, e.getClass().getSimpleName(),
                        "could not be listed (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")", 1, false));
                return FileVisitResult.CONTINUE;
            }
        });

        var git = new Git(mirror);
        boolean hasBaseline = git.hasBaseline();
        var baseline = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        if (hasBaseline) baseline.addAll(git.baselineBlobs().keySet());

        // first the files that are there: their veiled paths are taken (as in the build, a later file clashes)
        var veiledPaths = new HashMap<String, String>();
        var absent = new ArrayList<String>();
        int inMirror = 0;
        for (var rel : candidates) {
            var veiledPath = engine.veilPath(rel);
            if (Files.isRegularFile(mirror.resolve(veiledPath))) {
                inMirror++;
                veiledPaths.putIfAbsent(veiledPath.toLowerCase(Locale.ROOT), rel);
            } else {
                absent.add(rel);
            }
        }

        var builder = new MirrorBuilder(original, mirror, engine, residueFinder, options);
        int done = 0;
        for (var rel : absent) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            progress.accept("Checking missing file " + (++done) + "/" + absent.size());
            var veiledPath = engine.veilPath(rel);
            var adjustment = adjustments.get(veiledPath);
            if (adjustment != null && adjustment.kind() == HandAdjustments.Kind.REMOVED) {
                missing.add(new Entry(rel, Status.REMOVED_BY_HAND, "removed by hand and kept",
                        "you removed " + veiledPath + " from the mirror and kept that (\"Keep in Mirror\"), or your hand "
                                + "adjustment of it no longer fitted on the last \"Refresh Baseline\" (see its report). Fill it "
                                + "in to bring back the plain veiled version — then adjust it again and keep it", 1, false));
                continue;
            }
            if (baseline.contains(veiledPath)) {
                missing.add(new Entry(rel, Status.DELETED_IN_MIRROR, "in the baseline, deleted since",
                        "was in the mirror (" + veiledPath + ") and has been deleted there since — by the agent? It shows up in "
                                + "\"Unveil Changes…\"; \"Refresh Baseline\" brings it back", 1, false));
                continue;
            }
            missing.add(diagnose(builder, rel, veiledPaths));
        }
        missing.sort(Comparator.comparing(Entry::path, String.CASE_INSENSITIVE_ORDER));
        return new Result(total[0], inMirror, missing, hasBaseline);
    }

    /** Runs the mirror's checks on one file without writing anything and turns the outcome into an entry. */
    private Entry diagnose(MirrorBuilder builder, String rel, Map<String, String> veiledPaths) throws IOException {
        var report = new MirrorReport();
        var placed = builder.processFile(rel, report, veiledPaths, MirrorBuilder.Mode.DRY_RUN);
        if (!report.tooLarge.isEmpty()) {
            long kb = report.tooLarge.getFirst().size() / 1024;
            return new Entry(rel, Status.TOO_LARGE, "larger than " + options.maxFileSize() / 1024 + " KB",
                    kb + " KB — raise \"Skip files larger than\" in the settings, or fill it in anyway", 1, false);
        }
        if (!report.irreversible.isEmpty()) {
            var irreversible = report.irreversible.getFirst();
            var reason = irreversible.reason();
            var shortReason = irreversible.placeholder() != null
                    ? "collision: placeholder \"" + irreversible.placeholder() + "\" already occurs in the original"
                    : reason.contains("clashes") ? "veiled path clashes with another file"
                    : reason.startsWith("path") ? "path does not unveil to itself"
                    : reason.contains("collision") ? "content does not unveil to itself (collision)"
                    : reason.contains("cannot be written") ? "placeholder not representable in the file's encoding"
                    : reason.contains("encoding") ? "encoding does not round-trip" : "not reversible";
            return new Entry(rel, Status.NOT_REVERSIBLE, shortReason, reason
                    + (irreversible.placeholder() != null
                    ? " — give that term a placeholder that does not occur in the original (\"Suggest Placeholder\"), then "
                    + "\"Refresh Baseline\""
                    : " — fix the veil list (an ambiguous spelling?), then \"Refresh Baseline\""), 1, false);
        }
        if (!report.warnings.isEmpty()) {
            return new Entry(rel, Status.NOT_READABLE, "not readable", report.warnings.getFirst()
                    + " — locked by another program, no permission or a cloud placeholder (OneDrive)?", 1, false);
        }
        if (placed == null && !report.binaries.isEmpty()) {
            var b = report.binaries.getFirst();
            var hits = b.hits().isEmpty() ? "" : " — CONTAINS real terms: " + String.join(", ",
                    b.hits().stream().map(h -> h.term().real).distinct().toList()) + ", it would be copied unchanged";
            int dot = rel.lastIndexOf('.');
            var ext = dot > rel.lastIndexOf('/') ? rel.substring(dot).toLowerCase(Locale.ROOT) : "(no extension)";
            return new Entry(rel, Status.BINARY, ext, b.size() + " bytes, binary files are only listed" + hits, 1, false);
        }
        return new Entry(rel, Status.NEW, "not in the mirror's baseline",
                "passes every check — created after the mirror was built, the build was cancelled, or the veil list "
                        + "changed since (then the veiled path differs: \"Refresh Baseline\")", 1, false);
    }

    private static Entry excluded(String rel, Globs.Match match, int files, boolean folder) {
        var reason = match == null ? "excluded" : match.toString();
        String hint;
        if (match != null && match.source() == Globs.Source.COMPACT) {
            hint = "turn off \"Compact mirror\" in the settings, or add \"!" + rel + "\" to the exclusions";
        } else if (neverMirrored(rel)) {
            hint = "version control data / the agent's folder — never mirrored (the mirror has its own .git and .claude)";
        } else {
            hint = "add \"!" + rel + "\" to the exclusions in the settings to take it back in (\"Fill In\" does that)";
        }
        return new Entry(rel, Status.EXCLUDED, reason, reason + " — " + hint, files, folder);
    }

    private int countFiles(Path dir) {
        int[] n = {0};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    n[0]++;
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    n[0]++;
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            // counted what could be counted
        }
        return n[0];
    }

    /** The '!' rules that take the chosen excluded files / folders back in (to be added to the exclusion settings). */
    public static List<String> includeRules(List<Entry> chosen) {
        return chosen.stream().filter(e -> e.status == Status.EXCLUDED && fillable(e)).map(e -> "!" + e.path).distinct().toList();
    }

    /**
     * What to fill in, from a fresh analysis (made after the '!' rules were added): new files at or below a chosen
     * path, and binary or too large files only when chosen themselves — a folder taken back in does not bring
     * binary files along unasked.
     */
    public static List<String> filesToFill(Result fresh, List<String> chosenPaths) {
        var out = new ArrayList<String>();
        for (var e : fresh.missing()) {
            if (e.folder || !fillable(e) || e.status == Status.EXCLUDED) continue;
            boolean exact = chosenPaths.stream().anyMatch(p -> p.equalsIgnoreCase(e.path));
            boolean below = chosenPaths.stream().anyMatch(p -> e.path.toLowerCase(Locale.ROOT).startsWith(p.toLowerCase(Locale.ROOT) + "/"));
            if (exact || (below && e.status == Status.NEW)) out.add(e.path); // removed by hand: only when chosen itself
        }
        return out;
    }

    /** Version control data and the agent's own folder: never part of a mirror, whatever the rules say. */
    private static final Set<String> NEVER_MIRRORED = Set.of(".git", ".hg", ".svn", MirrorBuilder.GUARD_DIR);

    static boolean neverMirrored(String rel) {
        for (var segment : rel.split("/")) {
            if (NEVER_MIRRORED.contains(segment.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** Can this entry be filled into the mirror? */
    public static boolean fillable(Entry e) {
        return e.status.fillable && !neverMirrored(e.path);
    }
}
