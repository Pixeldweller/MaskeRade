package com.pixeldweller.maskerade.ui;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.pixeldweller.maskerade.model.Term;
import com.pixeldweller.maskerade.scan.CommonWords;
import com.pixeldweller.maskerade.settings.SeedStore;
import com.pixeldweller.maskerade.util.Words;
import com.pixeldweller.maskerade.veil.PlaceholderGenerator;
import com.pixeldweller.maskerade.veil.TermValidator;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Placeholders that do not collide — for the Terms tab, the Scanner and the problem dialog before a mirror is
 * created. A suggestion is skipped when it occurs in the project, is used by another term (as placeholder or as
 * term), shares a prefix with a used word, consists of everyday words only, or would make the term invalid.
 */
final class PlaceholderSuggester {

    private PlaceholderSuggester() {}

    /**
     * Runs in a background task (reads the project).
     *
     * @param all     the whole veil list (their placeholders and terms are taken)
     * @param targets the terms that get a new placeholder, in this order (each new one is taken for the next)
     * @return new placeholder per target term (identity)
     */
    static Map<Term, String> suggest(Project project, List<Term> all, List<Term> targets, ProgressIndicator indicator) {
        var generator = new PlaceholderGenerator(SeedStore.seed(project));
        indicator.setText("MaskeRade: reading the project for collision checks");
        var occurrences = new ProjectTexts.Occurrences(ProjectTexts.collect(project));
        var common = CommonWords.builtIn();
        // words: compared by their word parts ("Seewald Handel" = "seewald-handel"); literals as written, any case
        // ("host12.basalt.example" and "host57.basalt.example" differ only in digits, which word parts drop)
        var used = new HashSet<String>();
        var usedLiterals = new HashSet<String>();
        for (var t : all) {
            for (var s : new String[] {t.placeholder, t.real}) {
                if (s == null || s.isBlank()) continue;
                used.add(Words.key(s));
                usedLiterals.add(s.trim().toLowerCase(Locale.ROOT));
            }
        }
        var out = new IdentityHashMap<Term, String>();
        indicator.setText("MaskeRade: suggesting placeholders");
        for (var t : targets) {
            indicator.checkCanceled();
            if (t.real == null || t.real.isBlank()) continue;
            // prefixes only matter between words: a literal (host, JDBC URL, mail) is replaced as written, and its
            // one-letter parts ("h" of "jdbc:h2:") clashed with every used word — no suggestion was ever free
            boolean literal = t.isLiteral();
            java.util.function.Predicate<String> taken = p -> (literal ? usedLiterals.contains(p.trim().toLowerCase(Locale.ROOT))
                    : used.contains(Words.key(p)) || prefixClash(p, used))
                    || occurrences.contains(p) || TermValidator.onlyEverydayWords(p, common) || !valid(t, p);
            var s = generator.suggest(t.kind, t.real, taken);
            if (taken.test(s)) continue; // nothing free: the caller reports it
            used.add(Words.key(s));
            usedLiterals.add(s.trim().toLowerCase(Locale.ROOT));
            out.put(t, s);
        }
        return out;
    }

    private static boolean valid(Term t, String placeholder) {
        var probe = t.copy();
        probe.placeholder = placeholder;
        return TermValidator.problemsOf(probe).isEmpty();
    }

    /** A word of the placeholder is a (proper) prefix of a used word, or the other way round. */
    static boolean prefixClash(String placeholder, Set<String> usedKeys) {
        for (var w : Words.letterParts(placeholder)) {
            var lw = w.toLowerCase(Locale.ROOT);
            for (var key : usedKeys) {
                for (var other : key.split(" ")) {
                    if (!other.isEmpty() && !other.equals(lw) && (other.startsWith(lw) || lw.startsWith(other))) return true;
                }
            }
        }
        return false;
    }
}
