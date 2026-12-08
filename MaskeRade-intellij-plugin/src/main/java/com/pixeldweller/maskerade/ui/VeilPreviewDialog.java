package com.pixeldweller.maskerade.ui;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.pixeldweller.maskerade.veil.SnippetVeiler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;

/**
 * Preview of a veiled file or selection: read-only editor with syntax highlighting, replacements highlighted,
 * the veiled path, what was replaced, and the checks (residues, reversibility). Copy to Clipboard copies the
 * veiled text; with residues it asks first.
 */
final class VeilPreviewDialog extends DialogWrapper {

    private static final int MAX_LISTED = 10;

    private final Project project;
    private final SnippetVeiler.Result result;
    private final FileType fileType;
    private final boolean selection;
    private final java.util.List<String> skippedTerms;
    private Editor editor;
    private JBLabel status;

    VeilPreviewDialog(Project project, SnippetVeiler.Result result, @Nullable FileType fileType, boolean selection,
                      java.util.List<String> skippedTerms) {
        super(project, true);
        this.project = project;
        this.result = result;
        this.fileType = fileType;
        this.selection = selection;
        this.skippedTerms = skippedTerms;
        setTitle(selection ? "Veiled Selection" : "Veiled " + fileName());
        setOKButtonText("Copy to Clipboard");
        setCancelButtonText("Close");
        init();
    }

    private String fileName() {
        if (result.path() == null) return "Text";
        var p = result.path();
        return p.substring(p.lastIndexOf('/') + 1);
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        var document = EditorFactory.getInstance().createDocument(result.text());
        document.setReadOnly(true);
        editor = EditorFactory.getInstance().createViewer(document, project);
        if (editor instanceof EditorEx ex && fileType != null) {
            ex.setHighlighter(EditorHighlighterFactory.getInstance().createEditorHighlighter(project, fileType));
        }
        var settings = editor.getSettings();
        settings.setLineNumbersShown(true);
        settings.setFoldingOutlineShown(false);
        settings.setAdditionalLinesCount(0);
        settings.setCaretRowShown(false);
        var markup = editor.getMarkupModel();
        for (var m : result.marks()) {
            markup.addRangeHighlighter(EditorColors.SEARCH_RESULT_ATTRIBUTES, m.start(), m.end(),
                    HighlighterLayer.SELECTION - 1, HighlighterTargetArea.EXACT_RANGE);
        }

        var panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        panel.add(new JBLabel(summaryHtml()), BorderLayout.NORTH);
        var component = editor.getComponent();
        component.setPreferredSize(JBUI.size(900, 560));
        panel.add(component, BorderLayout.CENTER);
        status = new JBLabel(" ");
        panel.add(status, BorderLayout.SOUTH);
        return panel;
    }

    private String summaryHtml() {
        var sb = new StringBuilder("<html>");
        if (result.path() != null) {
            sb.append(selection ? "Selection of " : "Veiled path: ").append("<code>")
                    .append(StringUtil.escapeXmlEntities(result.path())).append("</code><br>");
        }
        int total = result.marks().size();
        if (total == 0) {
            sb.append("Nothing to replace — no term of the veil list occurs here.");
        } else {
            sb.append(total).append(total == 1 ? " replacement: " : " replacements: ");
            int i = 0;
            for (var e : result.counts().entrySet()) {
                if (i++ == MAX_LISTED) {
                    sb.append(", … (").append(result.counts().size() - MAX_LISTED).append(" more)");
                    break;
                }
                if (i > 1) sb.append(", ");
                sb.append(StringUtil.escapeXmlEntities(e.getKey()));
                if (e.getValue() > 1) sb.append(" ×").append(e.getValue());
            }
        }
        if (!result.residues().isEmpty()) {
            sb.append("<br><b>Real terms still found (").append(result.residues().size()).append("):</b> ");
            int i = 0;
            for (var hit : result.residues()) {
                if (i++ == 5) {
                    sb.append(", …");
                    break;
                }
                if (i > 1) sb.append(", ");
                sb.append(StringUtil.escapeXmlEntities(hit.needle())).append(" (").append(hit.form());
                if (hit.line() > 0) sb.append(", line ").append(hit.line());
                sb.append(")");
            }
        }
        if (!skippedTerms.isEmpty()) {
            sb.append("<br><b>Skipped terms (not usable, fix them in the Terms tab):</b>");
            for (var s : skippedTerms) sb.append("<br>&nbsp;&nbsp;• ").append(StringUtil.escapeXmlEntities(s));
        }
        if (!result.reversible()) {
            sb.append("<br><b>Not reversible:</b> a placeholder already occurs in the original (collision), so this text "
                    + "cannot be turned back exactly. Fine for reading, but choose another placeholder before mirroring.");
        }
        return sb.append("</html>").toString();
    }

    @Override
    protected Action @NotNull [] createLeftSideActions() {
        if (result.path() == null) return new Action[0];
        return new Action[]{new DialogWrapperAction("Copy Veiled Path") {
            @Override
            protected void doAction(ActionEvent e) {
                copy(result.path(), "Veiled path copied");
            }
        }};
    }

    @Override
    protected void doOKAction() {
        if (!result.residues().isEmpty()) {
            int answer = Messages.showYesNoDialog(project,
                    result.residues().size() + " real term(s) are still in the veiled text. Copy anyway?",
                    "MaskeRade", "Copy Anyway", "Cancel", Messages.getWarningIcon());
            if (answer != Messages.YES) return;
        }
        copy(result.text(), "Copied " + result.text().lines().count() + " lines to the clipboard");
    }

    private void copy(String text, String message) {
        CopyPasteManager.getInstance().setContents(new StringSelection(text));
        status.setText(message);
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return editor == null ? null : editor.getContentComponent();
    }

    @Override
    protected @NotNull String getDimensionServiceKey() {
        return "MaskeRade.VeilPreview";
    }

    @Override
    protected void dispose() {
        if (editor != null && !editor.isDisposed()) EditorFactory.getInstance().releaseEditor(editor);
        super.dispose();
    }
}
