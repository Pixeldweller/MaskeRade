package com.pixeldweller.maskerade.scan;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Built-in everyday English/German words and programming vocabulary (resource), plus user exceptions.
 *
 * <p>{@link #forScan} also recognizes inflected German forms of listed words ("Lieferungen", "neuen", "geliefert",
 * "zugeordneten", "schnellste", "fuer"). Only the scanner uses that: veiling and the residue search keep the exact
 * list, so a word part of a term is never treated as everyday merely because it looks like an inflected form.
 */
public final class CommonWords implements Predicate<String> {

    private static final String RESOURCE = "/maskerade/common-words.txt";
    private static volatile Set<String> builtIn;

    /**
     * Frequent German surnames that look like an inflected everyday word ("Fischer" → fisch, "Bauer" → bau). The
     * inflection rules never reach them; only an exact entry in the list (or an exception word) does.
     */
    private static final Set<String> SURNAMES = Set.of(
            "müller", "mueller", "schmidt", "schneider", "fischer", "weber", "meyer", "meier", "mayer", "maier",
            "wagner", "becker", "schulz", "schulze", "hoffmann", "hofmann", "bauer", "richter", "wolf", "wolff",
            "schröder", "schroeder", "neumann", "schwarz", "zimmermann", "braun", "krüger", "krueger", "hartmann",
            "werner", "schmitt", "schmitz", "krause", "lehmann", "köhler", "koehler", "herrmann", "könig", "koenig",
            "walter", "huber", "kaiser", "fuchs", "peters", "scholz", "möller", "moeller", "weiß", "weiss", "hahn",
            "schubert", "friedrich", "keller", "günther", "guenther", "frank", "berger", "winkler", "roth", "beck",
            "lorenz", "baumann", "franke", "albrecht", "schuster", "simon", "ludwig", "böhm", "boehm", "kraus",
            "martin", "schumacher", "krämer", "kraemer", "vogt", "stein", "jäger", "jaeger", "otto", "sommer",
            "seidel", "heinrich", "brandt", "haas", "schreiber", "graf", "schulte", "dietrich", "ziegler", "kuhn",
            "kühn", "kuehn", "pohl", "engel", "horn", "busch", "bergmann", "thomas", "voigt", "sauer", "arnold",
            "pfeiffer", "lange", "langer", "jung", "junge", "kurz", "klein", "kleine", "groß", "gross", "winter");

    /** Noun, adjective and comparison endings, tried on every word: what is left must be a listed word. */
    private static final String[] ENDINGS = {
            "sten", "ster", "stes", "stem", "ste", "eren", "erer", "eres", "erem", "ere",
            "nen", "ern", "en", "er", "es", "em", "ns", "e", "n", "s"};

    /** Verb endings (present, past, participle): stem + "en" / "n" must be a listed verb. */
    private static final String[] VERB_ENDINGS = {
            "etest", "eten", "etet", "ete", "test", "ten", "tet", "tes", "ter", "tem", "te", "est", "et", "st", "t",
            "enden", "ender", "endes", "endem", "ende", "end"};

    /** Separable verb prefixes: "zugeordnet" → zuordnen / ordnen, "ausgeliefert" → ausliefern / liefern. */
    private static final String[] PREFIXES = {
            "zusammen", "zurück", "weiter", "durch", "unter", "über", "fest", "fort", "frei", "hoch", "nach", "auf",
            "aus", "bei", "dar", "ein", "her", "hin", "los", "mit", "vor", "weg", "ab", "an", "um", "zu"};

    private static final int MIN_STEM = 3;

    private final Set<String> extra;
    private final boolean inflections;

    private CommonWords(Set<String> extra, boolean inflections) {
        this.extra = extra;
        this.inflections = inflections;
    }

    /** The exact list — for veiling, the residue search and the everyday-word warning. */
    public static CommonWords builtIn() {
        return new CommonWords(Set.of(), false);
    }

    /** The exact list plus the user's exception words — for veiling and the residue search. */
    public static CommonWords with(Collection<String> exceptions) {
        return new CommonWords(parse(exceptions), false);
    }

