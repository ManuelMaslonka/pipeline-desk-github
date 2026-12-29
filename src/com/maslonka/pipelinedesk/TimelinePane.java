package com.maslonka.pipelinedesk;

import com.intellij.ui.ScrollPaneFactory;
import com.intellij.util.ui.JBUI;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;

/** A table with the end of a log right below its last row. */
final class TimelinePane extends JPanel {
    private final JTable table;
    private final JScrollPane scroll;
    private final JComponent tail;

    TimelinePane(JTable table, JComponent tail) {
        super(null);
        this.table = table;
        this.tail = tail;
        scroll = ScrollPaneFactory.createScrollPane(table, true);
        add(scroll);
        add(tail);
        table.getModel().addTableModelListener(_ -> revalidate());
    }

    @Override
    public void doLayout() {
        int width = getWidth();
        int height = getHeight();
        int wanted = tail.isVisible() ? tail.getPreferredSize().height : 0;
        // A few stages matter more than the log.
        int below = height - wanted < JBUI.scale(170) ? 0 : wanted;
        int rows = table.getRowCount() == 0 ? height : table.getTableHeader().getPreferredSize().height + table.getPreferredSize().height + JBUI.scale(2);
        int above = Math.min(rows, height - below);
        scroll.setBounds(0, 0, width, above);
        tail.setBounds(0, above, width, below);
    }
}
