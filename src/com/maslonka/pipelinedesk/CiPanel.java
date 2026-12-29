package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.JBColor;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBList;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.StatusText;
import com.intellij.util.ui.components.BorderLayoutPanel;
import kotlinx.coroutines.Job;
import kotlinx.coroutines.flow.Flow;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.ListSelectionModel;
import java.awt.event.ActionListener; import java.awt.event.HierarchyEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/** Workflows on the left, the history of runs in the middle and the timeline of the selected run on the right. */
final class CiPanel extends SimpleToolWindowPanel implements Disposable {
    /** After a start the list is polled quickly and the new run gets selected once the server lists it. */
    private record Awaited(CiWorkflow workflow, long lastKnownRun, Instant until) {}

    private interface Change {
        void send(CiClient client, CiRun run) throws CiException;
    }

    private static final CiWorkflow ALL = new CiWorkflow("", "All workflows", "", false);

    private final Project project;
    private final Loader repositoryLoader;
    private final Loader workflowLoader;
    private final Loader runLoader;
    private final Loader olderLoader;
    private final Loader jobLoader;
    /** They tell when the repositories have to be read again. */
    private final List<Job> watches = new ArrayList<>();

    private final ComboBox<CiRepository> repositories = new ComboBox<>();
    private final CollectionListModel<CiWorkflow> workflowModel = new CollectionListModel<>();
    private final JBList<CiWorkflow> workflows = new JBList<>(workflowModel);
    final RunTable history = new RunTable("Run", 0, this::toggled,
        RunTable.column("Workflow", null, it -> it.level() > 0 ? "" : it.run().workflow()),
        RunTable.column("Branch", AllIcons.Vcs.Branch, it -> it.level() > 0 ? "" : it.run().branch()),
        RunTable.column("Started", null, CiPanel::started),
        RunTable.column("Duration", null, this::duration));
    final DetailsPanel details = new DetailsPanel();
    private final ActionLink older = new ActionLink("Load older runs", (ActionListener) _ -> loadOlder());
    private final FilterAction<String> branchFilter = new FilterAction<>("Branch",
        () -> repository() == null ? List.of() : repository().branches(), it -> it, _ -> AllIcons.Vcs.Branch, this::showHistory);
    private final FilterAction<CiStatus> statusFilter = new FilterAction<>("Status",
        () -> List.of(CiStatus.RUNNING, CiStatus.SUCCESS, CiStatus.FAILED, CiStatus.CANCELLED), it -> it.text, CiStatus::icon, this::showHistory);

    private List<List<String>> shownRepositories;
    private List<CiRun> runs = List.of();
    private final Map<Long, Row.Jobs> jobs = new HashMap<>();
    /** The runs whose jobs are being loaded. */
    private Set<Long> loadingJobs = Set.of();
    private Awaited awaited;
    private int pages = 1;
    private boolean updating;
    private boolean visible;

