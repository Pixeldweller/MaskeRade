package com.pixeldweller.maskerade.ui;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.pixeldweller.maskerade.mirror.ide.MirrorService;
import com.pixeldweller.maskerade.model.Term;
import com.pixeldweller.maskerade.settings.TermStore;
import com.pixeldweller.maskerade.veil.TermValidator;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shown before a mirror is created when the veil list has problems: one row per term, and per row what to do —
 * keep it as it is, give it a new placeholder that does not collide, or ignore (deactivate) it. Buttons set an action
 * for all rows at once. The choices are applied to the veil list, then the mirror is created.
 */
public final class TermProblemsDialog extends DialogWrapper {

    public enum Fix {
        KEEP("Keep as is"), NEW_PLACEHOLDER("New placeholder"), IGNORE("Ignore term (deactivate)");

        private final String label;

        Fix(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static final class Row {
        final Term term;
        final List<String> messages = new ArrayList<>();
        boolean placeholderHelps;
        Fix fix = Fix.KEEP;

        Row(Term term) {
            this.term = term;
        }

        List<Fix> allowed() {
            return placeholderHelps ? List.of(Fix.KEEP, Fix.NEW_PLACEHOLDER, Fix.IGNORE) : List.of(Fix.KEEP, Fix.IGNORE);
        }
    }

    private final List<Row> rows = new ArrayList<>();
    private final RowModel model = new RowModel();
    private final JBTable table = new JBTable(model);
    private final JBTextArea details = new JBTextArea();

    private TermProblemsDialog(Project project, List<TermValidator.Issue> issues) {
        super(project, true);
        var byTerm = new IdentityHashMap<Term, Row>();
        for (var issue : issues) {
            var row = byTerm.computeIfAbsent(issue.term(), t -> {
                var r = new Row(t);
                rows.add(r);
                return r;
            });
            if (!row.messages.contains(issue.message())) row.messages.add(issue.message());
            row.placeholderHelps |= issue.newPlaceholderHelps();
        }
        setTitle("MaskeRade: Problems in the Veil List");
        setOKButtonText("Apply and Create Mirror");
        init();
    }

    /**
     * Shows the dialog and, once confirmed, applies the choices to the veil list (new placeholders are found in a
     * background task) and runs {@code then} on the EDT.
     *
     * @param terms the veil list as loaded from the store; the issues refer to these objects
     */
    public static void resolve(Project project, List<Term> terms, List<TermValidator.Issue> issues, Runnable then) {
        var dialog = new TermProblemsDialog(project, issues);
        if (!dialog.showAndGet()) return;
        var targets = new ArrayList<Term>();
        boolean changed = false;
        for (var row : dialog.rows) {
            switch (row.fix) {
                case IGNORE -> {
                    row.term.active = false;
                    changed = true;
                }
                case NEW_PLACEHOLDER -> targets.add(row.term);
                case KEEP -> {}
            }
        }
        if (targets.isEmpty()) {
            if (changed) store(project, terms);
            then.run();
            return;
        }
        new Task.Backgroundable(project, "MaskeRade: new placeholders", true) {
            Map<Term, String> suggestions = Map.of();

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                suggestions = PlaceholderSuggester.suggest(project, terms, targets, indicator);
            }

            @Override
            public void onSuccess() {
                suggestions.forEach((t, s) -> t.placeholder = s);
                store(project, terms);
                long missing = targets.stream().filter(t -> !suggestions.containsKey(t)).count();
                if (missing > 0) {
                    MirrorService.getInstance(project).notifyUser("No free placeholder", missing + " term(s) kept their "
                            + "placeholder: every suggestion was taken. Enter one by hand in the Terms tab.", NotificationType.WARNING);
                }
                then.run();
            }
        }.queue();
    }

