package com.pixeldweller.maskerade.mirror;

import com.pixeldweller.maskerade.util.Processes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Git for the mirror only. Runs isolated from the user's global/system git config (no identity, no hooks, no
 * signing key, no autocrlf) so that nothing personal ends up in the mirror's history and bytes stay exact.
 */
public final class Git {

    public static final String BASELINE_TAG = "maskerade-baseline";

    private static volatile Path emptyConfig;

    private final Path dir;

    public Git(Path dir) {
        this.dir = dir;
    }

    public static boolean available() {
        try {
            return Processes.run(Path.of(System.getProperty("user.dir")), List.of("git", "--version"), Map.of(), 30).ok();
        } catch (IOException e) {
            return false;
        }
    }

    public void initWithBaseline() throws IOException {
        run("-c", "init.defaultBranch=main", "init", "-q", "--template=");
        // a copied .gitattributes ("* text=auto", LFS filters) must not change the stored bytes
        var info = dir.resolve(".git/info");
        Files.createDirectories(info);
        Files.writeString(info.resolve("attributes"), "* -text -eol -filter -ident\n", StandardCharsets.US_ASCII);
        Files.writeString(dir.resolve(".git/" + MirrorBuilder.MARKER), "MaskeRade mirror\n", StandardCharsets.US_ASCII);
        var config = new String[][]{
                {"user.name", "MaskeRade"}, {"user.email", "mirror@maskerade.invalid"},
                {"core.autocrlf", "false"}, {"core.safecrlf", "false"},
                {"core.filemode", "false"}, {"core.longpaths", "true"}, {"core.quotepath", "false"},
                {"commit.gpgsign", "false"}, {"tag.gpgsign", "false"}, {"gc.auto", "0"}};
        for (var kv : config) run("config", "--local", kv[0], kv[1]);
        commitBaseline();
    }

    /** Commits the whole working tree (ignored files too — they are part of the mirror) and moves the tag. */
    public void commitBaseline() throws IOException {
        run("add", "-A", "-f", ".");
        run("commit", "-q", "--allow-empty", "-m", "baseline");
        run("tag", "-f", BASELINE_TAG);
    }

    /**
     * Adds files of the working tree to the baseline without taking anything else along: a new commit on top of the
     * baseline whose tree is the baseline's plus these files (built in a temporary index), and the tag moves there.
     * The model's changes, staged or not, stay changes. When HEAD is still the baseline (the agent has not
     * committed), the branch moves along and the files are staged, so that git status in the mirror stays clean.
     *
     * @param paths files relative to the mirror, '/'-separated
     * @return false when HEAD had moved on (the agent committed): then only the tag moved
     */
    public boolean addToBaseline(List<String> paths) throws IOException {
        if (paths.isEmpty()) return true;
        return moveBaseline(paths, true, "baseline (files filled in)");
    }

    /**
     * Makes the working-tree state of these files part of the baseline — changed, added or deleted by hand — and
     * removes every earlier version from the mirror's git: the new baseline is a commit without history, the reflogs
     * are expired and unreachable objects pruned. Otherwise the agent could read what was removed by hand with
     * {@code git diff} or {@code git show}. When HEAD is still the baseline the branch moves along and the files are
     * staged; changes the model made elsewhere stay changes.
     *
     * @return false when the agent has committed in the mirror: only the tag moved, and its commits still carry the
     *         earlier versions in their history
     */
    public boolean keepInBaseline(List<String> paths) throws IOException {
        if (paths.isEmpty()) return true;
        boolean moved = moveBaseline(paths, false, "baseline");
        run("reflog", "expire", "--expire=now", "--expire-unreachable=now", "--all");
        run("gc", "--prune=now", "--quiet");
        return moved;
    }