    /** For the scanner: the list, the exception words and their inflected German forms. */
    public static CommonWords forScan(Collection<String> exceptions) {
        return new CommonWords(parse(exceptions), true);
    }

    private static Set<String> parse(Collection<String> exceptions) {
        var set = new HashSet<String>();
        for (var e : exceptions) {
            for (var w : e.split("[\\s,;]+")) {
                if (!w.isBlank()) set.add(w.toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    @Override
    public boolean test(String word) {
        var w = word.toLowerCase(Locale.ROOT);
        if (extra.contains(w) || words().contains(w)) return true;
        // simple plural / genitive forms: "orders", "customers", "tours"
        if (w.length() > 4 && w.endsWith("s") && words().contains(w.substring(0, w.length() - 1))) return true;
        if (w.length() > 5 && w.endsWith("es") && words().contains(w.substring(0, w.length() - 2))) return true;
        if (!inflections || w.length() < 4 || SURNAMES.contains(w)) return false;
        if (inflected(w)) return true;
        // umlauts written out in identifiers and ASCII texts: "fuer", "groesse", "strasse"
        var vowels = w.replace("ae", "ä").replace("oe", "ö").replace("ue", "ü");
        for (var form : new String[] {vowels, vowels.replace("ss", "ß")}) {
            if (!form.equals(w) && !SURNAMES.contains(form) && (known(form) || inflected(form))) return true;
        }
        return false;
    }

    private boolean known(String w) {
        return extra.contains(w) || words().contains(w);
    }

    private boolean inflected(String w) {
        // "Ergebnisse", "Kenntnissen": the plural doubles the s of -nis
        for (var ending : new String[] {"se", "sen", "ses"}) {
            if (w.endsWith("nis" + ending) && known(w.substring(0, w.length() - ending.length()))) return true;
        }
        for (var ending : ENDINGS) {
            if (w.length() - ending.length() >= MIN_STEM && w.endsWith(ending)
                    && known(w.substring(0, w.length() - ending.length()))) {
                return true;
            }
        }
        for (var ending : VERB_ENDINGS) {
            if (w.length() - ending.length() >= MIN_STEM && w.endsWith(ending)
                    && verbStem(w.substring(0, w.length() - ending.length()))) {
                return true;
            }
        }
        // a separable prefix in front of a listed infinitive: "ausliefern", "zuordnen"
        if (w.endsWith("n")) {
            for (var prefix : PREFIXES) {
                if (w.startsWith(prefix) && w.length() - prefix.length() >= MIN_STEM + 2 && known(w.substring(prefix.length()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Is stem + "en" (or + "n" for -er/-el verbs) a listed verb — also without "ge" and a separable prefix? */
    private boolean verbStem(String stem) {
        if (infinitive(stem)) return true;
        if (stem.startsWith("ge") && infinitive(stem.substring(2))) return true;
        for (var prefix : PREFIXES) {
            if (!stem.startsWith(prefix)) continue;
            var rest = stem.substring(prefix.length());
            if (rest.startsWith("ge")) rest = rest.substring(2);
            if (infinitive(prefix + rest) || infinitive(rest)) return true;
        }
        return false;
    }

    private boolean infinitive(String stem) {
        if (stem.length() < MIN_STEM) return false;
        if (known(stem + "en")) return true;
        return (stem.endsWith("er") || stem.endsWith("el")) && known(stem + "n");
    }

    public static Set<String> words() {
        var w = builtIn;
        if (w == null) {
            synchronized (CommonWords.class) {
                if (builtIn == null) builtIn = load();
                w = builtIn;
            }
        }
        return w;
    }

    private static Set<String> load() {
        var set = new HashSet<String>();
        try (var in = CommonWords.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException(RESOURCE + " missing");
            var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                var hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                for (var w : line.trim().split("\\s+")) {
                    if (!w.isEmpty()) set.add(w.toLowerCase(Locale.ROOT));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Set.copyOf(set);
    }
}
