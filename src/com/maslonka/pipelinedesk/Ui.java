package com.maslonka.pipelinedesk;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.ex.CustomComponentAction;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentManager;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.components.BorderLayoutPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** What the panels share. */
final class Ui {
    /** Of the tool window and of the notifications. */
    static final String ID = "Pipeline Desk for GitHub";

    static final Icon WORKFLOW = IconLoader.getIcon("/icons/pipelineDesk.svg", Ui.class);

    private static final Key<String> TAB = Key.create("PipelineDesk.tab");

    private Ui() {}

    static AnAction action(String text, Icon icon, BooleanSupplier enabled, Runnable perform) {
        return new DumbAwareAction(text, null, icon) {
            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                e.getPresentation().setEnabled(enabled.getAsBoolean());
            }

            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                perform.run();
            }
        };
    }

    /** A button of the toolbar with its name next to the icon; {@code color} may be null. */
    static AnAction tool(String text, Icon icon, Color color, BooleanSupplier enabled, Runnable perform) {
        return new Tool(text, icon, color, enabled, perform);
    }

    private static final class Tool extends DumbAwareAction implements CustomComponentAction {
        private final Color color;
        private final BooleanSupplier enabled;
        private final Runnable perform;

        Tool(String text, Icon icon, Color color, BooleanSupplier enabled, Runnable perform) {
            super(text, null, icon);
            this.color = color;
            this.enabled = enabled;
            this.perform = perform;
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            e.getPresentation().setEnabled(enabled.getAsBoolean());
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            perform.run();
        }

        @Override
        public @NotNull JComponent createCustomComponent(@NotNull Presentation presentation, @NotNull String place) {
            FlatButton button = new FlatButton(presentation.getText(), presentation.getIcon(), color, false);
            button.addActionListener(_ -> {
                // The state can be older than the last refresh.
                if (enabled.getAsBoolean()) perform.run();
            });
            return button;
        }

        @Override
        public void updateCustomComponent(@NotNull JComponent component, @NotNull Presentation presentation) {
            component.setEnabled(presentation.isEnabled());
        }
    }

    static JComponent toolbar(JComponent target, boolean horizontal, DefaultActionGroup actions) {
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar(ID, actions, horizontal);
        toolbar.setTargetComponent(target);
        return toolbar.getComponent();
    }

    /** Small gray text that says what is below. */
    static JBLabel caption(String text) {
        JBLabel label = new JBLabel(text);
        label.setFont(JBUI.Fonts.smallFont());
        label.setForeground(Look.GRAY);
        label.setBorder(JBUI.Borders.empty(4, 10));
        return label;
    }

    /** The name of a column of the tool window with something at its right end. */
    static JComponent heading(String text, JComponent right) {
        JBLabel label = new JBLabel(text);
        label.setFont(JBUI.Fonts.label().asBold());
        BorderLayoutPanel heading = new BorderLayoutPanel().addToCenter(label).addToRight(right);
        heading.setBorder(JBUI.Borders.empty(8, 14, 4, 8));
        heading.setPreferredSize(new Dimension(0, JBUI.scale(42)));
        return heading;
    }

    /** With the space around it that all fields have. */
    static JComponent spaced(JComponent field) {
        BorderLayoutPanel panel = new BorderLayoutPanel().addToCenter(field);
        panel.setBorder(JBUI.Borders.empty(0, 10, 10, 10));
        return panel;
    }

    static void onDoubleClick(JComponent component, Runnable perform) {
        new DoubleClickListener() {
            @Override
            protected boolean onDoubleClick(@NotNull MouseEvent event) {
                perform.run();
                return true;
            }
        }.installOn(component);
    }

    /** Opens a closable tab of the tool window; {@code reuse} gets the one that already shows {@code key}. */
    static <T extends JComponent & Disposable> void openTab(Project project, String key, String title, Supplier<T> create, Consumer<JComponent> reuse) {
        ToolWindow toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ID);
        if (toolWindow == null) return;
        ContentManager manager = toolWindow.getContentManager();
        Content content = null;
        for (Content open : manager.getContents()) if (key.equals(open.getUserData(TAB))) content = open;
        if (content == null) {
            T panel = create.get();
            content = manager.getFactory().createContent(panel, title, false);
            content.setDisposer(panel);
            content.putUserData(TAB, key);
            manager.addContent(content);
        } else {
            reuse.accept(content.getComponent());
        }
        manager.setSelectedContent(content, true);
    }

    static void configure(Project project) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, CiConfigurable.class);
    }

    /** {@code 09:32} for today, then {@code Yesterday} and {@code Dec 17}. */
    static String when(long millis) {
        LocalDate day = LocalDate.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault());
        LocalDate today = LocalDate.now();
        if (day.equals(today)) return DateFormatUtil.formatTime(millis);
        if (day.equals(today.minusDays(1))) return "Yesterday";
        return DateTimeFormatter.ofPattern(day.getYear() == today.getYear() ? "MMM d" : "MMM d, yyyy", Locale.ENGLISH).format(day);
    }

    /** {@code 12s}, {@code 3m 38s}, {@code 1h 05m}. */
    private static String seconds(long seconds) {
        if (seconds < 60) return seconds + "s";
        if (seconds < 3600) return "%dm %02ds".formatted(seconds / 60, seconds % 60);
        return "%dh %02dm".formatted(seconds / 3600, seconds / 60 % 60);
    }

    /** Empty when it is null. The servers tell whole seconds only. */
    static String duration(Duration time) {
        return time == null ? "" : time.toSeconds() < 1 ? "< 1s" : seconds(time.toSeconds());
    }

    /** Text from the server for a label or a tooltip, which breaks long lines. */
    static String html(String text) {
        String body = StringUtil.escapeXmlEntities(text).replace("\n", "<br>");
        return text.length() > 90 ? "<html><body width='420'>" + body : "<html>" + body;
    }
}
