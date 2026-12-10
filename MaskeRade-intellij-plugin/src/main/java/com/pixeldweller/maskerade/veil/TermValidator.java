package com.pixeldweller.maskerade.veil;

import com.pixeldweller.maskerade.model.Term;
import com.pixeldweller.maskerade.model.TermKind;
import com.pixeldweller.maskerade.util.Words;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Checks single terms and the list as a whole before anything is veiled. */
public final class TermValidator {

    private TermValidator() {}

    /** Problems of one term that make it unusable (the engine skips such terms). */
    public static List<String> problemsOf(Term t) {
        var problems = new ArrayList<String>();
        var real = t.real == null ? "" : t.real.trim();
        var placeholder = t.placeholder == null ? "" : t.placeholder.trim();
        if (real.isEmpty()) problems.add("term is empty");
        if (placeholder.isEmpty()) problems.add("placeholder is empty");
        if (!problems.isEmpty()) return problems;
        if (real.equalsIgnoreCase(placeholder)) problems.add("placeholder equals the term");
        if (t.isLiteral()) {
            if (t.kind == TermKind.SECRET) {
                if (real.length() != placeholder.length()) {
                    problems.add("a secret's dummy must have the same length (" + real.length() + ")");
                }
            } else {
                caseProblem(real, placeholder).ifPresent(problems::add);
            }
            return problems;
        }
        var realWords = t.realWords();
        var placeholderWords = t.placeholderWords();
        if (!Words.letterParts(placeholder).equals(Words.split(placeholder))
                || !placeholder.matches("\\p{L}+(?:[ _.\\-]?\\p{L}+)*")) {
            problems.add("placeholder may only contain letters (and separators between words)");
        } else if (realWords.size() != placeholderWords.size()) {
            problems.add("placeholder needs " + realWords.size() + " word(s) like the term (" + String.join(" · ", realWords)
                    + "), has " + placeholderWords.size() + " (" + String.join(" · ", placeholderWords) + ")");
        } else if (placeholderWords.stream().anyMatch(w -> w.length() < 2)) {
            problems.add("placeholder words need at least 2 letters");
        }
        return problems;
    }

    /**
     * Literal terms are replaced as written, in lower and in UPPER case. Two forms of the term that differ must not
     * get the same placeholder form — {@code QX.mVT} and {@code QX.MVT} both becoming {@code LOR.BENA} could not be
     * turned back.
     */
    static java.util.Optional<String> caseProblem(String real, String placeholder) {
        String[] r = {real, real.toLowerCase(Locale.ROOT), real.toUpperCase(Locale.ROOT)};
        String[] p = {placeholder, placeholder.toLowerCase(Locale.ROOT), placeholder.toUpperCase(Locale.ROOT)};
        String[] names = {"as written", "lower case", "UPPER case"};
        for (int i = 0; i < 3; i++) {
            for (int j = i + 1; j < 3; j++) {
                if (p[i].equals(p[j]) && !r[i].equals(r[j])) {
                    return java.util.Optional.of("placeholder is the same " + names[i] + " and " + names[j] + " (" + p[i]
                            + "), but the term is not (" + r[i] + " / " + r[j] + ") — one of them could not be turned back; "
                            + "use mixed case, e.g. " + mixedCase(placeholder));
                }
            }
        }
        return java.util.Optional.empty();
    }

    /** "LOR.BENA" → "Lor.Bena": every letter run capitalized. */
    private static String mixedCase(String s) {
        var sb = new StringBuilder();
        boolean start = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) {
                sb.append(start ? Character.toUpperCase(c) : Character.toLowerCase(c));
                start = false;
            } else {
                sb.append(c);
                start = true;
            }
        }
        return sb.toString();
    }

    /** Problems between terms: duplicates, chains, prefixes. */
    public static List<String> listProblems(List<Term> terms) {
        var problems = new ArrayList<String>();
        var active = terms.stream().filter(t -> t.active && problemsOf(t).isEmpty()).toList();
        Map<String, Term> byReal = new HashMap<>();
        Map<String, Term> byPlaceholder = new HashMap<>();
        for (var t : active) {
            var realKey = t.key();
            var placeholderKey = placeholderKey(t);
            var other = byReal.putIfAbsent(realKey, t);
            if (other != null) problems.add("\"" + t.real + "\" is in the list twice");
            var sameP = byPlaceholder.putIfAbsent(placeholderKey, t);
            if (sameP != null) {
                problems.add("\"" + t.real + "\" and \"" + sameP.real + "\" share the placeholder \"" + t.placeholder + "\"");
            }
        }
        for (var t : active) {
            var asReal = byReal.get(placeholderKey(t));
            if (asReal != null) {
                problems.add("placeholder \"" + t.placeholder + "\" of \"" + t.real + "\" is itself a term (\"" + asReal.real
                        + "\") — unveiling would chain");
            }
        }
        // a placeholder word that is a prefix of another placeholder word makes mistakes hard to spot
        var placeholderWords = new ArrayList<String[]>();
        for (var t : active) {
            if (t.isLiteral()) continue;
            for (var w : t.placeholderWords()) placeholderWords.add(new String[]{w.toLowerCase(Locale.ROOT), t.real});
        }
        for (var a : placeholderWords) {
            for (var b : placeholderWords) {
                if (!a[0].equals(b[0]) && b[0].startsWith(a[0])) {
                    problems.add("placeholder word \"" + a[0] + "\" (" + a[1] + ") is a prefix of \"" + b[0] + "\" (" + b[1] + ")");
                }
            }
        }
        return problems.stream().distinct().toList();
    }

    /**
     * Terms and placeholders made only of everyday words or code tokens ("it", "org", "com", "data") — usable, but
     * harmful: an everyday term is replaced in every comment and text, and an everyday placeholder almost surely
     * occurs in the original already (collision), so those files stay out of the mirror.
     */
    public static List<String> everydayWordProblems(List<Term> terms, java.util.function.Predicate<String> commonWord) {
        var problems = new ArrayList<String>();
        for (var t : terms) {
            if (!t.active || !problemsOf(t).isEmpty() || t.kind == TermKind.SECRET) continue;
            var real = Words.letterParts(t.real);
            var placeholder = Words.letterParts(t.placeholder);
            if (!real.isEmpty() && real.stream().allMatch(commonWord)) {
                problems.add("\"" + t.real + "\" is an everyday word / code token: it is replaced everywhere, in every comment "
                        + "and text as well");
            }
            if (!placeholder.isEmpty() && placeholder.stream().allMatch(commonWord)) {
                problems.add("placeholder \"" + t.placeholder + "\" (of \"" + t.real + "\") is an everyday word / code token: "
                        + "it almost surely occurs in the original already — every such file is left out of the mirror "
                        + "(collision). Choose a made-up placeholder (\"Suggest Placeholder\")");
            }
        }
        return problems;
    }

    private static String placeholderKey(Term t) {
        return t.isLiteral() ? t.placeholder.trim().toLowerCase(Locale.ROOT) : Words.key(t.placeholder);
    }
}
