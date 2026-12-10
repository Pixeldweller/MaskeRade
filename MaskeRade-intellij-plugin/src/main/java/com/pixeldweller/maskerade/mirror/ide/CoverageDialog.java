package com.pixeldweller.maskerade.mirror.ide;

import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.pixeldweller.maskerade.mirror.MirrorCoverage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * The delta original → mirror: every missing file with its reason, a summary by reason, and "Fill In Selected" for
 * new, excluded, binary and too large files. Shows real names — it is part of the IDE, not of the mirror.
 */
public final class CoverageDialog extends DialogWrapper {

    private final Project project;
    private final MirrorCoverage.Result result;
    private final List<MirrorCoverage.Entry> entries;
    private final boolean[] selected;
    private final Model model = new Model();
    private final JBTable table = new JBTable(model);
    private final JBTextArea details = new JBTextArea(4, 60);
    private final JBLabel count = new JBLabel();

    public CoverageDialog(Project project, MirrorCoverage.Result result) {
        super(project, true);
        this.project = project;
        this.result = result;
        this.entries = result.missing();
        this.selected = new boolean[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            selected[i] = entries.get(i).status() == MirrorCoverage.Status.NEW;
        }
        setTitle("MaskeRade: Files Missing in the Mirror");
        setOKButtonText("Fill In Selected");
        init();
        updateCount();
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        var summary = new JBTextArea(result.toText().split("\nMissing files\n")[0]);
        summary.setEditable(false);
        summary.setFont(JBUI.Fonts.create(Font.MONOSPACED, 12));

        table.setAutoCreateRowSorter(true);
        table.getColumnModel().getColumn(0).setMaxWidth(JBUI.scale(30));
        table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(150));
        table.getColumnModel().getColumn(2).setPreferredWidth(JBUI.scale(460));
        table.getColumnModel().getColumn(3).setMaxWidth(JBUI.scale(60));
        table.getColumnModel().getColumn(4).setPreferredWidth(JBUI.scale(300));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showDetails();
        });
        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);

        var bottom = new JPanel(new BorderLayout());
        bottom.add(ScrollPaneFactory.createScrollPane(details), BorderLayout.CENTER);
        bottom.add(count, BorderLayout.SOUTH);

        var lower = new JPanel(new BorderLayout());
        lower.add(ScrollPaneFactory.createScrollPane(table), BorderLayout.CENTER);
        lower.add(bottom, BorderLayout.SOUTH);

        var splitter = new OnePixelSplitter(true, 0.3f);
        splitter.setFirstComponent(ScrollPaneFactory.createScrollPane(summary));
        splitter.setSecondComponent(lower);
        splitter.setPreferredSize(JBUI.size(1100, 700));
        if (!entries.isEmpty()) table.setRowSelectionInterval(0, 0);
        return splitter;
    }

    @Override
    protected Action @NotNull [] createLeftSideActions() {
        return new Action[]{
                new AbstractAction("Select All New") {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        for (int i = 0; i < entries.size(); i++) {
                            if (entries.get(i).status() == MirrorCoverage.Status.NEW) selected[i] = true;
                        }
                        model.fireTableDataChanged();
                        updateCount();
                    }
                },
                new AbstractAction("Copy as Text") {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        CopyPasteManager.getInstance().setContents(new StringSelection(result.toText()));
                    }
                }};
    }

    private void showDetails() {
        int row = table.getSelectedRow();
        if (row < 0) return;
        var e = entries.get(table.convertRowIndexToModel(row));
        details.setText(e.path() + (e.folder() ? "/  (" + e.files() + " files)" : "") + "\n" + e.status().label + ": " + e.detail()
                + (MirrorCoverage.fillable(e) ? "" : "\n(cannot be filled in)"));
        details.setCaretPosition(0);
    }

    private void updateCount() {
        int files = 0;
        int rows = 0;
        for (int i = 0; i < entries.size(); i++) {
            if (selected[i]) {
                rows++;
                files += entries.get(i).files();
            }
        }
        count.setText(" " + result.summary() + " — selected: " + rows + " row(s), " + files + " file(s)");
        setOKActionEnabled(rows > 0);
    }

    @Override
    protected void doOKAction() {
        var chosen = new ArrayList<MirrorCoverage.Entry>();
        for (int i = 0; i < entries.size(); i++) {
            if (selected[i]) chosen.add(entries.get(i));
        }
        super.doOKAction();
        com.intellij.openapi.application.WriteIntentReadAction.run(
                (Runnable) () -> MirrorService.getInstance(project).fillIn(chosen));
    }

    private final class Model extends AbstractTableModel {
        private final String[] columns = {"", "Status", "Path", "Files", "Reason"};

        @Override
        public int getRowCount() {
            return entries.size();
        }

        @Override
        public int getColumnCount() {
            return columns.length;
        }

        @Override
        public String getColumnName(int column) {
            return columns[column];
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return column == 0 ? Boolean.class : column == 3 ? Integer.class : String.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 0 && MirrorCoverage.fillable(entries.get(row));
        }

        @Override
        public Object getValueAt(int row, int column) {
            var e = entries.get(row);
            return switch (column) {
                case 0 -> selected[row];
                case 1 -> e.status().label;
                case 2 -> e.path() + (e.folder() ? "/" : "");
                case 3 -> e.files();
                default -> e.reason();
            };
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            if (column == 0) {
                selected[row] = Boolean.TRUE.equals(value);
                updateCount();
            }
        }
    }
}
