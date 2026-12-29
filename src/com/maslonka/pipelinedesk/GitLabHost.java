package com.maslonka.pipelinedesk;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import kotlinx.coroutines.flow.Flow;
import org.jetbrains.plugins.gitlab.GitLabProjectsManager;
import org.jetbrains.plugins.gitlab.api.GitLabServerPath;
import org.jetbrains.plugins.gitlab.authentication.GitLabCredentials;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabMissingCredentialsException;
import org.jetbrains.plugins.gitlab.util.GitLabProjectMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class GitLabHost implements CiHost {
    private static GitLabAccountManager accountManager() {
        return ApplicationManager.getApplication().getService(GitLabAccountManager.class);
    }

    private static GitLabProjectsManager known(Project project) {
        return project.getService(GitLabProjectsManager.class);
    }

    @Override
    public List<Flow<?>> sources(Project project) {
        return List.of(known(project).getKnownRepositoriesState(), accountManager().getAccountsState());
    }

    // shortcut: the first account of a server is used, the GitLab plugin keeps its default account internal.
    @Override
    public List<CiRepository> repositories(Project project) {
        Set<GitLabAccount> accounts = accountManager().getAccountsState().getValue();
        List<CiRepository> found = new ArrayList<>();
        for (GitLabProjectMapping mapping : known(project).getKnownRepositoriesState().getValue()) {
            String path = mapping.getRepository().getProjectPath().fullPath(false);
            GitLabServerPath server = mapping.getRepository().getServerPath();
            GitLabAccount account = accounts.stream().filter(it -> it.getServer().equals(server)).findFirst().orElse(null);
            found.add(new CiRepository("GitLab", path, account == null ? null : account.getId(), client(account, path), mapping.getGitRepository(), mapping.getGitRemote()));
        }
        for (RepositoryUrl added : CiSettings.of(project).urls()) {
            if (!knows(added)) continue;
            GitLabAccount account = accounts.stream().filter(it -> address(it.getServer()).equals(added.server())).findFirst().orElse(null);
            found.add(new CiRepository("GitLab", added.path(), account == null ? null : account.getId(), client(account, added.path()), null, null));
        }
        return found;
    }

    @Override
    public boolean knows(RepositoryUrl url) {
        return url.server().equals("gitlab.com")
            || accountManager().getAccountsState().getValue().stream().anyMatch(it -> address(it.getServer()).equals(url.server()));
    }

    private static String address(GitLabServerPath server) {
        return server.toURI().getAuthority().toLowerCase(Locale.ROOT);
    }

    private static CiClient client(GitLabAccount account, String path) {
        return account == null ? null : new GitLabClient(new CiHttp(() -> token(account)), account.getServer().getUri(), path);
    }

    private static String token(GitLabAccount account) throws CiException {
        try {
            GitLabCredentials credentials = Coroutines.await(it -> accountManager().getAndRefreshCredentials(account, it));
            return credentials.getAccessToken();
        } catch (GitLabMissingCredentialsException e) {
            throw new CiException("Log in to GitLab again in Settings.", e);
        } catch (Exception e) {
            throw new CiException("The GitLab login could not be renewed. Log in again in Settings.", e);
        }
    }
}
