package com.maslonka.pipelinedesk;

import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Draws a cell of a list or a table: an icon, one or two lines of text and an icon at the end. It is a label only for screen readers. */
final class Cell extends JLabel {
    private record Part(String text, Color color, Font font) {}

    private final List<Part> first = new ArrayList<>();
    private final List<Part> second = new ArrayList<>();
    private int left;
    private Icon front;
    private Icon below;
    private Icon after;
    private Icon end;
    private boolean selected;
    private boolean round;
    private boolean bar;
    private boolean toRight;

    Cell() {
        // The names come from a server.
        putClientProperty("html.disable", Boolean.TRUE);
    }

    /** Forgets the last cell. */
    Cell start(JComponent owner, boolean selected) {
        first.clear();
        second.clear();
        front = below = after = end = null;
        round = bar = toRight = false;
        left = JBUI.scale(4);
        this.selected = selected;
        setBackground(owner.getBackground());
        setToolTipText(null);
        return this;
    }

    Cell left(int unscaled) {
        left = JBUI.scale(unscaled);
        return this;
    }

    Cell front(Icon icon) {
        front = icon;
        return this;
    }

    Cell plain(String text) {
        first.add(new Part(text, UIUtil.getLabelForeground(), JBUI.Fonts.label()));
        return this;
    }

    Cell bold(String text) {
        first.add(new Part(text, UIUtil.getLabelForeground(), JBUI.Fonts.label().asBold()));
        return this;
    }

    Cell gray(String text) {
        first.add(new Part(text, Look.GRAY, JBUI.Fonts.label()));
        return this;
    }

    Cell add(String text, Color color, Font font) {
        first.add(new Part(text, color, font));
        return this;
    }

    Cell below(Icon icon, String text) {
        below = icon;
        second.add(new Part(text, Look.GRAY, JBUI.Fonts.smallFont()));
        return this;
    }

    /** An icon behind the text. */
    Cell after(Icon icon) {
        after = icon;
        return this;
    }

    /** An icon at the right edge. */
    Cell end(Icon icon) {
        end = icon;
        return this;
    }

    /** The selection has round corners and does not touch the edges. */
    Cell round() {
        round = true;
        return this;
    }

    /** The selection starts with a bar. */
    Cell bar() {
        bar = true;
        return this;
    }

    Cell toRight() {
        toRight = true;
        return this;
    }

    Cell done(String tip) {
        setToolTipText(tip);
        setText(text(first) + (second.isEmpty() ? "" : ", " + text(second)));
        return this;
    }

    private static String text(List<Part> parts) {
        return parts.stream().map(Part::text).collect(Collectors.joining());
    }

    private int width(List<Part> parts) {
        return parts.stream().mapToInt(it -> getFontMetrics(it.font()).stringWidth(it.text())).sum();
    }

    private int height(List<Part> parts) {
        return parts.stream().mapToInt(it -> getFontMetrics(it.font()).getHeight()).max().orElse(0);
    }

    private static int space(Icon icon) {
        return icon == null ? 0 : icon.getIconWidth() + JBUI.scale(10);
    }

    private int indentBelow() {
        return below == null ? 0 : below.getIconWidth() + JBUI.scale(5);
    }

    @Override
    public Dimension getPreferredSize() {
        // Called by the constructor of the label, before there are any lines.
        if (first == null) return super.getPreferredSize();
        int text = Math.max(width(first) + space(after), indentBelow() + width(second));
        return new Dimension(left + space(front) + text + space(end) + JBUI.scale(4), height(first) + height(second) + JBUI.scale(6));
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            GraphicsUtil.setupAntialiasing(g);
            int width = getWidth();
            int height = getHeight();
            g.setColor(selected && !round ? Look.SELECTED : getBackground());
            g.fillRect(0, 0, width, height);
            if (selected && round) Look.round(g, JBUI.scale(8), 0, width - JBUI.scale(16), height, Look.SELECTED, null);
            if (selected && bar) {
                g.setColor(Look.ACCENT);
                g.fillRect(0, 0, JBUI.scale(3), height);
            }
            int right = width - JBUI.scale(4);
            if (end != null) {
                right -= JBUI.scale(14) + end.getIconWidth();
                end.paintIcon(this, g, right, (height - end.getIconHeight()) / 2);
                right -= JBUI.scale(6);
            }
            int x = left;
            if (front != null) front.paintIcon(this, g, x, (height - front.getIconHeight()) / 2);
            x += space(front);
            int gap = second.isEmpty() ? 0 : JBUI.scale(3);
            int top = (height - height(first) - gap - height(second)) / 2;
            if (toRight) x = Math.max(x, right - width(first));
            int stop = paint(g, first, x, top, right - space(after));
            if (after != null) after.paintIcon(this, g, stop + JBUI.scale(6), top + (height(first) - after.getIconHeight()) / 2);
            top += height(first) + gap;
            if (below != null) below.paintIcon(this, g, x, top + (height(second) - below.getIconHeight()) / 2);
            paint(g, second, x + indentBelow(), top, right);
        } finally {
            g.dispose();
        }
    }

    /** Cuts off what does not fit and returns where the text ends. */
    private int paint(Graphics2D g, List<Part> parts, int x, int top, int right) {
        int ascent = parts.stream().mapToInt(it -> getFontMetrics(it.font()).getAscent()).max().orElse(0);
        for (Part part : parts) {
            FontMetrics metrics = getFontMetrics(part.font());
            String shown = SwingUtilities.layoutCompoundLabel(metrics, part.text(), null, CENTER, LEFT, CENTER, LEFT,
                new Rectangle(0, 0, Math.max(0, right - x), metrics.getHeight()), new Rectangle(), new Rectangle(), 0);
            g.setFont(part.font());
            g.setColor(part.color());
            g.drawString(shown, x, top + ascent);
            x += metrics.stringWidth(shown);
            if (!shown.equals(part.text())) break;
        }
        return x;
    }
}
