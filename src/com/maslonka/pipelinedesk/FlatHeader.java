package com.maslonka.pipelinedesk;

import com.intellij.util.ui.JBUI;

import javax.swing.JTable;
import javax.swing.plaf.basic.BasicTableHeaderUI;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import java.awt.Dimension;
import java.awt.Graphics;

/** Small gray names above the columns of a table. */
final class FlatHeader extends JTableHeader {
    private final int left;
    private final boolean lastToRight;

    private FlatHeader(JTable table, int left, boolean lastToRight) {
        super(table.getColumnModel());
        this.left = left;
        this.lastToRight = lastToRight;
        setReorderingAllowed(false);
    }

    /** {@code left} is where the first name starts. */
    static void install(JTable table, int left, boolean lastToRight) {
        table.setTableHeader(new FlatHeader(table, left, lastToRight));
        table.setShowVerticalLines(false);
        table.setShowHorizontalLines(true);
        table.setGridColor(Look.LINE);
    }

    @Override
    public void updateUI() {
        setUI(new BasicTableHeaderUI());
    }

    @Override
    protected TableCellRenderer createDefaultRenderer() {
        Cell cell = new Cell();
        return (table, value, _, _, _, column) -> {
            cell.start(this, false).left(column == 0 ? left : 4).add(String.valueOf(value), Look.GRAY, JBUI.Fonts.smallFont());
            return (lastToRight && column == table.getColumnCount() - 1 ? cell.toRight() : cell).done(null);
        };
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(super.getPreferredSize().width, JBUI.scale(34));
    }

    @Override
    protected void paintComponent(Graphics g) {
        if (getTable() != null) setBackground(getTable().getBackground());
        super.paintComponent(g);
        g.setColor(Look.LINE);
        g.fillRect(0, getHeight() - 1, getWidth(), 1);
    }
}
