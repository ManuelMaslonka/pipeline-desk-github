package com.maslonka.pipelinedesk;

import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.JTabbedPane;
import javax.swing.plaf.basic.BasicTabbedPaneUI;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;

/** Tabs whose names stand on a line, the selected one is underlined. */
final class FlatTabs extends JTabbedPane {
    FlatTabs() {
        setOpaque(false);
        setBorder(JBUI.Borders.empty(0, 16, 8, 16));
    }

    @Override
    public void updateUI() {
        setUI(new Flat());
        setFont(JBUI.Fonts.label());
    }

    private static final class Flat extends BasicTabbedPaneUI {
        @Override
        protected void installDefaults() {
            super.installDefaults();
            tabInsets = JBUI.insets(9, 0, 9, 18);
            tabAreaInsets = JBUI.emptyInsets();
            selectedTabPadInsets = JBUI.emptyInsets();
            contentBorderInsets = new Insets(JBUI.scale(1), 0, 0, 0);
        }

        @Override
        protected boolean shouldRotateTabRuns(int placement) {
            return false;
        }

        @Override
        protected void paintTab(Graphics graphics, int placement, Rectangle[] tabs, int index, Rectangle icon, Rectangle text) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                GraphicsUtil.setupAntialiasing(g);
                Rectangle tab = tabs[index];
                boolean selected = tabPane.getSelectedIndex() == index;
                String title = tabPane.getTitleAt(index);
                g.setFont(tabPane.getFont());
                FontMetrics metrics = g.getFontMetrics();
                int width = metrics.stringWidth(title);
                int y = tab.y + (tab.height - metrics.getHeight()) / 2;
                if (selected && tabPane.isFocusOwner()) Look.round(g, tab.x - JBUI.scale(4), y - JBUI.scale(2), width + JBUI.scale(8), metrics.getHeight() + JBUI.scale(4), Look.SELECTED, null);
                g.setColor(selected || getRolloverTab() == index ? UIUtil.getLabelForeground() : Look.GRAY);
                g.drawString(title, tab.x, y + metrics.getAscent());
                if (selected) {
                    g.setColor(Look.ACCENT);
                    g.fillRect(tab.x, tab.y + tab.height - JBUI.scale(2), width, JBUI.scale(2));
                }
            } finally {
                g.dispose();
            }
        }

        @Override
        protected void paintContentBorder(Graphics g, int placement, int selected) {
            Insets insets = tabPane.getInsets();
            g.setColor(Look.LINE);
            g.fillRect(insets.left, insets.top + calculateTabAreaHeight(placement, runCount, maxTabHeight), tabPane.getWidth() - insets.left - insets.right, JBUI.scale(1));
        }
    }
}
