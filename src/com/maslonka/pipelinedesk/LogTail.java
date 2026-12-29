package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.components.BorderLayoutPanel;

import java.awt.event.ActionListener;

/** The last lines of a log in a box. */
final class LogTail extends BorderLayoutPanel {
    private static final int LINES = 6;

    private final JBLabel title = new JBLabel("Latest output", AllIcons.Debugger.Console, JBLabel.LEADING);
    private final JBTextArea lines = new JBTextArea();

    LogTail(Runnable open) {
        ActionLink link = new ActionLink("Open log", (ActionListener) _ -> open.run());
        link.setFont(JBUI.Fonts.smallFont());
        title.setFont(JBUI.Fonts.label().asBold());
        title.setIconTextGap(JBUI.scale(8));
        BorderLayoutPanel header = new BorderLayoutPanel().addToCenter(title).addToRight(link);
        header.setOpaque(false);
        header.setBorder(JBUI.Borders.compound(JBUI.Borders.customLineBottom(Look.LINE), JBUI.Borders.empty(8, 13)));
        lines.setEditable(false);
        lines.setOpaque(false);
        lines.setForeground(Look.GRAY);
        lines.setFont(EditorColorsManager.getInstance().getGlobalScheme().getFont(EditorFontType.CONSOLE_PLAIN));
        lines.setBorder(JBUI.Borders.empty(10, 13, 12, 13));
        lines.getAccessibleContext().setAccessibleName("Latest output");
        setBorder(JBUI.Borders.emptyTop(18));
        addToCenter(new Look.Box().addToTop(header).addToCenter(lines));
    }

    /** {@code of} says whose output it is, it may be empty. */
    void show(String of, String text) {
        title.setToolTipText(of.isEmpty() ? null : "Of " + of);
        lines.setText(text);
        setVisible(!text.isEmpty());
        lines.setCaretPosition(0);
        // The box is as high as its text.
        if (getParent() != null) getParent().revalidate();
    }

    /** The last lines of {@code text} up to the position {@code end}. */
    static String last(String text, int end) {
        String shown = text.substring(0, end).stripTrailing();
        int start = shown.length();
        for (int i = 0; i < LINES && start >= 0; i++) start = shown.lastIndexOf('\n', start - 1);
        return shown.substring(start + 1);
    }
}
