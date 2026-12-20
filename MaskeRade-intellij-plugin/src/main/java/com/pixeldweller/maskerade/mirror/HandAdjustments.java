package com.pixeldweller.maskerade.mirror;

import com.pixeldweller.maskerade.util.Hashes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Changes the user made in the mirror by hand and kept ("Keep in Mirror") — e.g. to remove traces of the project
 * the veil list does not cover. They are part of the mirror's baseline, so they are neither unveiled into the
 * original nor shown when comparing, and "Refresh Baseline" applies them again.
 *
 * <p>For each file the pure veil (what the mirror would hold without the adjustment) and the kept version are stored
 * here — outside the mirror, in the IDE's config folder the agent is denied: the pure veil holds exactly what was
 * removed, and the mirror's own git history must not (see {@link Git#keepInBaseline}).
 */
public final class HandAdjustments {

    public enum Kind {
        /** Content changed by hand. */
        CHANGED,
        /** Removed from the mirror by hand. */
        REMOVED,
        /** Added to the mirror by hand — not in the original. */
        ADDED
    }

    /**
     * @param path     veiled path in the mirror
     * @param original path in the original (when kept) — the veiled path is derived from it again on a refresh
     * @param veil     the pure veil, null for an added file
     * @param kept     the version kept in the mirror, null for a removed file
     */
    public record Adjustment(String path, String original, byte[] veil, byte[] kept) {
        public Kind kind() {
            return veil == null ? Kind.ADDED : kept == null ? Kind.REMOVED : Kind.CHANGED;
        }

        /** Does the baseline (blob id, null = not there) hold the kept version? */
        public boolean matches(String baselineBlob) {
            return kept == null ? baselineBlob == null : Hashes.gitBlobId(kept).equals(baselineBlob);
        }

        /**
         * The mirror's file without this adjustment: the pure veil plus whatever else changed since — or null when
         * that cannot be told apart (changes next to the adjusted lines).
         */
        public byte[] without(byte[] current) {
            if (kind() != Kind.CHANGED) return null;
            return Merge3.merge(kept, current, veil);
        }
    }

    private static final String INDEX = "index.txt";

    private final Path dir;
    private final Map<String, Adjustment> entries = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    private HandAdjustments(Path dir) {
        this.dir = dir;
    }

    /** No adjustments, not stored anywhere. */
    public static HandAdjustments none() {
        return new HandAdjustments(null);
    }

    public static HandAdjustments load(Path dir) throws IOException {
        var store = new HandAdjustments(dir);
        var index = dir.resolve(INDEX);
        if (!Files.exists(index)) return store;
        for (var line : Files.readAllLines(index, StandardCharsets.UTF_8)) {
            var parts = line.split("\t", 3);
            if (parts.length < 3) continue;
            var id = parts[0];
            var path = parts[1];
            var original = parts[2];
            byte[] veil = readIfExists(dir.resolve(id + ".veil"));
            byte[] kept = readIfExists(dir.resolve(id + ".kept"));
            if (veil == null && kept == null) continue;
            store.entries.put(path, new Adjustment(path, original, veil, kept));
        }
        return store;
    }

    public Path dir() {
        return dir;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    public Collection<Adjustment> all() {
        return List.copyOf(entries.values());
    }

    /** @param path veiled path in the mirror (case ignored) */
    public Adjustment get(String path) {
        return path == null ? null : entries.get(path);
    }

    /** Adjustments of files that were removed by hand, by their path in the original (lower case). */
    public java.util.Set<String> removedOriginals() {
        var out = new HashSet<String>();
        for (var a : entries.values()) {
            if (a.kind() == Kind.REMOVED) out.add(a.original().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** Records an adjustment; one that leaves the pure veil as it is (or nothing at all) is dropped. */
    public void put(String path, String original, byte[] veil, byte[] kept) {
        entries.remove(path);
        if (veil == null && kept == null) return;
        if (veil != null && Arrays.equals(veil, kept)) return;
        entries.put(path, new Adjustment(path, original, veil, kept));
    }

    public void remove(String path) {
        entries.remove(path);
    }

    /** Writes the store: contents first, the index last, then old contents are cleared away. */
    public void save() throws IOException {
        if (dir == null) return;
        Files.createDirectories(dir);
        var keep = new HashSet<String>();
        keep.add(INDEX);
        var index = new StringBuilder();
        for (var a : entries.values()) {
            var id = Hashes.sha256Hex(a.path().toLowerCase(Locale.ROOT)).substring(0, 24);
            if (a.veil() != null) {
                Files.write(dir.resolve(id + ".veil"), a.veil());
                keep.add(id + ".veil");
            }
            if (a.kept() != null) {
                Files.write(dir.resolve(id + ".kept"), a.kept());
                keep.add(id + ".kept");
            }
            index.append(id).append('\t').append(a.path()).append('\t').append(a.original()).append('\n');
        }
        var temp = dir.resolve(INDEX + ".tmp");
        Files.writeString(temp, index, StandardCharsets.UTF_8);
        Files.move(temp, dir.resolve(INDEX), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        try (var files = Files.list(dir)) {
            for (var f : files.toList()) {
                if (!keep.contains(f.getFileName().toString()) && Files.isRegularFile(f)) Files.delete(f);
            }
        }
    }

    /** Short description per adjustment, sorted — for dialogs. */
    public List<String> describe() {
        var out = new ArrayList<String>();
        for (var a : entries.values()) {
            out.add(switch (a.kind()) {
                case CHANGED -> "changed  " + a.path();
                case REMOVED -> "removed  " + a.path();
                case ADDED -> "added    " + a.path();
            });
        }
        return out;
    }

    private static byte[] readIfExists(Path p) throws IOException {
        return Files.exists(p) ? Files.readAllBytes(p) : null;
    }
}
