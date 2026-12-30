package com.pixeldweller.maskerade.veil;

import com.pixeldweller.maskerade.model.Term;
import com.pixeldweller.maskerade.model.TermKind;
import com.pixeldweller.maskerade.util.Words;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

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

    /**
     * One problem of the veil list, with the term it is fixed at.
     *
     * @param newPlaceholderHelps whether another placeholder for {@code term} solves it (not for an empty or
     *                            duplicate term, nor for a term that is an everyday word itself)
     */
    public record Issue(Term term, String message, boolean newPlaceholderHelps) {}

    /** Everything {@link #problemsOf}, {@link #listProblems} and {@link #everydayWordProblems} report, per term. */
    public static List<Issue> issues(List<Term> terms, Predicate<String> commonWord) {
        var out = new ArrayList<Issue>();
        for (var t : terms) {
            if (!t.active) continue;
            for (var p : problemsOf(t)) out.add(new Issue(t, p, !p.equals("term is empty")));
        }
        out.addAll(listIssues(terms));
        out.addAll(everydayWordIssues(terms, commonWord));
        return out;
    }

    /** Problems between terms: duplicates, chains, prefixes. */
    public static List<String> listProblems(List<Term> terms) {
        return listIssues(terms).stream().map(Issue::message).distinct().toList();
    }

    /** Each problem is fixed at the later term of a pair (the earlier one stays as it is). */
    static List<Issue> listIssues(List<Term> terms) {
        var problems = new ArrayList<Issue>();
        var active = terms.stream().filter(t -> t.active && problemsOf(t).isEmpty()).toList();
        Map<String, Term> byReal = new HashMap<>();
        Map<String, Term> byPlaceholder = new HashMap<>();
        for (var t : active) {
            var realKey = t.key();
            var placeholderKey = placeholderKey(t);
            var other = byReal.putIfAbsent(realKey, t);
            if (other != null) problems.add(new Issue(t, "\"" + t.real + "\" is in the list twice", false));
            var sameP = byPlaceholder.putIfAbsent(placeholderKey, t);
            if (sameP != null) {
                problems.add(new Issue(t, "\"" + t.real + "\" and \"" + sameP.real + "\" share the placeholder \""
                        + t.placeholder + "\"", true));
            }
        }
        for (var t : active) {
            var asReal = byReal.get(placeholderKey(t));
            if (asReal != null) {
                problems.add(new Issue(t, "placeholder \"" + t.placeholder + "\" of \"" + t.real + "\" is itself a term (\""
                        + asReal.real + "\") — unveiling would chain", true));
            }
        }
        // a placeholder word that is a prefix of another placeholder word makes mistakes hard to spot
        record Word(String word, Term term) {}
        var placeholderWords = new ArrayList<Word>();
        for (var t : active) {
            if (t.isLiteral()) continue;
            for (var w : t.placeholderWords()) placeholderWords.add(new Word(w.toLowerCase(Locale.ROOT), t));
        }
        var seen = new java.util.HashSet<String>();
        for (var a : placeholderWords) {
            for (var b : placeholderWords) {
                if (!a.word.equals(b.word) && b.word.startsWith(a.word)) {
                    var message = "placeholder word \"" + a.word + "\" (" + a.term.real + ") is a prefix of \"" + b.word
                            + "\" (" + b.term.real + ")";
                    if (seen.add(message)) problems.add(new Issue(b.term, message, true));
                }
            }
        }
        return problems;
    }

    /**
     * Terms and placeholders made only of everyday words or code tokens ("it", "org", "com", "data") — usable, but
     * harmful: an everyday term is replaced in every comment and text, and an everyday placeholder almost surely
     * occurs in the original already (collision), so those files stay out of the mirror.
     */
    public static List<String> everydayWordProblems(List<Term> terms, Predicate<String> commonWord) {
        return everydayWordIssues(terms, commonWord).stream().map(Issue::message).toList();
    }

    static List<Issue> everydayWordIssues(List<Term> terms, Predicate<String> commonWord) {
        var problems = new ArrayList<Issue>();
        for (var t : terms) {
            if (!t.active || !problemsOf(t).isEmpty() || t.kind == TermKind.SECRET) continue;
            if (onlyEverydayWords(t.real, commonWord)) {
                problems.add(new Issue(t, "\"" + t.real + "\" is an everyday word / code token: it is replaced everywhere, "
                        + "in every comment and text as well", false));
            }
            if (onlyEverydayWords(t.placeholder, commonWord)) {
                problems.add(new Issue(t, "placeholder \"" + t.placeholder + "\" (of \"" + t.real + "\") is an everyday word / "
                        + "code token: it almost surely occurs in the original already — every such file is left out of the "
                        + "mirror (collision). Choose a made-up placeholder (\"Suggest Placeholder\")", true));
            }
        }
        return problems;
    }

    /**
     * Only everyday words — and no digits: "item29198.example" consists of the everyday words "item" and "example",
     * but with its number it hardly ever occurs anywhere.
     */
    public static boolean onlyEverydayWords(String s, Predicate<String> commonWord) {
        if (s == null || s.chars().anyMatch(Character::isDigit)) return false;
        var words = Words.letterParts(s);
        return !words.isEmpty() && words.stream().allMatch(commonWord);
    }

    private static String placeholderKey(Term t) {
        return t.isLiteral() ? t.placeholder.trim().toLowerCase(Locale.ROOT) : Words.key(t.placeholder);
    }
}
