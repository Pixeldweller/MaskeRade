package com.pixeldweller.maskerade.ui;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.pixeldweller.maskerade.mirror.ide.MirrorService;
import com.intellij.openapi.util.text.StringUtil;
import com.pixeldweller.maskerade.veil.SnippetVeiler;
import com.pixeldweller.maskerade.veil.TermValidator;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;

/** Menu actions (Tools → MaskeRade, Find Action). Each one delegates to the tool window or the mirror service. */
public final class MaskeRadeActions {

    private MaskeRadeActions() {}

    abstract static class Base extends DumbAwareAction {
        @Override
        public void update(@NotNull AnActionEvent e) {
            var project = e.getProject();
            e.getPresentation().setEnabled(project != null && enabled(project));
        }

        boolean enabled(Project project) {
            return true;
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            if (e.getProject() != null) run(e.getProject());
        }

        abstract void run(Project project);
    }

    abstract static class WithMirror extends Base {
        @Override
        boolean enabled(Project project) {
            var service = MirrorService.getInstance(project);
            return service.hasMirror() && !service.isBusy();
        }
    }

    public static final class Scan extends Base {
        @Override
        void run(Project project) {
            MaskeRadeToolWindowFactory.showTab(project, MaskeRadeToolWindowFactory.SCANNER, ScannerPanel.class, ScannerPanel::runScan);
        }
    }

    public static final class ShowTerms extends Base {
        @Override
        void run(Project project) {
            MaskeRadeToolWindowFactory.showTab(project, MaskeRadeToolWindowFactory.TERMS, TermsPanel.class, p -> {});
        }
    }

    public static final class CreateMirror extends Base {
        @Override
        boolean enabled(Project project) {
            return !MirrorService.getInstance(project).isBusy();
        }

        @Override
        void run(Project project) {
            MaskeRadeToolWindowFactory.showTab(project, MaskeRadeToolWindowFactory.MIRROR, MirrorPanel.class, p -> {});
            MirrorService.getInstance(project).createMirror();
        }
    }

    public static final class Unveil extends WithMirror {
        @Override
        void run(Project project) {
            MirrorService.getInstance(project).unveil();
        }
    }

    public static final class RefreshBaseline extends WithMirror {
        @Override
        void run(Project project) {
            MirrorService.getInstance(project).createMirror();
        }
    }

    public static final class DeleteMirror extends WithMirror {
        @Override
        void run(Project project) {
            MirrorService.getInstance(project).deleteMirror();
        }
    }

    public static final class OpenTerminal extends WithMirror {
        @Override
        void run(Project project) {
            MirrorService.getInstance(project).openInTerminal();
        }
    }

    public static final class MissingFiles extends WithMirror {
        @Override
        void run(Project project) {
            MirrorService.getInstance(project).checkCoverage();
        }
    }

    public static final class CompareFolders extends Base {
        @Override
        void run(Project project) {
            new com.pixeldweller.maskerade.mirror.ide.FolderDiffDialog(project).show();
        }
    }

    public static final class ExportPlainCompact extends Base {
        @Override
        void run(Project project) {
            MirrorService.getInstance(project).exportPlainCompact();
        }
    }

    public static final class OpenExplorer extends WithMirror {
        @Override
        void run(Project project) {
            MirrorService.getInstance(project).openInExplorer();
        }
    }

    /**
     * Veils one file (the open editor's, or the one selected in the project view) or the editor's selection and
     * shows it in a preview with Copy to Clipboard. Unsaved changes are included — the document is veiled, not
     * the file on disk.
     */
    public static final class VeilFile extends DumbAwareAction {
        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            var editor = e.getData(CommonDataKeys.EDITOR);
            var file = e.getData(CommonDataKeys.VIRTUAL_FILE);
            boolean enabled = e.getProject() != null
                    && (editor != null || (file != null && !file.isDirectory() && !file.getFileType().isBinary()));
            e.getPresentation().setEnabledAndVisible(enabled);
            e.getPresentation().setText(enabled && editor != null && editor.getSelectionModel().hasSelection()
                    ? "Veil Selection (Preview)…" : "Veil File (Preview)…");
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            var project = e.getProject();
            if (project == null) return;
            var editor = e.getData(CommonDataKeys.EDITOR);
            var file = e.getData(CommonDataKeys.VIRTUAL_FILE);
            String text;
            boolean selection = false;
            if (editor != null) {
                var editorFile = FileDocumentManager.getInstance().getFile(editor.getDocument());
                if (editorFile != null) file = editorFile;
                selection = editor.getSelectionModel().hasSelection();
                text = selection ? editor.getSelectionModel().getSelectedText() : editor.getDocument().getText();
            } else if (file != null) {
                var f = file;
                var document = ReadAction.compute(() -> FileDocumentManager.getInstance().getDocument(f));
                text = document == null ? null : document.getText();
            } else {
                return;
            }
            var service = MirrorService.getInstance(project);
            if (text == null) {
                service.notifyUser("MaskeRade", "This file cannot be read as text.", NotificationType.WARNING);
                return;
            }
            var path = file == null ? null : relativePath(project, file);
            var source = text;
            SnippetVeiler.Result result;
            try {
                result = ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
                    var engine = service.engine();
                    return engine.isEmpty() ? null : SnippetVeiler.veil(engine, service.residueFinder(), source, path);
                }, "MaskeRade: Veiling", true, project);
            } catch (ProcessCanceledException ex) {
                return;
            } catch (RuntimeException ex) {
                service.notifyUser("MaskeRade", "Veiling failed: " + MirrorService.describe(ex), NotificationType.ERROR);
                return;
            }
            var skipped = new java.util.ArrayList<String>();
            for (var t : service.terms()) {
                var problems = TermValidator.problemsOf(t);
                if (t.active && !problems.isEmpty()) skipped.add(t.real + ": " + String.join("; ", problems));
            }
            if (result == null) {
                service.notifyUser("MaskeRade", skipped.isEmpty()
                        ? "The veil list is empty or has no active terms — add terms in the Terms tab first."
                        : "No usable term in the veil list. Skipped:<br>" + StringUtil.escapeXmlEntities(String.join("\n", skipped)).replace("\n", "<br>"),
                        NotificationType.WARNING);
                return;
            }
            new VeilPreviewDialog(project, result, file == null ? null : file.getFileType(), selection, skipped).show();
        }

        private static String relativePath(Project project, VirtualFile file) {
            var base = project.getBasePath();
            try {
                if (base != null) {
                    var p = file.toNioPath();
                    var root = Path.of(base);
                    if (p.startsWith(root)) return root.relativize(p).toString().replace('\\', '/');
                }
            } catch (UnsupportedOperationException ignored) {
                // not a local file — the name is enough
            }
            return file.getName();
        }
    }
}
