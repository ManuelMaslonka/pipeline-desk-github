package com.maslonka.pipelinedesk;

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.List;

public final class CiConfigurable implements SearchableConfigurable {
    private final Project project;
    private final CiSettings settings;
    private final JBTextArea repositories = new JBTextArea(6, 60);

    public CiConfigurable(Project project) {
        this.project = project;
        settings = CiSettings.of(project);
    }

    @Override
    public @NotNull String getId() {
        return "com.maslonka.pipeline-desk-github";
    }

    @Override
    public String getDisplayName() {
        return Ui.ID;
    }

    @Override
    public JComponent createComponent() {
        JBLabel label = new JBLabel("Also show these repositories:");
        label.setLabelFor(repositories);
        return new BorderLayoutPanel().addToTop(FormBuilder.createFormBuilder()
            .addComponent(comment("Repositories of the open project are found by themselves, using your GitHub and GitLab accounts."))
            .addComponent(label, 10)
            .addComponent(new JBScrollPane(repositories))
            .addComponent(comment("One address per line, for example https://github.com/owner/repository. The list belongs to this project."))
            .getPanel());
    }

    private static JBLabel comment(String text) {
        return new JBLabel(text, UIUtil.ComponentStyle.SMALL, UIUtil.FontColor.BRIGHTER);
    }

    private List<String> entered() {
        return repositories.getText().lines().map(String::trim).filter(it -> !it.isEmpty()).distinct().toList();
    }

    @Override
    public boolean isModified() {
        return !entered().equals(settings.repositories.getValue());
    }

    @Override
    public void reset() {
        repositories.setText(String.join("\n", settings.repositories.getValue()));
    }

    private String unknownServer(List<RepositoryUrl> addresses) throws ConfigurationException {
        try {
            for (RepositoryUrl address : addresses) {
                boolean known = false;
                for (CiHost host : CiHost.EP.getExtensionList()) known = known || host.knows(project, address);
                if (!known) return address.server();
            }
            return null;
        } catch (CiException e) {
            throw new ConfigurationException(e.getMessage());
        }
    }

    @Override
    public void apply() throws ConfigurationException {
        List<String> urls = entered();
        List<RepositoryUrl> addresses = new ArrayList<>();
        for (String url : urls) {
            RepositoryUrl parsed = RepositoryUrl.parse(url);
            if (parsed == null) throw new ConfigurationException("This is not a repository address: " + url);
            addresses.add(parsed);
        }
        String unknown = ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> unknownServer(addresses), "Looking for Your Logins", true, project);
        if (unknown != null) throw new ConfigurationException("Log in to " + unknown + " in the GitHub or GitLab settings first.");
        settings.repositories.setValue(urls);
    }
}
