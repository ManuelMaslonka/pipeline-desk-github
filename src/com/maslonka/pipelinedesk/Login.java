package com.maslonka.pipelinedesk;

import com.intellij.openapi.project.Project;
import com.intellij.util.AuthData;
import git4idea.remote.GitHttpAuthDataProvider;

import java.time.Duration;
import java.util.concurrent.CancellationException;

/** The accounts of the GitHub and GitLab plugins. They are private to those plugins, which only hand out a login for a server to Git. */
final class Login {
    private Login() {
    }

    /**
     * The token of the project's default account, of the only account, or of the account named like {@code owner}. Null without any.
     * Not for the UI thread.
     *
     * @param plugin the package of the plugin to ask
     */
    static String token(Project project, String plugin, String url, String owner) throws CiException {
        try {
            for (GitHttpAuthDataProvider provider : GitHttpAuthDataProvider.EP_NAME.getExtensionList()) {
                // The others open a dialog.
                if (!provider.isSilent() || !provider.getClass().getName().startsWith(plugin)) continue;
                AuthData login = provider.getAuthData(project, url);
                if (login == null) login = provider.getAuthData(project, url, owner);
                if (login != null && login.getPassword() != null) return login.getPassword();
            }
            return null;
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            throw new CiException("The login for " + url + " could not be read. Log in again in Settings.", e, 401);
        }
    }

    static CiHttp http(Project project, String host, String plugin, String url, String owner) {
        return new CiHttp(new Remembered(() -> {
            String token = token(project, plugin, url, owner);
            if (token != null) return token;
            throw new CiException("No " + host + " login works for this repository. Log in, check the connection, or choose the default one of several accounts.", null, 401);
        }));
    }

    /** The plugins ask the server about a login each time, which is too much for every request. They also renew tokens, so not for long. */
    static final class Remembered implements CiHttp.Token {
        private static final Duration TIME = Duration.ofMinutes(5);

        private final CiHttp.Token source;
        private String token;
        private long since;

        Remembered(CiHttp.Token source) {
            this.source = source;
        }

        @Override
        public synchronized String get() throws CiException {
            if (token == null || System.nanoTime() - since > TIME.toNanos()) {
                token = source.get();
                since = System.nanoTime();
            }
            return token;
        }

        @Override
        public synchronized void refused() {
            token = null;
        }
    }
}
