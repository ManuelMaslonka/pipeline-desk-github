package com.maslonka.pipelinedesk;

import com.intellij.collaboration.auth.Account;
import com.intellij.collaboration.auth.AccountManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.UIUtil;
import com.sun.net.httpserver.HttpServer;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.Job;
import org.jetbrains.plugins.github.api.GithubServerPath;
import org.jetbrains.plugins.github.authentication.accounts.GHAccountManager;
import org.jetbrains.plugins.github.authentication.accounts.GithubAccount;
import org.jetbrains.plugins.gitlab.api.GitLabServerPath;
import org.jetbrains.plugins.gitlab.authentication.GitLabCredentials;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager;

import javax.swing.JComponent;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

/** Talks to the real GitHub and GitLab plugins, which are written for Kotlin. */
public class HostsTest extends BasePlatformTestCase {
    private static <T> T inBackground(Callable<T> call) {
        return PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(call));
    }

    /** Logs in the way the settings of the GitHub and GitLab plugins do. */
    private <A extends Account, C> void logIn(Class<? extends AccountManager<A, C>> plugin, A account, C credentials) {
        AccountManager<A, C> accounts = ApplicationManager.getApplication().getService(plugin);
        inBackground(() -> BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (_, it) -> accounts.updateAccount(account, credentials, it)));
        Disposer.register(getTestRootDisposable(), () -> inBackground(() ->
            BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (_, it) -> accounts.removeAccount(account, it))));
    }

    private List<CiRepository> repositories() {
        return inBackground(() -> {
            List<CiRepository> found = new ArrayList<>();
            for (CiHost host : CiHost.EP.getExtensionList()) found.addAll(host.repositories(getProject()));
            return found;
        });
    }

    private String token(String plugin, String url, String owner) {
        return inBackground(() -> Login.token(getProject(), plugin, url, owner));
    }

    public void testBothHostsAreRegisteredAndShowAddedRepositories() {
        assertEquals(2, CiHost.EP.getExtensionList().size());
        CiSettings.of(getProject()).repositories.setValue(List.of("https://github.com/o/r", "https://gitlab.com/group/sub/app", "https://git.example.com/a/b"));
        List<CiRepository> found = repositories();
        assertSameElements(found.stream().map(CiRepository::toString).toList(), "o/r (GitHub)", "group/sub/app (GitLab)");
        for (CiRepository each : found) {
            CiException e = inBackground(() -> {
                try {
                    each.client.runs(new RunFilter(null, null, null), 1);
                    return null;
                } catch (CiException failure) {
                    return failure;
                }
            });
            assertEquals("nobody is logged in", 401, e.status);
            assertTrue(e.getMessage(), e.getMessage().startsWith("No " + each.host + " login"));
        }
    }

    /** Both plugins only hand out a login that its server confirms. This one confirms "token of jana" as jana. */
    private int server() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", it -> {
            String user = String.valueOf(it.getRequestHeaders().getFirst("Authorization")).replaceFirst(".*token of ", "");
            String question = new String(it.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String answer = !it.getRequestURI().getPath().startsWith("/api/graphql")
                ? "{'login': '%1$s', 'id': 1, 'node_id': '%1$s', 'html_url': 'http://localhost/%1$s', 'avatar_url': ''}"
                : question.contains("currentUser")
                ? "{'data': {'currentUser': {'id': 'gid://gitlab/User/1', 'username': '%1$s', 'name': '%1$s', 'webUrl': 'http://localhost/%1$s'}}}"
                : "{'data': {'metadata': {'version': '18.0.0', 'revision': '1', 'enterprise': false}}}";
            byte[] bytes = answer.formatted(user).replace('\'', '"').getBytes(StandardCharsets.UTF_8);
            it.getResponseHeaders().add("Content-Type", "application/json");
            it.sendResponseHeaders(200, bytes.length);
            it.getResponseBody().write(bytes);
            it.close();
        });
        server.start();
        Disposer.register(getTestRootDisposable(), () -> server.stop(0));
        return server.getAddress().getPort();
    }

    public void testUsesTheGitHubAccountsOfTheIde() throws IOException {
        GithubServerPath server = new GithubServerPath(true, "127.0.0.1", server(), null);
        assertNull(token(GitHubHost.PLUGIN, server.toUrl(), "jana"));
        logIn(GHAccountManager.class, new GithubAccount("peter", server, "1"), "token of peter");
        assertEquals("the only account", "token of peter", token(GitHubHost.PLUGIN, server.toUrl(), "jana"));
        assertNull("not for another server", token(GitHubHost.PLUGIN, "https://github.com", "peter"));
        assertNull("not from the other plugin", token(GitLabHost.PLUGIN, server.toUrl(), "peter"));

        logIn(GHAccountManager.class, new GithubAccount("jana", server, "2"), "token of jana");
        assertEquals("the account of the owner", "token of jana", token(GitHubHost.PLUGIN, server.toUrl(), "jana"));
        assertNull("the user has to choose", token(GitHubHost.PLUGIN, server.toUrl(), "somebody"));
    }

    public void testUsesTheGitLabAccountsOfTheIde() throws IOException {
        String server = "http://127.0.0.1:" + server();
        logIn(GitLabAccountManager.class, new GitLabAccount("3", "eva", new GitLabServerPath(server)), new GitLabCredentials.Token("token of eva"));
        assertEquals("token of eva", token(GitLabHost.PLUGIN, server, "group"));
        CiSettings.of(getProject()).repositories.setValue(List.of(server + "/group/app"));
        assertEquals("the account tells whose server it is", List.of("group/app (GitLab)"), repositories().stream().map(CiRepository::toString).toList());
    }

    public void testRemembersATokenUntilItIsRefused() throws CiException {
        AtomicInteger asked = new AtomicInteger();
        Login.Remembered token = new Login.Remembered(() -> "token " + asked.incrementAndGet());
        assertEquals("token 1", token.get());
        assertEquals("token 1", token.get());
        token.refused();
        assertEquals("token 2", token.get());
    }

    public void testNoticesChangedSettingsUntilItIsCancelled() {
        CiSettings settings = CiSettings.of(getProject());
        AtomicInteger changes = new AtomicInteger();
        Job watch = Coroutines.watch(getProject(), settings.repositories, changes::incrementAndGet);
        PlatformTestUtil.waitWithEventsDispatching("the first value", () -> changes.get() == 1, 5);
        settings.repositories.setValue(List.of("https://github.com/a/b"));
        PlatformTestUtil.waitWithEventsDispatching("the change", () -> changes.get() == 2, 5);
        watch.cancel(null);
        settings.repositories.setValue(List.of());
        PlatformTestUtil.waitWithEventsDispatching("the end", watch::isCompleted, 5);
        assertEquals(2, changes.get());
    }

    public void testTheRunFormShowsTheParametersOfTheBranch() {
        CiForm form = new CiForm(List.of(
            new CiInput("version", InputType.STRING, "Version to release", "1.0", true, List.of(), false),
            new CiInput("dry", InputType.BOOLEAN, "", "true", false, List.of(), false)), null);
        CiClient client = (CiClient) Proxy.newProxyInstance(CiClient.class.getClassLoader(), new Class<?>[]{CiClient.class}, (_, method, _) -> switch (method.getName()) {
            case "form" -> form;
            case "acceptsVariables" -> true;
            default -> throw new AssertionError(method.getName());
        });
        RunDialog dialog = new RunDialog(getProject(), new CiRepository("GitHub", "o/r", client, null, null), new CiWorkflow("1", "Release", "release.yml", true));
        try {
            JComponent content = dialog.createCenterPanel();
            assertFalse("there is no branch yet", dialog.isOKActionEnabled());
            UIUtil.findComponentOfType(content, ComboBox.class).getEditor().setItem("main");
            dialog.doOKAction();
            PlatformTestUtil.waitWithEventsDispatching("the form", dialog::isOKActionEnabled, 5);
            assertTrue(UIUtil.findComponentOfType(content, JBCheckBox.class).isSelected());
            JBTextField version = UIUtil.uiTraverser(content).filter(JBTextField.class).filter(it -> it.getText().equals("1.0")).first();
            assertEmpty(dialog.doValidateAll());
            version.setText("");
            assertEquals("Enter a value for version", dialog.doValidateAll().getFirst().message);
        } finally {
            dialog.close(RunDialog.CANCEL_EXIT_CODE);
        }
    }
}
