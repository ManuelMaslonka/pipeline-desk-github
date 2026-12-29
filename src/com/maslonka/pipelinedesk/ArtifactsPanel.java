package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBList;
import com.intellij.util.ui.components.BorderLayoutPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.JList;
import javax.swing.ListSelectionModel;
import java.nio.file.Path;

/** The files a run left behind. */
final class ArtifactsPanel extends BorderLayoutPanel {
    private final Project project;
    private final Loader loader;
    private final CollectionListModel<CiArtifact> model = new CollectionListModel<>();
    final JBList<CiArtifact> list = new JBList<>(model);
    private CiClient client;
    /** The run whose files are shown or being loaded. */
    private CiRun shown;

    ArtifactsPanel(Project project) {
        this.project = project;
        loader = new Loader(project);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.getAccessibleContext().setAccessibleName("Artifacts");
        list.setCellRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(@NotNull JList<? extends CiArtifact> list, CiArtifact value, int index, boolean selected, boolean hasFocus) {
                setIcon(AllIcons.FileTypes.Archive);
                append(value.name(), value.expired() ? SimpleTextAttributes.GRAYED_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
                append("  " + (value.expired() ? "Expired" : StringUtil.formatFileSize(value.size())), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
            }
        });
        AnAction download = Ui.action("Download…", AllIcons.Actions.Download,
            () -> list.getSelectedValue() != null && !list.getSelectedValue().expired(), this::download);
        download.registerCustomShortcutSet(CommonShortcuts.ENTER, list);
        PopupHandler.installPopupMenu(list, new DefaultActionGroup(download), Ui.ID);
        Ui.onDoubleClick(list, this::download);
        addToLeft(Ui.toolbar(list, false, new DefaultActionGroup(download))).addToCenter(ScrollPaneFactory.createScrollPane(list, true));
    }

    /** Both may be null. A run that goes on can get more files, so it is asked again when it changes. */
    void show(CiClient client, CiRun run) {
        if (run != null && run.equals(shown) && client == this.client) return;
        boolean same = run != null && shown != null && run.id() == shown.id();
        this.client = client;
        shown = run;
        if (!same) model.removeAll();
        if (run == null || client == null) {
            loader.cancel();
            list.getEmptyText().setText("Select a run to see its artifacts");
            return;
        }
        if (!same) list.getEmptyText().setText("Loading artifacts…");
        loader.load(() -> client.artifacts(run), found -> {
            if (!found.equals(model.getItems())) model.replaceAll(found);
            list.getEmptyText().setText(run.status().active() ? "No artifacts yet" : "This run has no artifacts");
        }, e -> list.getEmptyText().setText(e.getMessage()));
    }

    private void download() {
        CiArtifact artifact = list.getSelectedValue();
        CiClient client = this.client;
        if (artifact == null || artifact.expired() || client == null) return;
        VirtualFileWrapper chosen = FileChooserFactory.getInstance()
            .createSaveFileDialog(new FileSaverDescriptor("Download " + artifact.name(), ""), project).save(artifact.file());
        if (chosen == null) return;
        Path target = chosen.getFile().toPath();
        new Task.Backgroundable(project, "Downloading " + artifact.name(), true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    client.download(artifact, target, indicator);
                    note("Downloaded " + artifact.name(), target.toString(), NotificationType.INFORMATION, target);
                } catch (CiException e) {
                    note("Download failed", e.getMessage(), NotificationType.ERROR, null);
                }
            }
        }.queue();
    }

    private void note(String title, String text, NotificationType type, Path file) {
        var note = NotificationGroupManager.getInstance().getNotificationGroup(Ui.ID)
            .createNotification(StringUtil.escapeXmlEntities(title), StringUtil.escapeXmlEntities(text), type);
        if (file != null) note.addAction(NotificationAction.createSimpleExpiring(RevealFileAction.getActionName(), () -> RevealFileAction.openFile(file)));
        note.notify(project);
    }

    void cancel() {
        loader.cancel();
    }
}
