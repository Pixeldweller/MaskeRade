package com.pixeldweller.maskerade.mirror;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Line-based three-way merge, byte for byte (line endings and encodings stay as they are). Changes of both sides
 * that overlap or touch count as a conflict — the merge then fails instead of guessing: where it is used, a wrong
 * guess could bring back what the user removed from the mirror by hand.
 */
final class Merge3 {

    private Merge3() {
    }

    /** {@code base} changed into {@code ours} and into {@code theirs}: both sets of changes, or null on a conflict. */
    static byte[] merge(byte[] base, byte[] ours, byte[] theirs) {
        if (Arrays.equals(ours, base)) return theirs;
        if (Arrays.equals(theirs, base) || Arrays.equals(ours, theirs)) return ours;
        var b = UnifiedDiff.lines(base);
        var hunks = new ArrayList<Hunk>();
        hunks.addAll(hunks(b, UnifiedDiff.lines(ours), 0));
        hunks.addAll(hunks(b, UnifiedDiff.lines(theirs), 1));
        hunks.sort(Comparator.comparingInt(Hunk::from).thenComparingInt(Hunk::to));

        var out = new StringBuilder();
        int pos = 0;
        int i = 0;
        while (i < hunks.size()) {
            // a group: hunks that overlap or touch
            int j = i + 1;
            int groupTo = hunks.get(i).to;
            while (j < hunks.size() && hunks.get(j).from <= groupTo) {
                groupTo = Math.max(groupTo, hunks.get(j).to);
                j++;
            }
            var group = hunks.subList(i, j);
            boolean bothSides = group.stream().map(Hunk::side).distinct().count() > 1;
            if (bothSides) {
                // the same change on both sides is no conflict
                if (group.size() != 2 || !group.get(0).sameChange(group.get(1))) return null;
                group = group.subList(0, 1);
            }
            for (var h : group) {
                for (int k = pos; k < h.from; k++) out.append(b.get(k));
                h.lines.forEach(out::append);
                pos = h.to;
            }
            i = j;
        }
        for (int k = pos; k < b.size(); k++) out.append(b.get(k));
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Base lines [from, to) replaced by {@code lines}. */
    private record Hunk(int from, int to, List<String> lines, int side) {
        boolean sameChange(Hunk other) {
            return from == other.from && to == other.to && lines.equals(other.lines);
        }
    }

    private static List<Hunk> hunks(List<String> base, List<String> changed, int side) {
        var out = new ArrayList<Hunk>();
        var ops = UnifiedDiff.diff(base, changed);
        int i = 0;
        while (i < ops.size()) {
            if (ops.get(i).type() == ' ') {
                i++;
                continue;
            }
            int from = ops.get(i).a();
            int removed = 0;
            var lines = new ArrayList<String>();
            while (i < ops.size() && ops.get(i).type() != ' ') {
                var op = ops.get(i);
                if (op.type() == '-') removed++;
                else lines.add(changed.get(op.b()));
                i++;
            }
            out.add(new Hunk(from, from + removed, lines, side));
        }
        return out;
    }
}
