package com.maslonka.pipelinedesk;

import com.intellij.openapi.util.IconLoader;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.stream.IntStream;

/** The colors and shapes that Pipeline Desk for Jenkins and Pipeline Desk for GitHub have in common. */
final class Look {
    /** Behind the header and the footer. */
    static final Color BAR = new JBColor(0xF7F8FA, 0x25262A);
    static final Color BOX = new JBColor(0xF9FAFB, 0x212225);
    static final Color LINE = new JBColor(0xE4E6EB, 0x2E3035);
    static final Color SELECTED = new JBColor(0xDDE6FB, 0x2C3851);
    static final Color ACCENT = new JBColor(0x3574F0, 0x708DF0);
    static final Color GRAY = new JBColor(0x6C707E, 0x868A91);
    static final Color GREEN = new JBColor(0x208A3C, 0x6BA071);
    static final Color RED = new JBColor(0xDB3B4B, 0xD27271);
    static final Color AMBER = new JBColor(0xA46704, 0xD6AE58);

    static final Icon RUNNING = new AnimatedIcon(90, IntStream.range(0, 12).mapToObj(Arc::new).toArray(Icon[]::new));

    private Look() {}

    static Icon icon(String name) {
        return IconLoader.getIcon("/icons/look/" + name + ".svg", Look.class);
    }

    static void round(Graphics g, int x, int y, int width, int height, Color fill, Color border) {
        Graphics2D paint = (Graphics2D) g.create();
        try {
            GraphicsUtil.setupAAPainting(paint);
            int arc = JBUI.scale(8);
            paint.setColor(fill);
            paint.fillRoundRect(x, y, width, height, arc, arc);
            if (border != null) {
                paint.setColor(border);
                paint.drawRoundRect(x, y, width - 1, height - 1, arc, arc);
            }
        } finally {
            paint.dispose();
        }
    }

    /** A quarter of a circle that goes round. */
    private record Arc(int frame) implements Icon {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D paint = (Graphics2D) g.create();
            try {
                GraphicsUtil.setupAAPainting(paint);
                paint.setStroke(new BasicStroke(JBUI.scale(1) * 1.4f));
                int gap = JBUI.scale(2);
                int size = getIconWidth() - 2 * gap;
                paint.setColor(new JBColor(0xD3D5DB, 0x43454A));
                paint.drawOval(x + gap, y + gap, size, size);
                paint.setColor(ACCENT);
                paint.drawArc(x + gap, y + gap, size, size, 90 - frame * 30, -90);
            } finally {
                paint.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return JBUI.scale(16);
        }

        @Override
        public int getIconHeight() {
            return JBUI.scale(16);
        }
    }

    /** A panel with round corners and a thin border. */
    static class Box extends BorderLayoutPanel {
        Box() {
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g) {
            round(g, 0, 0, getWidth(), getHeight(), BOX, LINE);
        }
    }
}
