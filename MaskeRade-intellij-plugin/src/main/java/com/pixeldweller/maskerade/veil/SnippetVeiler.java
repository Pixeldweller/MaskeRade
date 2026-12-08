package com.pixeldweller.maskerade.veil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Veils a single text — one class, one file or a selection — for pasting it somewhere else (a chat, a ticket).
 * Same rules as the mirror: replaced in the same spelling, checked for reversibility and searched for residues.
 */
public final class SnippetVeiler {

    private SnippetVeiler() {}

    /** A replacement with its range in the <em>veiled</em> text (for highlighting). */
    public record Mark(int start, int end, String from, String to) {}

    /**
     * @param text       the veiled text
     * @param path       the veiled relative path (or file name), {@code null} if none was given
     * @param marks      replacements, in order, with offsets in {@link #text}
     * @param counts     "real → placeholder" → how often, in order of first occurrence
     * @param reversible whether {@code unveil(text) == original}; false usually means a placeholder already occurs
     *                   in the original (a collision), so the veiled text cannot be turned back exactly
     * @param residues   real terms still found in the veiled text (or path)
     */
    public record Result(String text, String path, List<Mark> marks, Map<String, Integer> counts, boolean reversible,
                         List<ResidueFinder.Hit> residues) {}

    public static Result veil(VeilEngine engine, ResidueFinder finder, String text, String path) {
        var marks = new ArrayList<Mark>();
        var counts = new LinkedHashMap<String, Integer>();
        int[] delta = {0};
        var veiled = engine.veil(text, r -> {
            int start = r.start() + delta[0];
            marks.add(new Mark(start, start + r.to().length(), r.from(), r.to()));
            delta[0] += r.to().length() - (r.end() - r.start());
            counts.merge(r.from() + " → " + r.to(), 1, Integer::sum);
        });
        var veiledPath = path == null ? null : engine.veilPath(path);
        boolean reversible = engine.unveil(veiled).equals(text)
                && (path == null || engine.unveilPath(veiledPath).equals(path));
        var residues = new ArrayList<ResidueFinder.Hit>();
        if (!finder.isEmpty()) {
            if (veiledPath != null) {
                for (var hit : finder.findInText(veiledPath)) {
                    residues.add(new ResidueFinder.Hit(hit.term(), hit.needle(), hit.form(), 0, "(path) " + hit.snippet()));
                }
            }
            residues.addAll(finder.findInText(veiled));
        }
        return new Result(veiled, veiledPath, List.copyOf(marks), counts, reversible, List.copyOf(residues));
    }
}