    private static void store(Project project, List<Term> terms) {
        TermStore.getInstance().setTerms(project, terms);
        MirrorService.getInstance(project).fireTermsChanged();
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        var actionColumn = table.getColumnModel().getColumn(0);
        actionColumn.setCellEditor(new FixEditor());
        actionColumn.setPreferredWidth(JBUI.scale(170));
        table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(170));
        table.getColumnModel().getColumn(2).setPreferredWidth(JBUI.scale(170));
        table.getColumnModel().getColumn(3).setPreferredWidth(JBUI.scale(70));
        table.getColumnModel().getColumn(4).setPreferredWidth(JBUI.scale(420));
        table.getColumnModel().getColumn(4).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus, int row, int col) {
                var c = (JLabel) super.getTableCellRendererComponent(t, value, selected, focus, row, col);
                c.setToolTipText("<html>" + String.join("<br>", rows.get(t.convertRowIndexToModel(row)).messages
                        .stream().map(TermProblemsDialog::escape).toList()) + "</html>");
                return c;
            }
        });
        table.setAutoCreateRowSorter(true);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showDetails();
        });

        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0));
        buttons.add(new JBLabel("For all:"));
        buttons.add(allButton("New Placeholder", Fix.NEW_PLACEHOLDER));
        buttons.add(allButton("Ignore", Fix.IGNORE));
        buttons.add(allButton("Keep", Fix.KEEP));
        buttons.add(new JBLabel("  (with several rows selected: only for those)"));

        var hint = new JBLabel("<html>Invalid terms are skipped when they are kept. A new placeholder occurs nowhere in the "
                + "project and is not used by another term; where it cannot help (a term that is itself an everyday word, "
                + "or is in the list twice), only Keep and Ignore are offered.</html>");
        hint.setBorder(JBUI.Borders.emptyBottom(6));

        var top = new JPanel(new BorderLayout());
        top.add(hint, BorderLayout.NORTH);
        top.add(buttons, BorderLayout.CENTER);
        top.setBorder(JBUI.Borders.emptyBottom(6));

        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        var splitter = new OnePixelSplitter(true, 0.75f);
        splitter.setFirstComponent(ScrollPaneFactory.createScrollPane(table));
        splitter.setSecondComponent(ScrollPaneFactory.createScrollPane(details));

        var panel = new JPanel(new BorderLayout());
        panel.add(top, BorderLayout.NORTH);
        panel.add(splitter, BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(1000, 460));
        if (!rows.isEmpty()) table.setRowSelectionInterval(0, 0);
        return panel;
    }

    /** Sets the action for the selected rows (two or more), otherwise for all rows — where it is allowed. */
    private JButton allButton(String text, Fix fix) {
        var b = new JButton(text);
        b.addActionListener(e -> {
            if (table.isEditing()) table.getCellEditor().stopCellEditing();
            var selected = table.getSelectedRows();
            var targets = new ArrayList<Row>();
            if (selected.length > 1) {
                for (int view : selected) targets.add(rows.get(table.convertRowIndexToModel(view)));
            } else {
                targets.addAll(rows);
            }
            for (var r : targets) {
                if (r.allowed().contains(fix)) r.fix = fix;
            }
            model.fireTableRowsUpdated(0, rows.size() - 1);
        });
        return b;
    }

    private void showDetails() {
        int view = table.getSelectedRow();
        if (view < 0) {
            details.setText("");
            return;
        }
        var r = rows.get(table.convertRowIndexToModel(view));
        details.setText(r.term.real + "  →  " + r.term.placeholder + "\n\n• " + String.join("\n• ", r.messages));
        details.setCaretPosition(0);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** A combo box with the actions allowed for the edited row. */
    private final class FixEditor extends DefaultCellEditor {
        FixEditor() {
            super(new ComboBox<Fix>());
        }

        @Override
        @SuppressWarnings("unchecked")
        public Component getTableCellEditorComponent(JTable t, Object value, boolean selected, int row, int column) {
            var combo = (ComboBox<Fix>) getComponent();
            combo.removeAllItems();
            for (var f : rows.get(t.convertRowIndexToModel(row)).allowed()) combo.addItem(f);
            return super.getTableCellEditorComponent(t, value, selected, row, column);
        }
    }

    private final class RowModel extends AbstractTableModel {
        private final String[] columns = {"Action", "Term", "Placeholder", "Kind", "Problem"};

        @Override
        public int getRowCount() {
            return rows.size();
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
            return column == 0 ? Fix.class : String.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 0;
        }

        @Override
        public Object getValueAt(int row, int column) {
            var r = rows.get(row);
            return switch (column) {
                case 0 -> r.fix;
                case 1 -> r.term.real;
                case 2 -> r.term.placeholder;
                case 3 -> String.valueOf(r.term.kind);
                default -> r.messages.getFirst() + (r.messages.size() > 1 ? "  (+" + (r.messages.size() - 1) + " more)" : "");
            };
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            if (column == 0 && value instanceof Fix f && rows.get(row).allowed().contains(f)) {
                rows.get(row).fix = f;
                fireTableRowsUpdated(row, row);
            }
        }
    }
}
