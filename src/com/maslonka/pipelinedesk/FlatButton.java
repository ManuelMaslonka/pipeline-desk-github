package com.maslonka.pipelinedesk;

import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.Icon;
import javax.swing.JButton;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;

/** An icon and a text without a border. */
final class FlatButton extends JButton {
    private final Color color;
    /** The one of several buttons that is chosen. */
    private final boolean chosen;

    /** {@code text} may be empty, {@code color} is the one of the text or null. */
    FlatButton(String text, Icon icon, Color color, boolean chosen) {
        super(text, icon);
        this.color = color;
        this.chosen = chosen;
        setOpaque(false);
        setBorder(JBUI.Borders.empty());
        setRolloverEnabled(true);
        // A click does not take the focus from the table, the Tab key still gets here.
        setRequestFocusEnabled(false);
    }

    private int text() {
        return getText().isEmpty() ? 0 : JBUI.scale(8) + getFontMetrics(JBUI.Fonts.label()).stringWidth(getText());
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(JBUI.scale(getText().isEmpty() ? 12 : 20) + getIcon().getIconWidth() + text(), JBUI.scale(28));
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    @Override
    public Dimension getMaximumSize() {
        return getPreferredSize();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            GraphicsUtil.setupAntialiasing(g);
            int height = getHeight();
            if (chosen) Look.round(g, 0, 0, getWidth(), height, Look.SELECTED, null);
            else if (isEnabled() && (getModel().isRollover() || isFocusOwner())) {
                Look.round(g, 0, 0, getWidth(), height, JBUI.CurrentTheme.ActionButton.hoverBackground(), isFocusOwner() ? Look.ACCENT : null);
            }
            Icon icon = getIcon();
            Composite full = g.getComposite();
            if (!isEnabled()) g.setComposite(AlphaComposite.SrcOver.derive(0.35f));
            int x = (getWidth() - icon.getIconWidth() - text()) / 2;
            icon.paintIcon(this, g, x, (height - icon.getIconHeight()) / 2);
            g.setComposite(full);
            g.setFont(JBUI.Fonts.label());
            g.setColor(!isEnabled() ? UIUtil.getLabelDisabledForeground() : color != null ? color : UIUtil.getLabelForeground());
            FontMetrics metrics = g.getFontMetrics();
            g.drawString(getText(), x + icon.getIconWidth() + JBUI.scale(8), (height - metrics.getHeight()) / 2 + metrics.getAscent());
        } finally {
            g.dispose();
        }
    }
}
