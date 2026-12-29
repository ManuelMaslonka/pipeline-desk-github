package com.maslonka.pipelinedesk;

import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.ColoredTableCellRenderer;
import com.intellij.ui.RowIcon;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.EmptyIcon;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;

import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.table.TableCellRenderer;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/** Runs, jobs and steps as a table whose rows open with a click or the arrow keys to show what belongs to them. */
final class RunTable extends TableView<Row> {
    /** Of the opened rows. */
    final Set<String> open = new HashSet<>();

    private final Set<String> seen = new HashSet<>();
    private final ListTableModel<Row> model;
    /** The level that is not indented. */
    private final int root;
    private final Runnable toggled;
    private boolean updating;

    /** {@code toggled} has to call {@link #show} with the rows that are visible now. */
    @SafeVarargs
    RunTable(String title, int root, Runnable toggled, ColumnInfo<Row, String>... columns) {
        this.root = root;
        this.toggled = toggled;
        TableCellRenderer names = new NameRenderer();
        ColumnInfo<Row, String> name = new ColumnInfo<>(title) {
            @Override
            public String valueOf(Row row) {
                return row.title();
            }

            @Override
            public TableCellRenderer getRenderer(Row row) {
                return names;
            }
        };
        model = new ListTableModel<>(Stream.concat(Stream.of(name), Arrays.stream(columns)).toArray(ColumnInfo[]::new));
        setModelAndUpdateColumns(model);
        getSelectionModel().setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        setShowGrid(false);
        putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        MouseAdapter click = new MouseAdapter() {
            private String pressed;

            @Override
            public void mousePressed(MouseEvent e) {
                Row row = at(e);
                pressed = row == null || e.getButton() != MouseEvent.BUTTON1 || e.isPopupTrigger() || e.getClickCount() > 1 ? null : row.id();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                Row row = at(e);
                if (row != null && row.id().equals(pressed)) toggle(row, !open.contains(pressed));
            }
        };
        addMouseListener(click);
        key(KeyEvent.VK_RIGHT, "openRow", () -> {
            Row row = getSelectedObject();
            if (row != null) toggle(row, true);
        });
        key(KeyEvent.VK_LEFT, "closeRow", () -> {
            Row row = getSelectedObject();
            if (row == null) return;
            if (open.contains(row.id())) toggle(row, false);
            else select(parent(row.id()));
        });
    }

    /** A plain text column; {@code icon} may be null. */
    static ColumnInfo<Row, String> column(String title, Icon icon, Function<Row, String> text) {
        TableCellRenderer renderer = new ColoredTableCellRenderer() {
            @Override
            protected void customizeCellRenderer(@NotNull JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
                String content = String.valueOf(value);
                if (icon != null && !content.isEmpty()) setIcon(icon);
                // Extends the selection under the icon.
                setFocusBorderAroundIcon(true);
                append(content, SimpleTextAttributes.GRAYED_ATTRIBUTES);
            }
        };
        return new ColumnInfo<>(title) {
            @Override
            public String valueOf(Row row) {
                return text.apply(row);
            }

            @Override
            public TableCellRenderer getRenderer(Row row) {
                return renderer;
            }
        };
    }

    private void key(int code, String name, Runnable perform) {
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, 0), name);
        getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                perform.run();
            }
        });
    }

    void widths(int... widths) {
        for (int i = 0; i < widths.length; i++) getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
    }

    void onSelect(Runnable selected) {
        getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updating) selected.run();
        });
    }

    private Row at(MouseEvent e) {
        int index = rowAtPoint(e.getPoint());
        return index < 0 ? null : model.getItem(index);
    }

    private void toggle(Row row, boolean expand) {
        if (row.opens() && (expand ? open.add(row.id()) : open.remove(row.id()))) toggled.run();
    }

    /** Jobs that need attention open by themselves, but only once, so that they can be closed. */
    void openNews(CiRun run, List<CiJob> jobs) {
        for (CiJob job : jobs) {
            Row row = new Row(run, job, -1, null);
            if (job.status() != CiStatus.QUEUED && seen.add(row.id()) && (job.status() == CiStatus.FAILED || job.status() == CiStatus.RUNNING)) {
                open.add(row.id());
            }
        }
    }

    /** Keeps the selection; when that row is gone, the row it belonged to is selected. */
    void show(List<Row> rows) {
        Row selected = getSelectedObject();
        updating = true;
        try {
            model.setItems(new ArrayList<>(rows));
            for (String id = selected == null ? "" : selected.id(); !id.isEmpty(); id = parent(id)) if (select(id)) break;
        } finally {
            updating = false;
        }
    }

    boolean select(String id) {
        for (int i = 0; i < model.getRowCount(); i++) {
            if (!model.getItem(i).id().equals(id)) continue;
            setRowSelectionInterval(i, i);
            return true;
        }
        return false;
    }

    private static String parent(String id) {
        return id.substring(0, Math.max(0, id.lastIndexOf('/')));
    }

    private final class NameRenderer extends ColoredTableCellRenderer {
        @Override
        protected void customizeCellRenderer(@NotNull JTable table, Object value, boolean selected, boolean hasFocus, int index, int column) {
            Row row = model.getItem(index);
            CiStatus status = row.status();
            Icon collapsed = UIUtil.getTreeCollapsedIcon();
            Icon none = EmptyIcon.create(collapsed);
            List<Icon> icons = new ArrayList<>();
            for (int i = root; i < row.level(); i++) icons.add(none);
            icons.add(!row.opens() ? none : open.contains(row.id()) ? UIUtil.getTreeExpandedIcon() : collapsed);
            if (status != null) icons.add(status.icon());
            RowIcon icon = new RowIcon(icons.size(), com.intellij.ui.icons.RowIcon.Alignment.CENTER);
            for (int i = 0; i < icons.size(); i++) icon.setIcon(icons.get(i), i);
            setIcon(icon);
            // Extends the selection under the icon.
            setFocusBorderAroundIcon(true);
            boolean gray = status == null || status == CiStatus.SKIPPED;
            append(row.title(), gray ? SimpleTextAttributes.GRAYED_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
            if (row.level() == 0) append("  #" + row.run().number(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            else if (status != null && status != CiStatus.SUCCESS) append("  " + status.text, SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
            setToolTipText(Ui.html(status == null ? row.title() : status.text + ": " + row.title()));
        }
    }
}