    /** A new baseline commit: the baseline's tree plus the working-tree state of the paths (built in a temporary index). */
    private boolean moveBaseline(List<String> paths, boolean withHistory, String message) throws IOException {
        var base = run("rev-parse", "--verify", BASELINE_TAG + "^{commit}").out().strip();
        var head = run("rev-parse", "--verify", "HEAD").out().strip();
        var index = dir.resolve(".git/maskerade-temp.index");
        try {
            var tempIndex = Map.of("GIT_INDEX_FILE", index.toString());
            run(tempIndex, "read-tree", base);
            updateIndex(tempIndex, paths);
            var tree = run(tempIndex, "write-tree").out().strip();
            var commit = withHistory ? run("commit-tree", tree, "-p", base, "-m", message).out().strip()
                    : run("commit-tree", tree, "-m", message).out().strip();
            run("tag", "-f", BASELINE_TAG, commit);
            if (!head.equals(base)) return false;
            run("update-ref", "-m", "maskerade baseline", "HEAD", commit, base);
            updateIndex(Map.of(), paths);
            return true;
        } finally {
            Files.deleteIfExists(index);
        }
    }

    /**
     * {@code git update-index --add --remove} in batches: paths are taken literally (no pathspec magic), a file that
     * is gone is removed, works with every git version, and the command line stays below the Windows limit of 32 K
     * characters.
     */
    private void updateIndex(Map<String, String> env, List<String> paths) throws IOException {
        var batch = new ArrayList<String>();
        int length = 0;
        for (var p : paths) {
            if (!batch.isEmpty() && length + p.length() > 6000) {
                runUpdateIndex(env, batch);
                batch.clear();
                length = 0;
            }
            batch.add(p);
            length += p.length() + 3;
        }
        if (!batch.isEmpty()) runUpdateIndex(env, batch);
    }

    private void runUpdateIndex(Map<String, String> env, List<String> batch) throws IOException {
        var args = new ArrayList<>(List.of("update-index", "--add", "--remove", "--"));
        args.addAll(batch);
        run(env, args.toArray(String[]::new));
    }

    /** path → blob id of the baseline. */
    public Map<String, String> baselineBlobs() throws IOException {
        var out = new LinkedHashMap<String, String>();
        var result = run("ls-tree", "-r", "-z", BASELINE_TAG);
        for (var entry : new String(result.stdout(), StandardCharsets.UTF_8).split("\0")) {
            if (entry.isEmpty()) continue;
            int tab = entry.indexOf('\t');
            var meta = entry.substring(0, tab).split(" ");
            if (!"blob".equals(meta[1])) continue;
            out.put(entry.substring(tab + 1), meta[2]);
        }
        return out;
    }

    public byte[] blob(String id) throws IOException {
        return run("cat-file", "blob", id).stdout();
    }

    public boolean hasBaseline() {
        try {
            return Files.isDirectory(dir.resolve(".git")) && run("rev-parse", "-q", "--verify", BASELINE_TAG).ok();
        } catch (IOException e) {
            return false;
        }
    }

    private Processes.Result run(String... args) throws IOException {
        return run(Map.of(), args);
    }

    private Processes.Result run(Map<String, String> extraEnv, String... args) throws IOException {
        var command = new ArrayList<String>();
        command.add("git");
        command.addAll(List.of(args));
        var env = new LinkedHashMap<String, String>();
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", emptyConfig().toString());
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("LC_ALL", "C");
        env.putAll(extraEnv);
        var result = Processes.run(dir, command, env, 300);
        if (!result.ok() && !(args.length > 0 && args[0].equals("rev-parse"))) {
            throw new IOException("git " + String.join(" ", args) + " failed (" + result.exitCode() + "): " + result.stderr().strip());
        }
        return result;
    }

    private static Path emptyConfig() throws IOException {
        var p = emptyConfig;
        if (p == null || !Files.exists(p)) {
            synchronized (Git.class) {
                p = Files.createTempFile("maskerade-gitconfig", ".txt");
                p.toFile().deleteOnExit();
                emptyConfig = p;
            }
        }
        return p;
    }
}
