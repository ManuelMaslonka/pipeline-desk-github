package com.maslonka.pipelinedesk;

import com.intellij.openapi.project.Project;
import kotlinx.coroutines.flow.Flow;
import org.jetbrains.plugins.github.api.GHRepositoryPath;
import org.jetbrains.plugins.github.api.GithubServerPath;
import org.jetbrains.plugins.github.exceptions.GithubParseException;
import org.jetbrains.plugins.github.util.GHGitRepositoryMapping;
import org.jetbrains.plugins.github.util.GHHostedRepositoriesManager;

import java.util.ArrayList;
import java.util.List;

public final class GitHubHost implements CiHost {
    static final String PLUGIN = "org.jetbrains.plugins.github.";

    private static GHHostedRepositoriesManager known(Project project) {
        return project.getService(GHHostedRepositoriesManager.class);
    }

    @Override
    public List<Flow<?>> sources(Project project) {
        return List.of(known(project).getKnownRepositoriesState());
    }

    @Override
    public List<CiRepository> repositories(Project project) throws CiException {
        List<CiRepository> found = new ArrayList<>();
        for (GHGitRepositoryMapping mapping : known(project).getKnownRepositoriesState().getValue()) {
            GHRepositoryPath path = mapping.getRepository().getRepositoryPath();
            found.add(new CiRepository("GitHub", path.toString(), client(project, mapping.getRepository().getServerPath(), path.getOwner(), path.getRepository()),
                mapping.getGitRepository(), mapping.getGitRemote()));
        }
        for (RepositoryUrl added : CiSettings.of(project).urls()) {
            String[] path = added.path().split("/");
            if (path.length != 2 || !knows(project, added)) continue;
            try {
                found.add(new CiRepository("GitHub", added.path(), client(project, GithubServerPath.from(added.web()), path[0], path[1]), null, null));
            } catch (GithubParseException e) {
                throw new CiException("This is not a GitHub server: " + added.server(), e);
            }
        }
        return found;
    }

    @Override
    public boolean knows(Project project, RepositoryUrl url) throws CiException {
        return url.server().equals(GithubServerPath.DEFAULT_HOST) || Login.token(project, PLUGIN, url.web(), url.owner()) != null;
    }

    private static CiClient client(Project project, GithubServerPath server, String owner, String name) {
        return new GitHubClient(Login.http(project, "GitHub", PLUGIN, server.toUrl(), owner),
            server.toApiUrl() + "/repos/" + CiHttp.encode(owner) + "/" + CiHttp.encode(name));
    }
}
