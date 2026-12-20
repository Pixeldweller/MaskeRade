# MaskeRade

IntelliJ IDEA plugin that **pseudonymizes a project before an AI agent works on it** and turns the agent's changes
**back into the real names** afterwards.

> **Version:** 0.3 — targeting IntelliJ IDEA 2025.3+

The agent (Claude Code, Codex, …) never sees the real names — not in code, comments, file and package names,
paths, build files or test data. MaskeRade works one step earlier than a proxy that replaces names in requests:
the model only ever gets a pseudonymized **mirror** of the project.

## How it works

1. **Veil** — MaskeRade creates a mirror of the project in its own folder (default `C:\veiled\<pseudonym>`).
   Contents *and* paths are pseudonymized, the mirror gets a fresh `git init` with a commit "baseline".
   The original's history is not copied.
2. **Work** — start the agent in the mirror. It only sees placeholders, and the mirror builds and its tests run.
3. **Unveil** — MaskeRade diffs the mirror against the baseline, translates every change back (contents, paths,
   new and renamed files) and shows it in IntelliJ's diff. Apply file by file or hunk by hunk as **one undoable
   command**, shelve it, or **save it as a `.patch` file** (unified diff against the baseline, relative to the
   project root — *VCS → Apply Patch…* or `git apply`). If the original changed in the meantime, the three-way
   merge opens.
4. Refresh the baseline (original → new mirror) or delete the mirror.

The original is never changed while the agent works, so git history and IDE indexes stay untouched.

**Compact mirror** (Settings → Tools → MaskeRade): only what is needed to understand the project — hidden files and
folders are left out except `.gitignore` (so no `.git`, `.github`, `.mvn`, `.run` …), as are `dist`, `coverage`,
`*.class`, `*.jar`, lock files (`package-lock.json`, `yarn.lock` …), `*.min.js` and `*.map`. Small and quick to
export. Unveiling still finds hidden files the agent creates — they are listed, but not selected by default.

**Agent guards** can be switched off in the settings; the mirror then contains no `.claude` folder at all.
A `.claude` folder of the original is never copied and never unveiled.

**Export Compact Copy (no veil)…** writes the same compact selection *without any renaming*, without `.git` and
`.claude`, into a new sub-folder `<project>-compact` — for handing a project over as it is.

## Files missing in the mirror

*Missing Files…* in the Mirror tab (or *Tools → MaskeRade → Files Missing in the Mirror…*) compares every file of
the original with the mirror and lists each missing one with its reason — first a summary by reason, then file by
file. The reasons come from a dry run of the mirror's own checks, so they are exactly why a file stayed out:

| Status | Typical cause | What helps |
|---|---|---|
| excluded | a default exclusion matches **any path segment**: a package `…/build/…`, `…/out/…`, `…/logs/…` or `…/target/…` is left out with everything below it; `.idea`, `*.log`, your own globs; hidden files in a compact mirror | *Fill In* adds a `!path` rule to the exclusions and fills the files in |
| binary file, not copied | images, jars, PDFs, fonts, `*.dat`, files with a NUL byte | *Fill In* copies it unchanged and releases it (asks first if real terms are in its bytes) |
| larger than the size limit | *Skip files larger than* in the settings | raise the limit, or *Fill In* |
| not reversible | a placeholder already occurs in the original (collision), an encoding that cannot hold the placeholder, two files with the same veiled path | fix the veil list, then *Refresh Baseline* |
| not readable / link | locked file, missing permission, cloud placeholder; symbolic links are never followed | — |
| deleted in the mirror | in the baseline, deleted since — usually by the agent; shows up in *Unveil Changes…* | — |
| removed from the mirror by hand | you removed it and kept that (*Keep in Mirror…*), or your hand adjustment no longer fitted on a refresh | *Fill In* brings the plain veiled version back |
| not in the mirror yet | passes every check: created after the mirror was built, or the veil list changed since | *Fill In* |

**Fill In Selected** veils the chosen files into the existing mirror and adds them to its baseline (a new commit on
top of it, built in a separate index): the agent's changes — staged or not — stay changes and nothing it did is
lost. Exclusion rules and the size limit do not apply to files chosen this way; a folder taken back in brings its
new text files along, binary and too large files only when chosen themselves. New residues must be confirmed again.
*Copy as Text* copies the whole list (with real names — keep it out of the mirror).

## Hand adjustments in the mirror

Traces the veil list does not cover — a ticket number, an office, a comment — can be removed in the mirror by hand
(edit, delete or add files there). Then open *Unveil Changes…*, select **your** files and press **Keep in Mirror…**:

- the files, as they are in the mirror now, become its baseline: they are not unveiled into the original and do not
  show up as differences — neither in *Unveil Changes…* nor in *Compare Folders* (option *Ignore my hand
  adjustments*, on by default when the right side is the mirror);
- the versions from before the adjustment are **removed from the mirror's git** (the baseline becomes a commit
  without history, reflogs expired, unreachable objects pruned). Before that, the agent could read what you removed
  with `git diff` or `git show` — editing the mirror alone hides nothing;
