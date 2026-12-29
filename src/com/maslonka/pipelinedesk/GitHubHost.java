package com.maslonka.pipelinedesk;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import kotlinx.coroutines.flow.Flow;
import org.jetbrains.plugins.github.api.GHRepositoryPath;
import org.jetbrains.plugins.github.api.GithubServerPath;
import org.jetbrains.plugins.github.authentication.accounts.GHAccountManager;
import org.jetbrains.plugins.github.authentication.accounts.GithubAccount;
import org.jetbrains.plugins.github.authentication.accounts.GithubProjectDefaultAccountHolder;
import org.jetbrains.plugins.github.util.GHGitRepositoryMapping;
import org.jetbrains.plugins.github.util.GHHostedRepositoriesManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class GitHubHost implements CiHost {
    private static GHAccountManager accountManager() {
        return ApplicationManager.getApplication().getService(GHAccountManager.class);
    }

    private static GHHostedRepositoriesManager known(Project project) {
        return project.getService(GHHostedRepositoriesManager.class);
    }

    @Override
    public List<Flow<?>> sources(Project project) {
        return List.of(known(project).getKnownRepositoriesState(), accountManager().getAccountsState());
    }

    @Override
    public List<CiRepository> repositories(Project project) {
        Set<GithubAccount> accounts = accountManager().getAccountsState().getValue();
        List<CiRepository> found = new ArrayList<>();
        for (GHGitRepositoryMapping mapping : known(project).getKnownRepositoriesState().getValue()) {
            GHRepositoryPath path = mapping.getRepository().getRepositoryPath();
            GithubServerPath server = mapping.getRepository().getServerPath();
            GithubAccount account = account(project, accounts.stream().filter(it -> it.getServer().equals(server, true)).toList(), path.getOwner());
            found.add(new CiRepository("GitHub", path.toString(), account == null ? null : account.getId(),
                client(account, path.getOwner(), path.getRepository()), mapping.getGitRepository(), mapping.getGitRemote()));
        }
        for (RepositoryUrl added : CiSettings.of(project).urls()) {
            String[] path = added.path().split("/");
            if (path.length != 2 || !knows(added)) continue;
            GithubAccount account = account(project, accounts.stream().filter(it -> address(it.getServer()).equals(added.server())).toList(), path[0]);
            found.add(new CiRepository("GitHub", added.path(), account == null ? null : account.getId(), client(account, path[0], path[1]), null, null));
        }
        return found;
    }

    @Override
    public boolean knows(RepositoryUrl url) {
        return url.server().equals(GithubServerPath.DEFAULT_HOST)
            || accountManager().getAccountsState().getValue().stream().anyMatch(it -> address(it.getServer()).equals(url.server()));
    }

    private static String address(GithubServerPath server) {
        return server.getHost().toLowerCase(Locale.ROOT) + (server.getPort() == null ? "" : ":" + server.getPort());
    }

    /** The default account of the project, then the one of the owner, then any. Null when none is usable. */
    private static GithubAccount account(Project project, List<GithubAccount> usable, String owner) {
        GithubAccount preferred = project.getService(GithubProjectDefaultAccountHolder.class).getAccount();
        if (preferred != null && usable.contains(preferred)) return preferred;
        return usable.stream().filter(it -> it.getName().equalsIgnoreCase(owner)).findFirst().orElse(usable.isEmpty() ? null : usable.getFirst());
    }

    private static CiClient client(GithubAccount account, String owner, String name) {
        if (account == null) return null;
        return new GitHubClient(new CiHttp(() -> token(account)),
            account.getServer().toApiUrl() + "/repos/" + CiHttp.encode(owner) + "/" + CiHttp.encode(name));
    }

    private static String token(GithubAccount account) throws CiException {
        String token;
        try {
            token = Coroutines.await(it -> accountManager().findCredentials(account, it));
        } catch (Exception e) {
            throw new CiException("The GitHub login could not be read: " + e.getMessage(), e);
        }
        if (token == null) throw new CiException("Log in to GitHub again in Settings.");
        return token;
    }
}
