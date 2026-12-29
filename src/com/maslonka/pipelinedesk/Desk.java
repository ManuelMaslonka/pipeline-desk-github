package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Graphics;

/** What is around the panels: the switch between Jenkins and GitHub, the toolbar and a line at the bottom. */
final class Desk extends BorderLayoutPanel {
    private static final String JENKINS = "Pipeline Desk for Jenkins";
    private static final String GITHUB = "Pipeline Desk for GitHub";

    private final Project project;
    private final FlatButton other;
    private final JBLabel connection = Ui.caption("");
    private final JBLabel left = Ui.caption("");
    private final JBLabel right = Ui.caption("");
    private final JComponent header;
    private final JComponent footer;

    Desk(Project project, JComponent toolbar, JComponent content) {
        this.project = project;
        boolean jenkins = Ui.ID.equals(JENKINS);
        FlatButton first = new FlatButton("Jenkins", Look.icon("jenkins"), jenkins ? null : Look.GRAY, jenkins);
        FlatButton second = new FlatButton("GitHub Actions", Look.icon("github"), jenkins ? Look.GRAY : null, !jenkins);
        other = jenkins ? second : first;
        other.addActionListener(_ -> {
            ToolWindow found = otherDesk();
            if (found != null) found.activate(null);
            else ShowSettingsUtil.getInstance().showSettingsDialog(project, "Plugins");
        });
        JBLabel name = new JBLabel("Pipeline Desk", Look.icon("desk"), JBLabel.LEADING);
        name.setIconTextGap(JBUI.scale(8));
        name.setFont(JBUI.Fonts.label().biggerOn(1).asBold());
        name.setBorder(JBUI.Borders.emptyRight(18));
        JPanel names = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0));
        names.setOpaque(false);
        for (Component each : new Component[]{name, first, second}) names.add(each);
        header = bar(names, connection, JBUI.Borders.compound(JBUI.Borders.customLineBottom(Look.LINE), JBUI.Borders.empty(8, 10)));
        footer = bar(left, right, JBUI.Borders.compound(JBUI.Borders.customLineTop(Look.LINE), JBUI.Borders.empty(3, 4)));
        toolbar.setBorder(JBUI.Borders.compound(JBUI.Borders.customLineBottom(Look.LINE), JBUI.Borders.empty(6, 8)));
        addToTop(new BorderLayoutPanel().addToTop(header).addToCenter(toolbar)).addToCenter(content).addToBottom(footer);
    }

    private static JComponent bar(JComponent left, JComponent right, Border border) {
        BorderLayoutPanel bar = new BorderLayoutPanel().addToCenter(left).addToRight(right);
        bar.setBackground(Look.BAR);
        bar.setBorder(border);
        return bar;
    }

    /** The tool window of the other plugin, null when that one is not installed. */
    private ToolWindow otherDesk() {
        return ToolWindowManager.getInstance(project).getToolWindow(Ui.ID.equals(JENKINS) ? GITHUB : JENKINS);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        other.setToolTipText(otherDesk() != null ? null : "Needs the plugin " + (Ui.ID.equals(JENKINS) ? GITHUB : JENKINS));
    }

    /** A low tool window belongs to the runs. */
    @Override
    public void doLayout() {
        boolean room = getHeight() >= JBUI.scale(300);
        header.setVisible(room);
        footer.setVisible(room);
        super.doLayout();
    }

    void connected(String to) {
        connection("Connected · " + to, Look.GREEN);
    }

    void connection(String text, Color color) {
        connection.setIcon(new Dot(color));
        connection.setIconTextGap(JBUI.scale(8));
        connection.setText(text);
    }

    void footer(String left, String right) {
        this.left.setText(left);
        this.right.setText(right);
    }

    /** A button with three dots that opens {@code menu}. */
    static JComponent more(ActionGroup menu, String title) {
        FlatButton button = new FlatButton("", AllIcons.Actions.MoreHorizontal, null, false);
        button.setToolTipText(title);
        button.getAccessibleContext().setAccessibleName(title);
        button.addActionListener(_ -> ActionManager.getInstance().createActionPopupMenu(Ui.ID, menu)
            .getComponent().show(button, 0, button.getHeight()));
        return button;
    }

    private record Dot(Color color) implements Icon {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Look.round(g, x, y, getIconWidth(), getIconHeight(), color, null);
        }

        @Override
        public int getIconWidth() {
            return JBUI.scale(6);
        }

        @Override
        public int getIconHeight() {
            return JBUI.scale(6);
        }
    }
}