- MaskeRade keeps the plain veil and your version of each adjusted file in the IDE's config folder (denied to the
  agent), and **Refresh Baseline** applies the adjustments again before the new mirror's first commit. If the
  original changed in the same lines, the file is **left out** of the mirror (reported, listed under *Missing
  Files…* as removed by hand) rather than bringing back what you removed: fill it in, adjust it again, keep it;
- when the agent later changes an adjusted file, only its change is unveiled — your adjustment does not reach the
  original. A change right next to the adjusted lines opens the three-way merge instead.

The whole file counts: unveil the agent's changes to a file before keeping your own in it. Real terms in a kept file
are reported as residues. To undo an adjustment, put the plain veiled text back into the mirror file (*Veil File
(Preview)…* → *Copy to Clipboard*) and keep it again, or fill a removed file in. If the agent has already committed in the mirror, its commits still hold the earlier versions —
unveil its work and refresh the baseline. And what the agent read before you adjusted the file, it has seen.

## Compare folders → patch

*Tools → MaskeRade → Compare Folders → Patch…* (or the Mirror tab) diffs **any two folders** — original ↔ mirror,
two originals, or the original ↔ a veiled export that was changed somewhere else and came back as a plain folder
(no git baseline needed). Either side can be marked as veiled; it is unveiled first (contents and paths), so the
patch speaks real names. Real terms found in a veiled side are reported (leak). Files missing on the right can be
ignored (exports leave binary / compact files out).

Every differing file has a checkbox — only the selected ones go into the patch; hidden and generated files
(`.idea`, `.claude`, `target` …) are listed but not selected. When applying, *VCS → Apply Patch…* lets you
deselect files again, and `git apply --exclude=<glob>` skips them on the command line.

The result is a git-style unified diff: `git apply` or *VCS → Apply Patch…* in the left folder. Line endings are
written as LF by default — what git does with `core.autocrlf=true` (Git for Windows default) and what IntelliJ
expects; tick *Exact line endings* for `core.autocrlf=false`. Binary files are listed in a note at the top of the
patch, not in it.

## Veil a single file → clipboard

*Veil File (Preview)…* in the editor's and the project view's context menu (and *Tools → MaskeRade*) veils one
class / file — or only the selection, then it reads *Veil Selection (Preview)…* — with the same rules as the mirror
and shows the result in a read-only editor: syntax highlighting, replacements highlighted, the veiled path, what was
replaced how often. **Copy to Clipboard** copies the veiled text (the dialog stays open), *Copy Veiled Path* the
path. Unsaved changes are included. If real terms are still found in the result, copying asks first; a collision
(the text cannot be turned back exactly) is shown as a note.

## Veil list (Terms tab)

A term is *real → placeholder*, a kind (person, company, project/codename, domain/host, mail, customer, product,
user name, secret, other), active yes/no and a note. Spellings are derived automatically and replaced **in the same
form**:

| Spelling | Real | Veiled |
|---|---|---|
| PascalCase / camelCase | `FalkenrathLogistik`, `falkenrathLogistik` | `NordwindHandel`, `nordwindHandel` |
| snake / SCREAMING | `falkenrath_logistik`, `FALKENRATH_LOGISTIK` | `nordwind_handel`, `NORDWIND_HANDEL` |
| kebab / dot / flat | `falkenrath-logistik`, `falkenrath.logistik`, `falkenrathlogistik` | `nordwind-handel`, … |
| Words | "Falkenrath Logistik" | "Nordwind Handel" |
| Word part in identifiers | `FalkenrathTourPlanner` | `NordwindTourPlanner` |

Replacements happen only at identifier boundaries (camel humps, `_ - . /`, white space, digits): `Falkenrath` in
`FalkenrathTourPlanner` yes, in `Nichtfalkenrathig` no. Mail addresses, hosts, secrets, terms with digits or symbols
and stylized names with a one-letter word part (`QX.mVT`, `eBay`, `iPhone`) are replaced literally — as written, in
lower and in UPPER case (`QX.mVT`, `qx.mvt`, `QX.MVT`). Their placeholder then needs mixed case (`Lor.Bena`, not
`LOR.BENA`), otherwise two forms of the term would get the same placeholder and could not be turned back.

- **Suggest Placeholder** picks made-up names per kind from built-in word lists (persons, companies, codenames,
  `*.example` hosts, `@example.org` mails, same-shape dummies for secrets), deterministically from a per-project
  seed kept in the IDE's PasswordSafe. Suggestions never occur in the original.
- **Import / Export** use the agent proxy's format (`real = placeholder`, `#` comments); the export lists every
  spelling on its own line.
- The list is stored **outside the project** in the IDE config folder (`options/maskerade-terms.xml`, entries
  kept apart by a hash of the project path), so the agent in the mirror cannot read it.

## Scanner

