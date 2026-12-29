package com.maslonka.pipelinedesk;

import com.intellij.openapi.project.Project;
import kotlinx.coroutines.flow.Flow;
import org.jetbrains.plugins.gitlab.GitLabProjectsManager;
import org.jetbrains.plugins.gitlab.util.GitLabProjectMapping;

import java.util.ArrayList;
import java.util.List;

public final class GitLabHost implements CiHost {
    static final String PLUGIN = "org.jetbrains.plugins.gitlab.";

    private static GitLabProjectsManager known(Project project) {
        return project.getService(GitLabProjectsManager.class);
    }

    @Override
    public List<Flow<?>> sources(Project project) {
        return List.of(known(project).getKnownRepositoriesState());
    }

    @Override
    public List<CiRepository> repositories(Project project) throws CiException {
        List<CiRepository> found = new ArrayList<>();
        for (GitLabProjectMapping mapping : known(project).getKnownRepositoriesState().getValue()) {
            String path = mapping.getRepository().getProjectPath().fullPath(false);
            found.add(new CiRepository("GitLab", path, client(project, mapping.getRepository().getServerPath().getUri(), path), mapping.getGitRepository(), mapping.getGitRemote()));
        }
        for (RepositoryUrl added : CiSettings.of(project).urls()) {
            if (knows(project, added)) found.add(new CiRepository("GitLab", added.path(), client(project, "https://" + added.server(), added.path()), null, null));
        }
        return found;
    }

    @Override
    public boolean knows(Project project, RepositoryUrl url) throws CiException {
        return url.server().equals("gitlab.com") || Login.token(project, PLUGIN, url.web(), url.owner()) != null;
    }

    private static CiClient client(Project project, String server, String path) {
        return new GitLabClient(Login.http(project, "GitLab", PLUGIN, server, path.split("/")[0]), server, path);
    }
}
