package com.maslonka.pipelinedesk;

import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

record RepositoryUrl(String server, String path) {
    private static final Pattern WEB = Pattern.compile("https?://(?:[^@/]+@)?([^/]+)/(.+)");
    private static final Pattern SSH = Pattern.compile("(?:ssh://)?[^@/]+@([^:/]+)(?::\\d+/|[:/])(.+)");

    // shortcut: a server without HTTPS is not supported here, a clone from one still works.
    String web() {
        return "https://" + server + "/" + path;
    }

    String owner() {
        return path.substring(0, path.indexOf('/'));
    }

    /** Accepts the browser address and both clone addresses of a repository, null for anything else. */
    // shortcut: GitLab installed under a path such as host/gitlab is not recognised, add it when someone needs it.
    static RepositoryUrl parse(String url) {
        Matcher match = WEB.matcher(url.trim());
        if (!match.matches()) match = SSH.matcher(url.trim());
        if (!match.matches()) return null;
        String path = match.group(2).replaceFirst("/+$", "").replaceFirst("\\.git$", "");
        String[] parts = path.split("/", -1);
        if (parts.length < 2 || Arrays.stream(parts).anyMatch(String::isBlank)) return null;
        return new RepositoryUrl(match.group(1).toLowerCase(Locale.ROOT), path);
    }
}
