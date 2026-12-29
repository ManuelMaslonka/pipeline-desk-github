package com.maslonka.pipelinedesk;

import com.intellij.ide.ui.laf.darcula.DarculaLaf;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.IconLoader;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.IconManager;
import com.intellij.ui.components.JBList;
import com.intellij.ui.icons.CoreIconManager;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.UIUtil;
import kotlinx.coroutines.flow.Flow;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.LookAndFeel;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Drives the whole tool window with a made-up repository. The pictures in build/snapshots show the result. */
public class CiPanelTest extends BasePlatformTestCase {
    static {
        // Has to come before the first icon is loaded, tests get empty ones otherwise.
        try {
            IconManager.Companion.activate(new CoreIconManager());
        } catch (Throwable e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final Instant NOW = Instant.now();

    private final CiWorkflow ci = new CiWorkflow("1", "Test", ".github/workflows/ci.yml", true);
    private final List<CiWorkflow> workflows = List.of(
        ci, new CiWorkflow("2", "Release", ".github/workflows/release.yml", true), new CiWorkflow("3", "CodeQL", ".github/workflows/codeql.yml", false));
    private volatile List<CiRun> runs = List.of(
        run(14, "Add the timeline", ci, "feature/timeline", CiStatus.RUNNING, 95),
        run(13, "Fix the filter of branches", ci, "master", CiStatus.FAILED, 4_000),
        run(12, "Release 1.2.0", workflows.get(1), "master", CiStatus.SUCCESS, 90_000),
        run(11, "Update dependencies", ci, "master", CiStatus.CANCELLED, 180_000));
    private LookAndFeel lookAndFeel;
    private CiPanel panel;

    private static CiRun run(long id, String title, CiWorkflow workflow, String branch, CiStatus status, int secondsAgo) {
        return new CiRun(id, id, title, workflow.id(), workflow.name(), branch, "push by jana", status, NOW.minusSeconds(secondsAgo), "https://example.com/" + id, true, "", "", NOW.minusSeconds(secondsAgo - 60));
    }

    private static CiStep step(CiRun run, String name, CiStatus status, int from, int to) {
        return new CiStep(name, status, run.started().plusSeconds(from), status == CiStatus.RUNNING ? null : run.started().plusSeconds(to));
    }

    private static CiJob job(CiRun run, int id, String name, CiStatus status, int from, int to, CiStep... steps) {
        boolean waits = status == CiStatus.QUEUED;
        return new CiJob(run.id() * 10 + id, name, status, run.url() + "/" + id, waits ? null : run.started().plusSeconds(from),
            waits || status == CiStatus.RUNNING ? null : run.started().plusSeconds(to), List.of(steps),
            id == 3 ? Set.of(run.id() * 10 + 1, run.id() * 10 + 2) : Set.of());
    }

    private static List<CiJob> jobsOf(CiRun run) {
        CiStep checkout = step(run, "Checkout", CiStatus.SUCCESS, 3, 8);
        if (run.status() == CiStatus.RUNNING) {
            return List.of(
                job(run, 1, "lint", CiStatus.SUCCESS, 2, 31, checkout, step(run, "Run checkstyle", CiStatus.SUCCESS, 8, 31)),
                job(run, 2, "test (ubuntu)", CiStatus.RUNNING, 3, 0, checkout, step(run, "Set up Java", CiStatus.SUCCESS, 8, 21), step(run, "Build and test", CiStatus.RUNNING, 21, 0)),
                job(run, 3, "publish", CiStatus.QUEUED, 0, 0));
        }
        CiStatus end = run.status() == CiStatus.FAILED ? CiStatus.FAILED : CiStatus.SUCCESS;
        return List.of(
            job(run, 1, "lint", CiStatus.SUCCESS, 2, 28, checkout, step(run, "Run checkstyle", CiStatus.SUCCESS, 8, 28)),
            job(run, 2, "test (ubuntu)", end, 2, 140, checkout, step(run, "Set up Java", CiStatus.SUCCESS, 8, 20), step(run, "Build and test", end, 20, 139),
                step(run, "Upload the report", CiStatus.SKIPPED, 139, 139)),
            job(run, 3, "publish", end == CiStatus.FAILED ? CiStatus.SKIPPED : end, 141, 163));
    }

    private final class Client implements CiClient {
        @Override
        public boolean acceptsVariables() {
            return false;
        }

        @Override
        public List<String> branches() {
            return List.of("master", "feature/timeline");
        }

        @Override
        public List<CiWorkflow> workflows(String branch) {
            return workflows;
        }

        @Override
        public CiForm form(CiWorkflow workflow, String ref) {
            return new CiForm(List.of(), null);
        }

        @Override
        public void trigger(CiWorkflow workflow, String ref, Map<CiInput, String> values) {
            throw new AssertionError("nobody pressed Run");
        }

        @Override
        public List<CiRun> runs(RunFilter filter, int page) {
            return runs.stream().filter(it -> filter.workflow() == null || filter.workflow().id().equals(it.workflowId())).toList();
        }

        @Override
        public List<CiJob> jobs(CiRun run) throws CiException {
            if (run.id() == 11) throw new CiException("The jobs are gone");
            return jobsOf(run);
        }

        @Override
        public String log(CiJob job) throws CiException {
            if (job.status().active()) throw new CiException("GitHub publishes the log when the job finishes");
            Instant start = job.started();
            return start.plusSeconds(1) + " ##[group]Run actions/checkout@v7\n" + start.plusSeconds(1) + " fetch\n" + start.plusSeconds(1) + " ##[endgroup]\n"
                + start.plusSeconds(6) + " ##[group]Run actions/setup-java@v6\n" + start.plusSeconds(7) + " java 25\n" + start.plusSeconds(7) + " ##[endgroup]\n"
                + start.plusSeconds(18) + " ##[group]Run ./build.sh\n" + start.plusSeconds(18) + " clean test\n" + start.plusSeconds(18) + " ##[endgroup]\n"
                + (start.plusSeconds(20) + " \u001b[32m> Task :compileJava\u001b[0m\n").repeat(30)
                + start.plusSeconds(100) + " ##[error]CiPanelTest > filters branches FAILED\n" + start.plusSeconds(101) + " BUILD FAILED in 1m 21s\n";
        }

        @Override
        public List<CiArtifact> artifacts(CiRun run) {
            return List.of(new CiArtifact("test-report", "test-report.zip", 48_213, false, ""), new CiArtifact("coverage", "coverage.zip", 1_204_113, true, ""));
        }

        @Override
        public void download(CiArtifact artifact, Path target, ProgressIndicator indicator) {
            throw new AssertionError("nobody pressed Download");
        }

        @Override
        public void cancel(CiRun run) {
            throw new AssertionError("nobody pressed Cancel");
        }

        @Override
        public void rerun(CiRun run) {
            throw new AssertionError("nobody pressed Re-run");
        }
    }

    private final class Host implements CiHost {
        @Override
        public List<CiRepository> repositories(Project project) {
            return List.of(new CiRepository("GitHub", "maslonka/pipeline-desk-github", new Client(), null, null));
        }

        @Override
        public List<Flow<?>> sources(Project project) {
            return List.of();
        }

        @Override
        public boolean knows(Project project, RepositoryUrl url) {
            return true;
        }
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        lookAndFeel = UIManager.getLookAndFeel();
        UIManager.setLookAndFeel(new DarculaLaf());
        IconLoader.activate();
        ExtensionTestUtil.maskExtensions(CiHost.EP, List.of(new Host()), getTestRootDisposable());
        panel = new CiPanel(getProject());
        Disposer.register(getTestRootDisposable(), panel);
        panel.shown(true);
        waitFor("runs", () -> panel.history.getRowCount() == 4);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            IconLoader.deactivate();
            UIManager.setLookAndFeel(lookAndFeel);
        } finally {
            super.tearDown();
        }
    }

    private void waitFor(String what, BooleanSupplier condition) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "Timed out: " + what + "\n" + titles(panel.history) + "\n" + titles(panel.details.timeline), condition, 15);
    }

    private static List<String> titles(JBTable table) {
        return IntStream.range(0, table.getRowCount()).mapToObj(it -> String.valueOf(table.getValueAt(it, 0))).toList();
    }

    private static void click(JBTable table, String title) {
        int row = titles(table).indexOf(title);
        table.setSize(1000, 1000);
        table.doLayout();
        var cell = table.getCellRect(row, 0, true);
        for (int id : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED}) {
            table.dispatchEvent(new MouseEvent(table, id, System.currentTimeMillis(), 0, cell.x + 60, cell.y + cell.height / 2, 1, false, MouseEvent.BUTTON1));
        }
    }

    public void testAClickShowsTheJobsOfARunAndTheStepsOfAJob() throws IOException {
        assertEquals("the newest run is selected", 0, panel.history.getSelectedRow());
        waitFor("jobs", () -> titles(panel.details.timeline).equals(List.of("lint", "test (ubuntu)", "publish")));

        click(panel.history, "Fix the filter of branches");
        waitFor("its duration", () -> panel.history.getValueAt(1, 2).equals("2m 41s"));
        assertEquals("the history stays short", 4, panel.history.getRowCount());
        click(panel.details.timeline, "test (ubuntu)");
        assertEquals(List.of("lint", "test (ubuntu)", "Checkout", "Set up Java", "Build and test", "Upload the report", "publish"), titles(panel.details.timeline));
        snapshot("history", panel);
        click(panel.details.timeline, "test (ubuntu)");
        assertEquals(3, panel.details.timeline.getRowCount());
    }

    public void testTheGraphShowsTheSelectedRun() throws IOException {
        waitFor("jobs", () -> panel.details.graph.getComponentCount() == 3);
        panel.details.tabs.setSelectedIndex(DetailsPanel.GRAPH);
        snapshot("graph", panel);
        click(panel.history, "Update dependencies");
        waitFor("reason", () -> panel.details.graph.getEmptyText().getText().equals("The jobs are gone"));
        assertEquals(0, panel.details.graph.getComponentCount());
    }

    public void testTheTabsShowTheEndOfTheLogTheLogAndTheArtifacts() throws IOException {
        panel.history.setRowSelectionInterval(1, 1);
        JTextArea tail = UIUtil.findComponentOfType(panel.details.tail, JTextArea.class);
        waitFor("the end of the log", () -> tail.getText().stripTrailing().endsWith("CiPanelTest > filters branches FAILED"));
        snapshot("timeline", panel);
        panel.details.tabs.setSelectedIndex(DetailsPanel.LOGS);
        LogPanel log = UIUtil.findComponentOfType(panel.details, LogPanel.class);
        assertEquals("the job that failed", 4, UIUtil.findComponentOfType(log, JBList.class).getModel().getSize());
        snapshot("logs", panel);
        panel.details.tabs.setSelectedIndex(DetailsPanel.ARTIFACTS);
        waitFor("artifacts", () -> panel.details.artifacts.list.getModel().getSize() == 2);
        snapshot("artifacts", panel);
        panel.history.setRowSelectionInterval(2, 2);
        panel.details.tabs.setSelectedIndex(DetailsPanel.LOGS);
        assertNotSame("another run, another log", log, UIUtil.findComponentOfType(panel.details, LogPanel.class));
    }

    public void testTheSearchHidesOtherWorkflowsButNotTheSelectedOne() {
        panel.workflows.setSelectedIndex(1);
        waitFor("its runs", () -> panel.history.getRowCount() == 3);
        panel.search.setText("CODE");
        assertEquals(List.of("All workflows", "Test", "CodeQL"), IntStream.range(0, panel.workflows.getModel().getSize())
            .mapToObj(it -> panel.workflows.getModel().getElementAt(it).name()).toList());
        assertEquals(1, panel.workflows.getSelectedIndex());
        assertEquals("the history stays", 3, panel.history.getRowCount());
        panel.search.setText("");
        assertEquals(4, panel.workflows.getModel().getSize());
    }

    public void testTheArrowKeysOpenAndCloseLikeInATree() {
        RunTable timeline = panel.details.timeline;
        waitFor("jobs", () -> timeline.getRowCount() == 3);
        timeline.setRowSelectionInterval(1, 1);
        press("openRow");
        assertEquals(6, timeline.getRowCount());
        timeline.setRowSelectionInterval(3, 3);
        press("closeRow");
        assertEquals("from a step to its job", 1, timeline.getSelectedRow());
        press("closeRow");
        assertEquals("the job is closed", 3, timeline.getRowCount());
    }

    private void press(String name) {
        panel.details.timeline.getActionMap().get(name).actionPerformed(null);
    }

    public void testARefreshKeepsWhatIsOpenAndSelected() {
        RunTable timeline = panel.details.timeline;
        waitFor("jobs", () -> timeline.getRowCount() == 3);
        click(timeline, "test (ubuntu)");
        timeline.setRowSelectionInterval(3, 3);
        String selected = titles(timeline).get(3);
        runs = Stream.concat(Stream.of(run(15, "Newer", ci, "master", CiStatus.QUEUED, 1)), runs.stream()).toList();
        waitFor("the next refresh", () -> titles(panel.history).getFirst().equals("Newer"));
        assertEquals("the run stays selected", 1, panel.history.getSelectedRow());
        assertEquals(6, timeline.getRowCount());
        assertEquals(selected, titles(timeline).get(timeline.getSelectedRow()));
    }

    public void testSaysWhyTheJobsAreMissing() {
        click(panel.history, "Update dependencies");
        waitFor("reason", () -> titles(panel.details.timeline).equals(List.of("The jobs are gone")));
    }

    public void testTheLogOpensAtTheErrorAndJumpsToSteps() throws IOException {
        CiRun run = runs.get(1);
        LogPanel log = new LogPanel(getProject(), new Client(), run, jobsOf(run).get(1), -1);
        Disposer.register(getTestRootDisposable(), log);
        Editor editor = EditorFactory.getInstance().getAllEditors()[0];
        waitFor("log", () -> editor.getDocument().getTextLength() > 0);
        assertTrue(textAtCaret(editor).startsWith("CiPanelTest > filters branches FAILED"));
        JBList<?> steps = UIUtil.findComponentOfType(log, JBList.class);
        assertEquals(4, steps.getModel().getSize());
        steps.setSelectedIndex(1);
        assertTrue(textAtCaret(editor).startsWith("Run actions/setup-java@v6"));
        snapshot("log", log);
    }

    public void testARunningJobShowsItsStepsWhileThereIsNoLog() {
        CiRun run = runs.getFirst();
        LogPanel log = new LogPanel(getProject(), new Client(), run, jobsOf(run).get(1), 2);
        Disposer.register(getTestRootDisposable(), log);
        JBList<?> steps = UIUtil.findComponentOfType(log, JBList.class);
        assertEquals(3, steps.getModel().getSize());
    }

    private static String textAtCaret(Editor editor) {
        return editor.getDocument().getText().substring(editor.getCaretModel().getOffset());
    }

    private static void snapshot(String name, JComponent panel) throws IOException {
        // Tables add their header and renderers do their layout only once they are part of a window.
        List<JBTable> tables = UIUtil.findComponentsOfType(panel, JBTable.class);
        tables.forEach(JBTable::addNotify);
        List<JBList> lists = UIUtil.findComponentsOfType(panel, JBList.class);
        lists.forEach(JBList::addNotify);
        panel.setSize(1290, 710);
        for (int i = 0; i < 3; i++) layout(panel);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        layout(panel);
        BufferedImage image = new BufferedImage(panel.getWidth() * 2, panel.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.scale(2, 2);
        panel.paint(graphics);
        graphics.dispose();
        tables.forEach(JBTable::removeNotify);
        lists.forEach(JBList::removeNotify);
        Path file = Path.of("build/snapshots/" + name + ".png");
        Files.createDirectories(file.getParent());
        ImageIO.write(image, "png", file.toFile());
    }

    private static void layout(Component component) {
        component.doLayout();
        if (component instanceof Container container) for (Component child : container.getComponents()) layout(child);
    }
}
