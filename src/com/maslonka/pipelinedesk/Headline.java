package com.maslonka.pipelinedesk;

import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.Icon;
import javax.swing.JPanel;
import java.awt.FlowLayout;

/** The name and the state of a run, with a few facts below. */
final class Headline extends BorderLayoutPanel {
    private final JBLabel state = new JBLabel();
    private final Cell name = new Cell();
    private final FlatButton open = new FlatButton("", Look.icon("external"), null, false);

    Headline(Runnable browse, JBLabel... facts) {
        JPanel below = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        for (JBLabel fact : facts) below.add(fact);
        BorderLayoutPanel texts = new BorderLayoutPanel(0, JBUI.scale(3)).addToTop(name).addToCenter(below);
        // A long name is cut off instead of pushing the button out.
        texts.setMinimumSize(JBUI.size(50, 0));
        state.setVerticalAlignment(JBLabel.TOP);
        state.setBorder(JBUI.Borders.empty(5, 2, 0, 10));
        open.setToolTipText("Open in browser");
        open.getAccessibleContext().setAccessibleName("Open in browser");
        open.addActionListener(_ -> browse.run());
        addToLeft(state).addToCenter(texts).addToRight(new BorderLayoutPanel().addToTop(open));
        setBorder(JBUI.Borders.empty(14, 16));
        show(null, "", "", null);
    }

    static JBLabel fact(Icon icon) {
        JBLabel label = new JBLabel(icon);
        label.setFont(JBUI.Fonts.smallFont());
        label.setForeground(Look.GRAY);
        label.setBorder(JBUI.Borders.emptyRight(12));
        return label;
    }

    static void set(JBLabel fact, String text) {
        fact.setText(text);
        fact.setVisible(!text.isEmpty());
    }

    /** {@code icon} is null when nothing is selected. */
    void show(Icon icon, String title, String number, String tip) {
        state.setIcon(icon);
        open.setVisible(icon != null);
        var font = JBUI.Fonts.label().biggerOn(4).asBold();
        name.start(this, false).left(0).add(title.isEmpty() ? " " : title + " ", UIUtil.getLabelForeground(), font).add(number, Look.GRAY, font).done(tip);
        name.revalidate();
        name.repaint();
    }
}
