package com.maslonka.pipelinedesk;

import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;

/** A few numbers next to each other, each below its name. */
final class Cards extends BorderLayoutPanel {
    private final List<JBLabel> values = new ArrayList<>();

    Cards(String... names) {
        JPanel all = new JPanel(new GridLayout(1, 0));
        all.setOpaque(false);
        for (String name : names) {
            JBLabel title = new JBLabel(name);
            title.setFont(JBUI.Fonts.smallFont());
            title.setForeground(Look.GRAY);
            JBLabel value = new JBLabel(" ");
            value.setFont(JBUI.Fonts.label().biggerOn(2).asBold());
            values.add(value);
            BorderLayoutPanel card = new BorderLayoutPanel(0, JBUI.scale(2)).addToTop(title).addToCenter(value);
            card.setOpaque(false);
            var space = JBUI.Borders.empty(9, 13);
            card.setBorder(all.getComponentCount() == 0 ? space : JBUI.Borders.compound(JBUI.Borders.customLineLeft(Look.LINE), space));
            all.add(card);
        }
        setBorder(JBUI.Borders.empty(0, 16, 8, 16));
        addToCenter(new Look.Box().addToCenter(all));
    }

    /** {@code color} may be null. */
    void show(int card, String value, Color color) {
        values.get(card).setText(value.isEmpty() ? "–" : value);
        values.get(card).setForeground(color == null ? UIUtil.getLabelForeground() : color);
    }
}