    CiPanel(Project project) {
        super(false, true);
        this.project = project;
        repositoryLoader = new Loader(project);
        workflowLoader = new Loader(project);
        runLoader = new Loader(project);
        olderLoader = new Loader(project);
        jobLoader = new Loader(project);

        AnAction start = Ui.action("Run Workflow…", AllIcons.Actions.Execute, () -> !runnable().isEmpty(), this::startRun);
        AnAction rerun = Ui.action("Re-run", AllIcons.Actions.Rerun, () -> run() != null && run().canRerun(),
            () -> change("Re-run", "Run it again with the same parameters?", CiClient::rerun));
        AnAction cancel = Ui.action("Cancel Run", AllIcons.Actions.Suspend, () -> run() != null && run().status().active(),
            () -> change("Cancel", "Stop this run?", CiClient::cancel));
        AnAction log = logAction(history);
        AnAction refresh = Ui.action("Refresh", AllIcons.Actions.Refresh, () -> client() != null, this::loadWorkflows);
        DefaultActionGroup actions = new DefaultActionGroup(start, rerun, cancel);
        actions.addSeparator();
        actions.addAll(log, refresh, browseAction(history));
        setToolbar(Ui.toolbar(this, false, actions));

        workflows.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        workflows.setCellRenderer(new WorkflowRenderer());
        workflows.getAccessibleContext().setAccessibleName("Workflows");
        workflows.getEmptyText().setText("No workflows");
        workflows.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updating) showHistory();
        });
        PopupHandler.installPopupMenu(workflows, new DefaultActionGroup(start, refresh), Ui.ID);
        Ui.onDoubleClick(workflows, () -> {
            if (workflow() != null && workflow().runnable()) startRun();
        });

        history.getAccessibleContext().setAccessibleName("Runs");
        history.widths(360, 110, 170, 150, 80);
        // The time stays readable when the tool window is narrow.
        for (int column : new int[]{3, 4}) history.getColumnModel().getColumn(column).setMinWidth(JBUI.scale(75));
        history.onSelect(this::selected);
        PopupHandler.installPopupMenu(history, new DefaultActionGroup(log, rerun, cancel, browseAction(history)), Ui.ID);
        PopupHandler.installPopupMenu(details.timeline, new DefaultActionGroup(logAction(details.timeline), browseAction(details.timeline)), Ui.ID);
        for (RunTable table : List.of(history, details.timeline)) {
            // A run has several logs, a double-click on it would have to guess.
            Ui.onDoubleClick(table, () -> {
                if (table.getSelectedObject() != null && table.getSelectedObject().job() != null) showLog(table);
            });
        }

        repositories.setVisible(false);
        repositories.getAccessibleContext().setAccessibleName("Repository");
        repositories.addActionListener(_ -> {
            if (updating) return;
            branchFilter.value = null;
            loadWorkflows();
        });
        JComponent left = new BorderLayoutPanel().addToTop(repositories).addToCenter(ScrollPaneFactory.createScrollPane(workflows, true));
        left.setMinimumSize(JBUI.size(120, 0));
        JComponent filters = Ui.toolbar(history, true, new DefaultActionGroup(branchFilter, statusFilter));
        filters.setBorder(JBUI.Borders.customLineBottom(JBColor.border()));
        older.setVisible(false);
        older.setBorder(JBUI.Borders.empty(4, 8));
        OnePixelSplitter right = new OnePixelSplitter(false, "PipelineDesk.details", 0.55f);
        right.setFirstComponent(new BorderLayoutPanel()
            .addToTop(filters)
            .addToCenter(ScrollPaneFactory.createScrollPane(history, true))
            .addToBottom(new BorderLayoutPanel().addToLeft(older)));
        right.setSecondComponent(details);
        OnePixelSplitter all = new OnePixelSplitter(false, "PipelineDesk.workflows", 0.15f);
        all.setFirstComponent(left);
        all.setSecondComponent(right);
        setContent(all);

        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) shown(isShowing());
        });
        message("Looking for GitHub and GitLab repositories…");
        Stream<Flow<?>> sources = CiHost.EP.getExtensionList().stream().flatMap(it -> it.sources(project).stream());
        Stream.concat(Stream.of(CiSettings.of(project).repositories), sources).forEach(it -> watches.add(Coroutines.watch(project, it,
            () -> ApplicationManager.getApplication().invokeLater(this::findRepositories, project.getDisposed()))));
    }

    /** The history is only refreshed while somebody can see it. */
    void shown(boolean visible) {
        if (this.visible == visible) return;
        this.visible = visible;
        if (!visible) runLoader.cancel();
        else if (client() != null && workflowModel.isEmpty()) loadWorkflows(); // Somebody may have logged in meanwhile.
        else pollRuns();
    }

    private AnAction logAction(RunTable table) {
        AnAction action = Ui.action("Show Log", AllIcons.Actions.ToggleVisibility, () -> logJob(table) != null, () -> showLog(table));
        action.registerCustomShortcutSet(CommonShortcuts.ENTER, table);
        return action;
    }

    private static AnAction browseAction(RunTable table) {
        return Ui.action("Open in Browser", AllIcons.General.Web, () -> table.getSelectedObject() != null, () -> {
            Row row = table.getSelectedObject();
            BrowserUtil.browse(row.job() == null ? row.run().url() : row.job().url());
        });
    }

    private CiRepository repository() {
        return (CiRepository) repositories.getSelectedItem();
    }

    private CiClient client() {
        return repository() == null ? null : repository().client;
    }

    /** Null when all are shown. */
    private CiWorkflow workflow() {
        return workflows.getSelectedValue() == ALL ? null : workflows.getSelectedValue();
    }

    /** The run of the selected row. The row can be older than the last refresh. */
    private CiRun run() {
        Row row = history.getSelectedObject();
        return row == null ? null : row.run();
    }

    private void findRepositories() {
        repositoryLoader.load(() -> {
            List<CiRepository> found = new ArrayList<>();
            for (CiHost host : CiHost.EP.getExtensionList()) found.addAll(host.repositories(project));
            found.sort(Comparator.comparingInt(CiRepository::order));
            Set<List<String>> names = new HashSet<>();
            return found.stream().filter(it -> names.add(List.of(it.host, it.name.toLowerCase()))).toList();
        }, this::showRepositories, e -> message(e.getMessage()).appendLine("Try again", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, _ -> findRepositories()));
    }

    private void showRepositories(List<CiRepository> found) {
        List<List<String>> keys = found.stream().map(CiRepository::key).toList();
        if (keys.equals(shownRepositories)) return;
        shownRepositories = keys;
        List<String> selected = repository() == null ? null : repository().key();
        updating = true;
        repositories.removeAllItems();
        for (CiRepository each : found) {
            repositories.addItem(each);
            if (each.key().equals(selected)) repositories.setSelectedItem(each);
        }
        if (repository() == null || !repository().key().equals(selected)) branchFilter.value = null;
        repositories.setVisible(found.size() > 1);
        updating = false;
        loadWorkflows();
    }

    private void loadWorkflows() {
        runLoader.cancel();
        jobs.clear();
        CiRepository repository = repository();
        CiClient client = client();
        if (client == null) {
            workflowLoader.cancel();
            workflows.setPaintBusy(false);
            showWorkflows(List.of());
            showRuns(List.of());
            message("No GitHub or GitLab repository in this project")
                .appendLine("Add a repository…", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, _ -> Ui.configure(project));
            return;
        }
        workflows.setPaintBusy(true);
        workflowLoader.load(() -> {
            repository.loadBranches();
            return client.workflows(repository.preferredBranch());
        }, found -> {
            workflows.setPaintBusy(false);
            showWorkflows(found);
            showHistory();
        }, e -> {
            workflows.setPaintBusy(false);
            showWorkflows(List.of());
            showRuns(List.of());
            failure(e);
        });
    }

    private void showWorkflows(List<CiWorkflow> found) {
        String selected = workflow() == null ? null : workflow().id();
        updating = true;
        workflowModel.removeAll();
        if (!found.isEmpty()) workflowModel.add(ALL);
        workflowModel.add(found);
        workflows.setSelectedIndex(0);
        for (int i = 0; i < workflowModel.getSize(); i++) if (workflowModel.getElementAt(i).id().equals(selected)) workflows.setSelectedIndex(i);
        updating = false;
    }

    /** Starts over with the newest page after the workflow or a filter changed. */
    private void showHistory() {
        olderLoader.cancel();
        older.setEnabled(true);
        pages = 1;
        showRuns(List.of());
        message("Loading runs…");
        pollRuns();
    }

    private RunFilter filter() {
        return new RunFilter(workflow(), branchFilter.value, statusFilter.value);
    }

    private void loadOlder() {
        CiClient client = client();
        if (client == null) return;
        older.setEnabled(false);
        RunFilter filter = filter();
        int page = pages + 1;
        olderLoader.load(() -> client.runs(filter, page), found -> {
            older.setEnabled(true);
            pages = page;
            // A run started meanwhile shifts the pages, so the next one can repeat a run.
            Set<Long> known = new HashSet<>();
            showRuns(Stream.concat(runs.stream(), found.stream()).filter(it -> known.add(it.id())).toList());
            older.setVisible(found.size() == CiRun.PAGE_SIZE);
        }, e -> {
            older.setEnabled(true);
            notifyFailure("Loading older runs failed", e);
        });
    }

    /** Refreshes while the tool window is visible, often only when something is going on. */
    private void pollRuns() {
        runLoader.cancel();
        CiClient client = client();
        if (client == null || workflowModel.isEmpty() || !visible) return;
        RunFilter filter = filter();
        runLoader.load(() -> client.runs(filter, 1), newest -> {
            showRuns(CiRun.refresh(runs, newest));
            if (pages == 1) older.setVisible(newest.size() == CiRun.PAGE_SIZE);
            if (newest.isEmpty()) message(filter.branch() == null && filter.status() == null ? "No runs yet" : "No runs match the filters");
            pollLater();
        }, e -> {
            showRuns(List.of());
            pages = 1;
            failure(e);
            pollLater();
        });
    }

    private void pollLater() {
        boolean waiting = awaited != null && Instant.now().isBefore(awaited.until());
        boolean active = runs.stream().anyMatch(it -> it.status().active());
        runLoader.after(waiting ? 2_000 : active ? 5_000 : 60_000, this::pollRuns);
    }

    private void showRuns(List<CiRun> found) {
        if (found.isEmpty()) older.setVisible(false);
        runs = found;
        Row before = history.getSelectedObject();
        showRows();
        CiRun started = awaited == null ? null : found.stream()
            .filter(it -> it.id() > awaited.lastKnownRun() && it.workflowId().equals(awaited.workflow().id())).findFirst().orElse(null);
        if (started != null) {
            awaited = null;
            history.open.add(Row.of(started).id());
            showRows();
            history.select(Row.of(started).id());
            history.scrollRectToVisible(history.getCellRect(history.getSelectedRow(), 0, true));
        } else if (before == null && !found.isEmpty()) {
            history.select(Row.of(found.getFirst()).id());
        }
        selected();
    }

    private void showRows() {
        List<Row> rows = new ArrayList<>();
        for (CiRun run : runs) {
            Row row = Row.of(run);
            rows.add(row);
            if (history.open.contains(row.id())) rows.addAll(Row.below(run, jobs.get(run.id()), history.open));
        }
        history.show(rows);
    }

    private void toggled() {
        showRows();
        loadJobs();
    }

    private void selected() {
        CiRun run = run();
        details.show(run, run == null ? null : jobs.get(run.id()));
        loadJobs();
    }

    /** Loads the jobs of all opened runs and of the selected one, unless they are known and cannot change any more. */
    private void loadJobs() {
        CiClient client = client();
        List<CiRun> wanted = runs.stream()
            .filter(it -> history.open.contains(Row.of(it).id()) || run() != null && run().id() == it.id())
            .filter(it -> {
                Row.Jobs known = jobs.get(it.id());
                return known == null || known.error() != null || known.active() || !known.run().equals(it);
            }).toList();
        Set<Long> ids = new HashSet<>(wanted.stream().map(CiRun::id).toList());
        // A slow answer must not be dropped by the next refresh.
        if (jobLoader.active() && ids.equals(loadingJobs)) return;
        loadingJobs = ids;
        if (client == null || wanted.isEmpty()) {
            jobLoader.cancel();
            return;
        }
        List<Callable<Row.Jobs>> calls = wanted.stream().<Callable<Row.Jobs>>map(it -> () -> jobs(client, it)).toList();
        jobLoader.load(() -> CiHttp.all(calls), found -> {
            for (Row.Jobs each : found) {
                jobs.put(each.run().id(), each);
                if (each.jobs() != null) history.openNews(each.run(), each.jobs());
            }
            showRows();
            CiRun run = run();
            details.show(run, run == null ? null : jobs.get(run.id()));
        }, e -> notifyFailure("Loading the jobs failed", e));
    }

    private static Row.Jobs jobs(CiClient client, CiRun run) {
        try {
            return new Row.Jobs(run, client.jobs(run), null);
        } catch (CiException e) {
            return new Row.Jobs(run, null, e.getMessage());
        }
    }

    private static String started(Row row) {
        Instant started = row.started();
        if (started == null) return "";
        return row.level() == 0 ? DateFormatUtil.formatPrettyDateTime(started.toEpochMilli()) : DateFormatUtil.formatTimeWithSeconds(started.toEpochMilli());
    }

    /** The one of a run is only known once its jobs are. */
    private String duration(Row row) {
        if (row.level() > 0) return Ui.duration(row.duration(Instant.now()));
        Row.Jobs known = jobs.get(row.run().id());
        return known == null || known.jobs() == null ? "" : Ui.duration(CiJob.duration(known.jobs()));
    }

    /** The job of the selected row. For a run it is the one that failed, or its first one. Null when there is none. */
    private CiJob logJob(RunTable table) {
        Row row = table.getSelectedObject();
        if (row == null || row.job() != null) return row == null ? null : row.job();
        Row.Jobs known = jobs.get(row.run().id());
        if (known == null || known.jobs() == null || known.jobs().isEmpty()) return null;
        return known.jobs().stream().filter(it -> it.status() == CiStatus.FAILED).findFirst().orElse(known.jobs().getFirst());
    }

    private void showLog(RunTable table) {
        CiJob job = logJob(table);
        CiClient client = client();
        if (job == null || client == null) return;
        Row row = table.getSelectedObject();
        Ui.openTab(project, job.url(), job.name() + " #" + row.run().number(), () -> new LogPanel(project, client, row.run(), job, row.step()),
            it -> ((LogPanel) it).showStep(row.step()));
    }

    private List<CiWorkflow> runnable() {
        if (client() == null) return List.of();
        List<CiWorkflow> choices = workflow() == null ? workflowModel.getItems() : List.of(workflow());
        return choices.stream().filter(CiWorkflow::runnable).toList();
    }

    private void startRun() {
        List<CiWorkflow> choices = runnable();
        if (choices.size() == 1) {
            openDialog(choices.getFirst());
            return;
        }
        JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
            .setTitle("Run Workflow")
            .setRenderer(new WorkflowRenderer())
            .setNamerForFiltering(CiWorkflow::name)
            .setItemChosenCallback(this::openDialog)
            .createPopup()
            .showInCenterOf(this);
    }

    private void openDialog(CiWorkflow workflow) {
        if (client() == null) return;
        RunDialog dialog = new RunDialog(project, repository(), workflow);
        if (!dialog.showAndGet()) return;
        awaited = new Awaited(workflow, dialog.lastKnownRun(), Instant.now().plusSeconds(60));
        branchFilter.value = null;
        statusFilter.value = null;
        showHistory();
    }

    private void change(String title, String question, Change change) {
        CiRun run = run();
        CiClient client = client();
        if (run == null || client == null) return;
        String name = title + " " + run.workflow() + " #" + run.number();
        if (!MessageDialogBuilder.okCancel(name, question).yesText(title).noText("Close").ask(project)) return;
        // One of its own, so that a second change does not stop the first.
        Loader loader = new Loader(project);
        loader.load(() -> {
            change.send(client, run);
            return run;
        }, _ -> loader.after(1_000, this::pollRuns), e -> notifyFailure(title + " failed", e));
    }

    private void notifyFailure(String title, CiException e) {
        NotificationGroupManager.getInstance().getNotificationGroup(Ui.ID)
            .createNotification(title, StringUtil.escapeXmlEntities(e.getMessage()), NotificationType.ERROR)
            .notify(project);
    }

    private StatusText message(String text) {
        return history.getEmptyText().setText(text);
    }

    private void failure(CiException e) {
        StatusText text = message(e.getMessage());
        if (e.status == 401) {
            text.appendLine("Log in…", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, _ -> {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, repository().host);
                loadWorkflows();
            });
        }
        text.appendLine("Try again", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, _ -> loadWorkflows());
    }

    @Override
    public void dispose() {
        watches.forEach(it -> it.cancel(null));
        for (Loader loader : List.of(repositoryLoader, workflowLoader, runLoader, olderLoader, jobLoader)) loader.cancel();
    }

    private static final class WorkflowRenderer extends ColoredListCellRenderer<CiWorkflow> {
        @Override
        protected void customizeCellRenderer(@NotNull JList<? extends CiWorkflow> list, CiWorkflow value, int index, boolean selected, boolean hasFocus) {
            if (value == ALL) {
                setIcon(AllIcons.Nodes.Folder);
                append(value.name());
                return;
            }
            setIcon(value.runnable() ? AllIcons.Actions.Execute : AllIcons.FileTypes.Yaml);
            append(value.name(), value.runnable() ? SimpleTextAttributes.REGULAR_ATTRIBUTES : SimpleTextAttributes.GRAYED_ATTRIBUTES);
            append("  " + value.path().substring(value.path().lastIndexOf('/') + 1), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
            setToolTipText(value.runnable() ? "Double-click to run"
                : "Cannot be started by hand: no workflow_dispatch trigger on the current or the default branch");
        }
    }
}
