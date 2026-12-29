package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import org.jetbrains.annotations.NotNull;

public final class CiToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        CiPanel panel = new CiPanel(project);
        toolWindow.setAdditionalGearActions(new DefaultActionGroup(
            Ui.action("Configure Repositories…", AllIcons.General.Settings, () -> true, () -> Ui.configure(project))));
        Content content = toolWindow.getContentManager().getFactory().createContent(panel, "Runs", false);
        content.setDisposer(panel);
        content.setPreferredFocusableComponent(panel.history);
        content.setCloseable(false);
        toolWindow.getContentManager().addContent(content);
    }
}
