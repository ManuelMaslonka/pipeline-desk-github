package com.maslonka.pipelinedesk;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.UIUtil;
import kotlinx.coroutines.DelayKt;
import kotlinx.coroutines.Job;
import org.jetbrains.plugins.gitlab.api.GitLabServerPath;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager;
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabMissingCredentialsException;

import javax.swing.JComponent;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Talks to the real GitHub and GitLab plugins, which are written for Kotlin. */
public class HostsTest extends BasePlatformTestCase {
    private static Object inBackground(Coroutines.Call<?> call) {
        return PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                return Coroutines.await(call);
            } catch (Exception e) {
                return e;
            }
        }));
    }

    public void testBothHostsAreRegisteredAndShowAddedRepositories() {
        List<CiHost> hosts = CiHost.EP.getExtensionList();
        assertEquals(2, hosts.size());
        CiSettings.of(getProject()).repositories.setValue(List.of("https://github.com/o/r", "https://gitlab.com/group/sub/app", "https://example.com/a/b"));
        List<CiRepository> found = hosts.stream().flatMap(it -> it.repositories(getProject()).stream()).toList();
        assertSameElements(found.stream().map(CiRepository::toString).toList(), "o/r (GitHub)", "group/sub/app (GitLab)");
        assertNull("nobody is logged in", found.getFirst().client);
    }

    public void testWaitsForSuspendFunctionsAndPassesTheirFailuresOn() {
        assertSame(kotlin.Unit.INSTANCE, inBackground(it -> DelayKt.delay(50, it)));
        GitLabAccount unknown = new GitLabAccount("1", "nobody", new GitLabServerPath("https://gitlab.example.com"));
        assertInstanceOf(inBackground(it -> ApplicationManager.getApplication().getService(GitLabAccountManager.class).getAndRefreshCredentials(unknown, it)),
            GitLabMissingCredentialsException.class);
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
        RunDialog dialog = new RunDialog(getProject(), new CiRepository("GitHub", "o/r", "1", client, null, null), new CiWorkflow("1", "Release", "release.yml", true));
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
