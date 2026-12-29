package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.StatusText;
import com.intellij.util.ui.components.BorderLayoutPanel;
import kotlinx.coroutines.Job;
import kotlinx.coroutines.flow.Flow;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import java.awt.Component;
import java.awt.GridLayout;
import java.awt.event.ActionListener; import java.awt.event.HierarchyEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/** Workflows on the left, the history of runs in the middle and the selected run on the right. */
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

    private List<CiRepository> repositories = List.of();
    private CiRepository repository;
    private final CollectionListModel<CiWorkflow> workflowModel = new CollectionListModel<>();
    final JBList<CiWorkflow> workflows = new JBList<>(workflowModel);
    final SearchTextField search = new SearchTextField(false);
    /** All of them, the list may show fewer. */
    private List<CiWorkflow> loadedWorkflows = List.of();
    /** How the last run of each workflow ended, by the id of the workflow. */
    private final Map<String, CiStatus> latest = new HashMap<>();
    final RunTable history = new RunTable("Run / branch", () -> {},
        RunTable.column("Started", true, false, it -> Ui.when(it.run().started().toEpochMilli())),
        RunTable.column("Duration", false, false, this::duration));
    final DetailsPanel details;
    private final Desk desk;
    /** The repository above its workflows. */
    private final JBLabel repositoryName = Ui.caption("");
    private final JBLabel runCount = Ui.caption("");
    private final ActionLink older = new ActionLink("Load older runs", (ActionListener) _ -> loadOlder());
    private final FilterBox<String> branchFilter = new FilterBox<>("All branches",
        () -> repository() == null ? List.of() : repository().branches(), it -> it, this::showHistory);
    private final FilterBox<CiStatus> statusFilter = new FilterBox<>("All statuses",
        () -> List.of(CiStatus.RUNNING, CiStatus.SUCCESS, CiStatus.FAILED, CiStatus.CANCELLED), it -> it.text, this::showHistory);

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
        super(true, true);
        this.project = project;
        details = new DetailsPanel(project, this::openJob);
        repositoryLoader = new Loader(project);
        workflowLoader = new Loader(project);
        runLoader = new Loader(project);
        olderLoader = new Loader(project);
        jobLoader = new Loader(project);

        AnAction start = Ui.tool("Run", Look.icon("run"), Look.GREEN, () -> !runnable().isEmpty(), this::startRun);
        AnAction rerun = Ui.tool("Rerun", Look.icon("rerun"), null, () -> run() != null && run().canRerun(),
            () -> change("Rerun", "Run it again with the same parameters?", CiClient::rerun));
        AnAction cancel = Ui.tool("Stop", Look.icon("stop"), Look.RED, () -> run() != null && run().status().active(),
            () -> change("Stop", "Stop this run?", CiClient::cancel));
        AnAction log = logAction(history);
        AnAction refresh = Ui.tool("Refresh", Look.icon("rerun"), null, () -> client() != null, this::loadWorkflows);
        AnAction settings = Ui.tool("Settings", AllIcons.General.Settings, null, () -> true, () -> Ui.configure(project));
        DefaultActionGroup actions = new DefaultActionGroup(start, rerun, cancel);
        actions.addSeparator();
        actions.addAll(refresh, log, browseAction(history));
        actions.addSeparator();
        actions.add(settings);

        workflows.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        workflows.setCellRenderer(new WorkflowRenderer());
        workflows.setFixedCellHeight(JBUI.scale(32));
        workflows.getAccessibleContext().setAccessibleName("Workflows");
        workflows.getEmptyText().setText("No workflows");
        workflows.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        search.getTextEditor().getEmptyText().setText("Find workflows…");
        search.getTextEditor().getAccessibleContext().setAccessibleName("Find a workflow");
        search.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                filterWorkflows();
            }
        });
        workflows.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updating) showHistory();
        });
        PopupHandler.installPopupMenu(workflows, new DefaultActionGroup(start, refresh), Ui.ID);
        Ui.onDoubleClick(workflows, () -> {
            if (workflow() != null && workflow().runnable()) startRun();
        });

        history.getAccessibleContext().setAccessibleName("Runs");
        history.widths(230, 90, 90);
        FlatHeader.install(history, 14, false);
        // The time stays readable when the tool window is narrow.
        for (int column : new int[]{1, 2}) history.getColumnModel().getColumn(column).setMinWidth(JBUI.scale(70));
        history.onSelect(this::selected);
        PopupHandler.installPopupMenu(history, new DefaultActionGroup(log, rerun, cancel, browseAction(history)), Ui.ID);
        PopupHandler.installPopupMenu(details.timeline, new DefaultActionGroup(logAction(details.timeline), browseAction(details.timeline)), Ui.ID);
        // A run has several logs, a double-click on it would have to guess.
        Ui.onDoubleClick(details.timeline, () -> {
            if (logJob(details.timeline) != null) showLog(details.timeline);
        });

        ActionGroup menu = new ActionGroup() {
            @Override
            public AnAction @NotNull [] getChildren(@Nullable AnActionEvent e) {
                List<AnAction> all = new ArrayList<>();
                if (repositories.size() > 1) {
                    for (CiRepository each : repositories) {
                        all.add(Ui.action(each.toString(), each == repository ? AllIcons.Actions.Checked : null, () -> true, () -> choose(each)));
                    }
                    all.add(Separator.getInstance());
                }
                all.addAll(List.of(start, refresh, settings));
                return all.toArray(AnAction.EMPTY_ARRAY);
            }
        };
        JComponent left = new BorderLayoutPanel()
            .addToTop(new BorderLayoutPanel().addToTop(Ui.heading("Workflows", Desk.more(menu, "Repositories and actions"))).addToCenter(Ui.spaced(search))
                .addToBottom(repositoryName))
            .addToCenter(ScrollPaneFactory.createScrollPane(workflows, true));
        left.setMinimumSize(JBUI.size(140, 0));
        repositoryName.setBorder(JBUI.Borders.empty(4, 14, 8, 8));
        JPanel filters = new JPanel(new GridLayout(1, 2, JBUI.scale(8), 0));
        filters.add(branchFilter);
        filters.add(statusFilter);
        runCount.setFont(JBUI.Fonts.smallFont().asBold());
        older.setVisible(false);
        older.setBorder(JBUI.Borders.empty(4, 8));
        BorderLayoutPanel above = new BorderLayoutPanel().addToTop(Ui.heading("Run history", runCount)).addToCenter(Ui.spaced(filters));
        above.setBorder(JBUI.Borders.customLineBottom(Look.LINE));
        BorderLayoutPanel middle = new BorderLayoutPanel().addToTop(above)
            .addToCenter(ScrollPaneFactory.createScrollPane(history, true))
            .addToBottom(new BorderLayoutPanel().addToLeft(older));
        middle.setMinimumSize(JBUI.size(220, 0));
        OnePixelSplitter right = new OnePixelSplitter(false, "PipelineDesk.history", 0.3f);
        right.setFirstComponent(middle);
        right.setSecondComponent(details);
        OnePixelSplitter all = new OnePixelSplitter(false, "PipelineDesk.list", 0.175f);
        all.setFirstComponent(left);
        all.setSecondComponent(right);
        desk = new Desk(project, Ui.toolbar(this, true, actions), all);
        setContent(desk);
        desk.connection("Connecting…", Look.GRAY);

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
        AnAction action = Ui.tool("Logs", AllIcons.Debugger.Console, null, () -> logJob(table) != null, () -> showLog(table));
        action.registerCustomShortcutSet(CommonShortcuts.ENTER, table);
        return action;
    }

    private static AnAction browseAction(RunTable table) {
        return Ui.tool("Open in browser", Look.icon("external"), null, () -> table.getSelectedObject() != null, () -> {
            Row row = table.getSelectedObject();
            BrowserUtil.browse(row.job() == null ? row.run().url() : row.job().url());
        });
    }

    private CiRepository repository() {
        return repository;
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
        CiRepository before = repository;
        repositories = found;
        repository = found.stream().filter(it -> before != null && it.key().equals(before.key())).findFirst().orElse(found.isEmpty() ? null : found.getFirst());
        if (before == null || repository == null || !repository.key().equals(before.key())) branchFilter.value(null);
        loadWorkflows();
    }

    private void choose(CiRepository chosen) {
        repository = chosen;
        branchFilter.value(null);
        loadWorkflows();
    }

    private void loadWorkflows() {
        runLoader.cancel();
        jobs.clear();
        latest.clear();
        CiRepository repository = repository();
        CiClient client = client();
        repositoryName.setText(repository == null ? " " : (repository.name + " / workflows").toUpperCase(Locale.ROOT));
        desk.connection(client == null ? "Not connected" : "Connecting…", Look.GRAY);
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
            desk.connected(repository.name);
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
        loadedWorkflows = found;
        filterWorkflows();
    }

    /** The selected one stays in the list, so that typing does not change the history. */
    private void filterWorkflows() {
        String selected = workflow() == null ? null : workflow().id();
        String text = search.getText().trim();
        updating = true;
        workflowModel.removeAll();
        if (!loadedWorkflows.isEmpty()) workflowModel.add(ALL);
        workflowModel.add(loadedWorkflows.stream().filter(it -> it.id().equals(selected)
            || StringUtil.containsIgnoreCase(it.name(), text) || StringUtil.containsIgnoreCase(it.path(), text)).toList());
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
        return new RunFilter(workflow(), branchFilter.value(), statusFilter.value());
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
            if (filter.branch() == null && filter.status() == null) {
                newest.reversed().forEach(it -> latest.put(it.workflowId(), it.status()));
                workflows.repaint();
            }
            if (pages == 1) older.setVisible(newest.size() == CiRun.PAGE_SIZE);
            showRuns(CiRun.refresh(runs, newest));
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
            history.select(Row.of(started).id());
            history.scrollRectToVisible(history.getCellRect(history.getSelectedRow(), 0, true));
        } else if (before == null && !found.isEmpty()) {
            history.select(Row.of(found.getFirst()).id());
        }
        selected();
    }

    private void showRows() {
        history.mixed = workflow() == null;
        history.show(runs.stream().map(Row::of).toList());
        // The filters and the older pages are why it can be fewer than there are.
        runCount.setText(runs.isEmpty() ? "" : runs.size() + (older.isVisible() ? "+" : "") + (runs.size() == 1 ? " run" : " runs"));
        desk.footer("GitHub Actions · " + (workflow() == null ? ALL.name() : workflow().name()), "Updated " + DateFormatUtil.formatTime(System.currentTimeMillis()));
    }

    private void selected() {
        CiRun run = run();
        details.show(client(), run, run == null ? null : jobs.get(run.id()));
        loadJobs();
    }

    /** Loads the jobs of the selected run, unless they are known and cannot change any more. */
    private void loadJobs() {
        CiClient client = client();
        List<CiRun> wanted = runs.stream()
            .filter(it -> run() != null && run().id() == it.id())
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
            for (Row.Jobs each : found) jobs.put(each.run().id(), each);
            showRows();
            CiRun run = run();
            details.show(client, run, run == null ? null : jobs.get(run.id()));
        }, e -> notifyFailure("Loading the jobs failed", e));
    }

    private static Row.Jobs jobs(CiClient client, CiRun run) {
        try {
            return new Row.Jobs(run, client.jobs(run), null);
        } catch (CiException e) {
            return new Row.Jobs(run, null, e.getMessage());
        }
    }

    private String duration(Row row) {
        Row.Jobs known = jobs.get(row.run().id());
        return Ui.duration(row.run().duration(known == null ? null : known.jobs(), Instant.now()));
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

    private void openJob(String row) {
        if (details.timeline.select(row)) showLog(details.timeline);
    }

    private List<CiWorkflow> runnable() {
        if (client() == null) return List.of();
        List<CiWorkflow> choices = workflow() == null ? loadedWorkflows : List.of(workflow());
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
        branchFilter.value(null);
        statusFilter.value(null);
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
        desk.connection("Not connected", Look.RED);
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
        Disposer.dispose(details);
        for (Loader loader : List.of(repositoryLoader, workflowLoader, runLoader, olderLoader, jobLoader)) loader.cancel();
    }

    /** The name on the left, how the last run ended on the right. */
    private final class WorkflowRenderer implements ListCellRenderer<CiWorkflow> {
        private final Cell cell = new Cell();

        @Override
        public Component getListCellRendererComponent(JList<? extends CiWorkflow> list, CiWorkflow value, int index, boolean selected, boolean hasFocus) {
            CiStatus last = latest.get(value.id());
            cell.start(list, selected).round().left(18).front(value == ALL ? AllIcons.Nodes.Folder : Ui.WORKFLOW).end(last == null ? null : last.icon());
            if (value == ALL || value.runnable()) cell.plain(value.name());
            else cell.gray(value.name());
            return cell.done(value == ALL ? null : value.path().substring(value.path().lastIndexOf('/') + 1) + ". " + (last == null ? "" : "Last run: " + last.text + ". ")
                + (value.runnable() ? "Double-click to run" : "Cannot be started by hand: no workflow_dispatch trigger on the current or the default branch"));
        }
    }
}