| Source | Examples |
|---|---|
| Identifiers | package names, classes, methods, fields, constants, split into word parts |
| Texts | string literals, comments, Javadoc (`@author`), properties, YAML, JSON, XML, Markdown, SQL, build files |
| Fixed kinds | mail addresses, hosts (`.lan`, `.local`, `.intern`, `.corp` …), IPs (private ones higher), JDBC URLs, user names in Windows / Unix home paths, IBANs, phone numbers |
| Secrets | `sk-…`, `ghp_…`, `AKIA…`, `xox…`, private keys, high-entropy values assigned to `password`, `secret`, `token`, `key` — reported ("does not belong into the repository") and veiled with a same-length dummy |
| Context | `git config user.name/email`, authors from `git log` (read only), project and module names, OS user name |

Not a candidate: words from the JDK and the libraries on the classpath (collected during the scan), a built-in list
of a few thousand everyday English/German words and programming terms (plus your own exceptions), and methods that
override or implement library methods (`toString`, `run`, `compare` …). For German the scanner also recognizes
inflected forms of listed words and exceptions (*Lieferungen*, *neuen*, *geliefert*, *zugeordneten*, *Ergebnisse*,
*fuer*). Compound words are not split (*Kundenauftrag* stays a candidate unless listed), and frequent surnames
(*Fischer*, *Weber*, *Bauer* …) are never derived from an everyday word. Veiling and the residue search use the exact
list only.

The score rises for words that occur in many files, as a package prefix, next to `@author` / `GmbH` / `Ltd` /
"customer", capitalized in prose, or matching a git author or the project name; it drops for short words and words
only found in tests. A capital letter counts only mid-sentence in non-German prose: not at the start of a sentence, a
line, a value (`key: Text`, `key=Text`), a comment (`// Text`) or a list item, and not in German lines (detected by
words like *und*, *der*, *wird*, *für*), where every noun is capitalized. Double-click opens the locations in the Find tool window; select candidates and
**Add to Veil List** or **Ignore**.

## Correctness checks

| Check | Rule |
|---|---|
| **Reversibility** | every file must satisfy `unveil(veil(original)) == original` byte for byte (line endings, BOM, encoding); otherwise it stays out of the mirror and is listed with the reason (usually a **collision**: the placeholder already occurs in the original) |
| **Residues** | the finished mirror (contents and paths) is searched for every real term — any case, with separators between the letters (`f-a-l-k-e-n-r-a-t-h`), Base64, `\u`-escaped, UTF-16 in binary data. The mirror is released only when the list is empty or every hit is confirmed |
| **Consistent renaming** | package directory and `package` line, class and file name, imports, XML / properties / reflection strings — all with the same placeholder; optionally the mirror is built offline right after it was created |
| **External contracts** | JSON field names, REST paths, tables/columns, property keys, bean names, message keys, Maven/Gradle coordinates, URLs of real servers — replaced in the mirror, but reported as "the mirror behaves differently here" |
| **Binary files** | not copied by default and listed; released files are copied unchanged, with a warning if a real term is in their bytes |
| **Unveiling** | new identifiers with placeholders (`NordwindExportHelper` → `FalkenrathExportHelper`) go back by the same rules; reported: real terms in the agent's output (leak), placeholders in spellings that do not map back, deleted / renamed files, conflicts |
| **Agent guards** | the mirror gets `.claude/settings.json` with `deny` rules for the original and the IDE config folder, and `.claude/CLAUDE.md` ("work only in this folder") |

Deterministic and offline — no model, no network inside the plugin.

## UI

- Tool window **MaskeRade** (right) with the tabs **Terms**, **Scanner**, **Mirror**. The veil list has a search field
  (term, placeholder, kind, note — case and separators ignored, Ctrl+F) and sortable columns; Ctrl+A selects the
  terms found, e.g. all with a placeholder to replace, then *Suggest Placeholder*.
- **Tools → MaskeRade** and *Find Action*: edit veil list, scan, veil file (preview), create mirror, open in terminal / explorer,
  unveil, files missing in the mirror, compare folders → patch, refresh baseline, delete mirror.
- **Settings → Tools → MaskeRade**: mirror folder, exclusion globs (`!glob` takes a path back in, even one the
  defaults exclude), size limit (files larger than N KB are left out
  of mirror, export, folder comparison and scan, and listed in the report), minimum score, exception words, copy
  binary files, compact mirror, agent guards, build after creating.

## Building

`gradle.properties` points `localIdePath` to the installed IDE, so the IDE itself is not downloaded:

```bash
./gradlew --offline runIde       # sandbox IDE — open ../MaskeRade-sample there
./gradlew --offline buildPlugin  # build/distributions/MaskeRade-0.3.zip
./gradlew --offline test         # core tests (veil, scan, mirror — no IntelliJ API needed)
```

Or from the root folder: `mvn package` (sample + plugin), `-DskipPlugin` for the sample only.
The core (`util`, `model`, `veil`, `scan`, `mirror`) is plain Java without IntelliJ dependencies; the IDE glue lives
in `scan.ide`, `mirror.ide`, `settings` and `ui`. The mirror needs `git` on the PATH.
