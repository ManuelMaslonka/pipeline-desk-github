package com.maslonka.pipelinedesk;

import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;

import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.table.TableCellRenderer;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;

/** The header above the bars of a timeline. */
final class AxisHeader extends JComponent implements TableCellRenderer {
    @Override
    public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
        return this;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D paint = (Graphics2D) g.create();
        try {
            GraphicsUtil.setupAntialiasing(paint);
            paint.setFont(JBUI.Fonts.smallFont());
            paint.setColor(Look.GRAY);
            FontMetrics metrics = paint.getFontMetrics();
            int y = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
            for (int quarter = 0; quarter <= 4; quarter++) {
                String text = quarter * 25 + "%";
                paint.drawString(text, (getWidth() - metrics.stringWidth(text)) * quarter / 4, y);
            }
        } finally {
            paint.dispose();
        }
    }
}
