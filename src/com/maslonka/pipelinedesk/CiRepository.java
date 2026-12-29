package com.maslonka.pipelinedesk;

import git4idea.repo.GitRemote;
import git4idea.repo.GitRepository;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/** A repository on GitHub or GitLab. */
final class CiRepository {
    final String host;
    final String name;
    /** Null when the IDE has no account for the server, like {@link #client}. */
    private final String accountId;
    final CiClient client;
    /** The clone in the open project, or null for a repository added in the settings. */
    private final GitRepository repository;
    private final GitRemote remote;
    private volatile List<String> loadedBranches = List.of();

    CiRepository(String host, String name, String accountId, CiClient client, GitRepository repository, GitRemote remote) {
        this.host = host;
        this.name = name;
        this.accountId = accountId;
        this.client = client;
        this.repository = repository;
        this.remote = remote;
    }

    List<String> key() {
        return Arrays.asList(host, name, accountId, remote == null ? null : remote.getName(), repository == null ? null : repository.getRoot().getPath());
    }

    /** The repository of the project folder first, then nested ones, then those from the settings. */
    int order() {
        if (repository == null) return 2;
        return repository.getRoot().getPath().equals(repository.getProject().getBasePath()) ? 0 : 1;
    }

    /** Asks the server when there is no clone that knows the branches. */
    void loadBranches() throws CiException {
        if (repository == null && client != null) loadedBranches = client.branches();
    }

    List<String> branches() {
        if (repository == null) return loadedBranches;
        return repository.getBranches().getRemoteBranches().stream()
            .filter(it -> it.getRemote().equals(remote))
            .map(it -> it.getNameForRemoteOperations())
            .filter(it -> !it.equals("HEAD"))
            .sorted()
            .toList();
    }

    /** The checked out branch if it is pushed, otherwise the usual main branch. */
    String preferredBranch() {
        List<String> branches = branches();
        String first = branches.isEmpty() ? "" : branches.getFirst();
        if (repository == null) return first;
        return Stream.of(String.valueOf(repository.getCurrentBranchName()), "main", "master").filter(branches::contains).findFirst().orElse(first);
    }

    @Override
    public String toString() {
        return name + " (" + host + ")";
    }
}
