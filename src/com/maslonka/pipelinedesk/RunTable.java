package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.UIUtil;

import javax.swing.AbstractAction;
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
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/** The runs of the history, or the jobs of a run, which open with a click or the arrow keys to show their steps. */
final class RunTable extends TableView<Row> {
    /** Of the opened rows. */
    final Set<String> open = new HashSet<>();
    /** Whether the runs are of several workflows, so that each has to name its own. */
    boolean mixed;

    private final ListTableModel<Row> model;
    private final Runnable toggled;
    private final Cell cell = new Cell();
    private boolean updating;

    /** {@code toggled} has to call {@link #show} with the rows that are visible now. */
    @SafeVarargs
    RunTable(String title, Runnable toggled, ColumnInfo<Row, String>... columns) {
        this.toggled = toggled;
        TableCellRenderer names = (_, _, selected, _, index, _) -> name(model().getItem(index), selected);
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

    private ListTableModel<Row> model() {
        return model;
    }

    /** A column of plain text, gray or not. */
    static ColumnInfo<Row, String> column(String title, boolean gray, boolean toRight, Function<Row, String> text) {
        Cell cell = new Cell();
        TableCellRenderer renderer = (table, value, selected, _, _, _) -> {
            String content = String.valueOf(value);
            cell.start((RunTable) table, selected);
            if (gray) cell.add(content, Look.GRAY, JBUI.Fonts.smallFont());
            else cell.plain(content);
            return (toRight ? cell.toRight() : cell).done(null);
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

    private Cell name(Row row, boolean selected) {
        CiStatus status = row.status();
        cell.start(this, selected);
        String tip = Ui.html(status == null ? row.title() : status.text + ": " + row.title());
        if (row.level() == 0) {
            CiRun run = row.run();
            return cell.bar().left(14).front(status.icon()).bold("#" + run.number() + " ").gray(status.text.toLowerCase(Locale.ROOT))
                .below(AllIcons.Vcs.Branch, run.branch() + "  ·  " + (mixed ? run.workflow() : run.title())).done(tip);
        }
        cell.left(row.level() == 1 ? 4 : 30).front(status == null ? null : status.icon());
        if (status == null || status == CiStatus.SKIPPED) cell.gray(row.title());
        else cell.plain(row.title());
        // A line that opens says so behind its name.
        if (row.opens()) cell.after(open.contains(row.id()) ? UIUtil.getTreeExpandedIcon() : UIUtil.getTreeCollapsedIcon());
        return cell.done(tip);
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

    /** Keeps the selection; when that row is gone, the row it belonged to is selected. */
    void show(List<Row> rows) {
        Row selected = getSelectedObject();
        updating = true;
        try {
            model.setItems(new ArrayList<>(rows));
            // The table forgets them with its rows.
            for (int i = 0; i < rows.size(); i++) setRowHeight(i, JBUI.scale(rows.get(i).level() == 0 ? 50 : rows.get(i).level() == 1 ? 34 : 28));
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
}
