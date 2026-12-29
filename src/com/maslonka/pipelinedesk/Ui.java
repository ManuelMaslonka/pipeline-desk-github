package com.maslonka.pipelinedesk;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JComponent;
import java.awt.event.MouseEvent;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** What the panels share. */
final class Ui {
    /** Of the tool window and of the notifications. */
    static final String ID = "Pipeline Desk for GitHub";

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

    static JComponent toolbar(JComponent target, boolean horizontal, DefaultActionGroup actions) {
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar(ID, actions, horizontal);
        toolbar.setTargetComponent(target);
        return toolbar.getComponent();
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

    /** {@code 12 s}, {@code 3 m 38 s}, empty when it is null. The servers tell whole seconds only. */
    static String duration(Duration time) {
        if (time == null) return "";
        return time.toSeconds() < 1 ? "< 1 s" : StringUtil.formatDuration(time.toSeconds() * 1000);
    }

    /** Text from the server for a label or a tooltip, which breaks long lines. */
    static String html(String text) {
        String body = StringUtil.escapeXmlEntities(text).replace("\n", "<br>");
        return text.length() > 90 ? "<html><body width='420'>" + body : "<html>" + body;
    }
}
