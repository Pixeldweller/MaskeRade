package com.pixeldweller.maskerade.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Exclusion globs on '/'-separated relative paths, gitignore-like: a pattern without '/' matches any single path
 * segment ({@code target}, {@code *.iml}); a pattern with '/' matches the whole relative path ({@code docs/**}).
 * A pattern starting with '!' takes a path back in: it wins over every exclusion, the defaults included
 * ({@code !src/main/java/com/acme/build} keeps a package named "build"). Matching ignores case (Windows).
 */
public final class Globs {

    /** Never copied into the mirror: VCS, IDE, build output, logs, the agent's own folder. */
    public static final List<String> DEFAULT_EXCLUDES = List.of(
            ".git", ".hg", ".svn", ".idea", "*.iml", "*.iws", "*.ipr", "target", "build", "out", "node_modules",
            ".gradle", ".kotlin", ".intellijPlatform", ".claude", "*.log", "logs", ".DS_Store", "Thumbs.db");

    /**
     * Additionally left out of a compact mirror: generated, minified and lock files that add size but no
     * understanding. Hidden files and folders are left out as well, except {@link #KEEP_HIDDEN}.
     */
    public static final List<String> COMPACT_EXCLUDES = List.of(
            "dist", "coverage", "__pycache__", "*.pyc", "venv", ".venv", "*.class", "*.jar", "*.war", "*.ear",
            "package-lock.json", "npm-shrinkwrap.json", "yarn.lock", "pnpm-lock.yaml", "*.min.js", "*.min.css", "*.map",
            "*.tmp", "*.bak", "*.swp", "*~");
    public static final Set<String> KEEP_HIDDEN = Set.of(".gitignore");

    /** Where a rule comes from — shown when a file is missing from the mirror. */
    public enum Source {
        DEFAULT("default exclusion"), COMPACT("compact mirror"), SETTINGS("exclusion in the settings");

        public final String label;

        Source(String label) {
            this.label = label;
        }
    }

    /** Why a path is excluded: the rule, where it comes from and the path segment (or whole path) it matched. */
    public record Match(String glob, Source source, String matched) {
        @Override
        public String toString() {
            return source.label + " \"" + glob + "\"" + (glob.equals(matched) ? "" : " (matches \"" + matched + "\")");
        }
    }

    private record Rule(String glob, Pattern regex, Source source) {}

    private final List<Rule> segmentRules = new ArrayList<>();
    private final List<Rule> pathRules = new ArrayList<>();
    private final List<Rule> includes = new ArrayList<>();
    private boolean hiddenExcluded;

    public Globs(List<String> globs) {
        add(globs, Source.SETTINGS);
    }

    private Globs() {}

    private void add(List<String> globs, Source source) {
        for (var raw : globs) {
            var glob = raw.trim().replace('\\', '/');
            if (glob.isEmpty() || glob.startsWith("#")) continue;
            boolean include = glob.startsWith("!");
            if (include) glob = glob.substring(1).trim();
            if (glob.endsWith("/")) glob = glob.substring(0, glob.length() - 1);
            if (glob.startsWith("/")) glob = glob.substring(1);
            if (glob.isEmpty()) continue;
            var rule = new Rule(glob, toRegex(glob), source);
            if (include) includes.add(rule);
            else if (glob.contains("/")) pathRules.add(rule);
            else segmentRules.add(rule);
        }
    }

    public static Globs withDefaults(List<String> extra) {
        return withDefaults(extra, false);
    }

    /** @param compact also leave out hidden files/folders (except .gitignore) and {@link #COMPACT_EXCLUDES} */
    public static Globs withDefaults(List<String> extra, boolean compact) {
        var globs = new Globs();
        globs.add(DEFAULT_EXCLUDES, Source.DEFAULT);
        if (compact) globs.add(COMPACT_EXCLUDES, Source.COMPACT);
        globs.add(extra, Source.SETTINGS);
        globs.hiddenExcluded = compact;
        return globs;
    }

    /**
     * For scanning: the defaults plus generated / minified / lock files (they hold no names worth veiling and are
     * slow to read), but hidden files stay in — a .github workflow or .env may well contain a host or a secret.
     */
    public static Globs forScan(List<String> extra) {
        return forScan(extra, false);
    }

    /** @param compact scan exactly what a compact mirror contains (hidden files out as well, except .gitignore) */
    public static Globs forScan(List<String> extra, boolean compact) {
        var globs = new Globs();
        globs.add(DEFAULT_EXCLUDES, Source.DEFAULT);
        globs.add(COMPACT_EXCLUDES, Source.COMPACT);
        globs.add(extra, Source.SETTINGS);
        globs.hiddenExcluded = compact;
        return globs;
    }

    private static final Globs COMPACT = withDefaults(List.of(), true);

    /**
     * Hidden (except .gitignore), build output or generated — what a compact mirror leaves out. Such files are
     * shown in change lists but not selected by default.
     */
    public static boolean isHiddenOrGenerated(String relativePath) {
        return COMPACT.excludes(relativePath);
    }

    /** Splits a multi-line / comma-separated settings value into globs. */
    public static List<String> parse(String text) {
        var out = new ArrayList<String>();
        if (text == null) return out;
        for (var part : text.split("[\\r\\n,;]+")) {
            if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }

    /** @param relativePath '/'-separated, relative to the project root */
    public boolean excludes(String relativePath) {
        return explain(relativePath) != null;
    }

    /** The rule that excludes the path, or null when it is not excluded (or taken back in by a '!' rule). */
    public Match explain(String relativePath) {
        if (included(relativePath)) return null;
        for (var r : pathRules) {
            if (r.regex.matcher(relativePath).matches()) return new Match(r.glob, r.source, relativePath);
        }
        for (var segment : relativePath.split("/")) {
            if (hiddenExcluded && segment.startsWith(".") && !KEEP_HIDDEN.contains(segment.toLowerCase(Locale.ROOT))) {
                return new Match(".*", Source.COMPACT, segment);
            }
            for (var r : segmentRules) {
                if (r.regex.matcher(segment).matches()) return new Match(r.glob, r.source, segment);
            }
        }
        return null;
    }

    /**
     * For walking: may the whole folder be skipped? Not when a '!' rule could take back something below it — then
     * the walk goes in and {@link #excludes} decides file by file.
     */
    public boolean excludesDirectory(String relativeDir) {
        if (!excludes(relativeDir)) return false;
        var prefix = relativeDir.toLowerCase(Locale.ROOT) + "/";
        for (var r : includes) {
            var glob = r.glob.toLowerCase(Locale.ROOT);
            if (!glob.contains("/") || glob.startsWith("*") || glob.startsWith(prefix)) return false;
            int wildcard = indexOfWildcard(glob);
            if (wildcard >= 0 && prefix.startsWith(glob.substring(0, wildcard))) return false;
        }
        return true;
    }

    public boolean hasIncludes() {
        return !includes.isEmpty();
    }

    /** A path is taken back in by a '!' rule that matches it or one of its folders. */
    private boolean included(String relativePath) {
        if (includes.isEmpty()) return false;
        for (var r : includes) {
            if (r.glob.contains("/")) {
                if (r.regex.matcher(relativePath).matches()) return true;
            } else {
                for (var segment : relativePath.split("/")) {
                    if (r.regex.matcher(segment).matches()) return true;
                }
            }
        }
        return false;
    }

    private static int indexOfWildcard(String glob) {
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' || c == '?') return i;
        }
        return -1;
    }

    private static Pattern toRegex(String glob) {
        var sb = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    sb.append(".*");
                    i++;
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') i++;
                } else {
                    sb.append("[^/]*");
                }
            } else if (c == '?') {
                sb.append("[^/]");
            } else {
                sb.append(Pattern.quote(String.valueOf(c)));
            }
        }
        // a directory pattern also excludes everything below it
        sb.append("(?:/.*)?");
        return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
