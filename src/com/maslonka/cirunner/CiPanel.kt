package com.maslonka.cirunner

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ex.ComboBoxAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.ColoredTableCellRenderer
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.table.TableView
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.text.DateFormatUtil
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.ListTableModel
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.components.BorderLayoutPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.awt.event.HierarchyEvent
import java.awt.event.MouseEvent
import java.time.Duration
import java.time.Instant
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JTable
import javax.swing.JTree
import javax.swing.ListSelectionModel
import javax.swing.table.TableCellRenderer
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

internal const val ID = "CI Runner"
private val LOG_URL = Key.create<String>("CiRunner.log")
private val ALL = CiWorkflow("", "All workflows", "", false)

class CiToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = CiPanel(project) { client, run, job, step -> openLog(project, toolWindow, client, run, job, step) }
        toolWindow.setAdditionalGearActions(DefaultActionGroup(action("Configure Repositories…", AllIcons.General.Settings, { true }) { configure(project) }))
        val content = toolWindow.contentManager.factory.createContent(panel, "Runs", false)
        content.setDisposer(panel)
        content.preferredFocusableComponent = panel.workflows
        content.isCloseable = false
        toolWindow.contentManager.addContent(content)
    }

    private fun openLog(project: Project, toolWindow: ToolWindow, client: CiClient, run: CiRun, job: CiJob, step: Int?) {
        val manager = toolWindow.contentManager
        val opened = manager.contents.find { it.getUserData(LOG_URL) == job.url }
        if (step != null) (opened?.component as? LogPanel)?.showStep(step)
        val content = opened ?: LogPanel(project, client, run, job, step).let { panel ->
            manager.factory.createContent(panel, "${job.name} #${run.number}", false).also {
                it.setDisposer(panel)
                it.putUserData(LOG_URL, job.url)
                manager.addContent(it)
            }
        }
        manager.setSelectedContent(content, true)
    }
}

@Service(Service.Level.PROJECT)
private class CiScope(val scope: CoroutineScope)

/** A scope on the UI thread for one panel, which cancels it when it is closed. */
internal fun Project.ciScope() = service<CiScope>().scope.let {
    CoroutineScope(it.coroutineContext + SupervisorJob(it.coroutineContext.job) + Dispatchers.EDT)
}

private val CiStatus.icon: Icon
    get() = when (this) {
        CiStatus.QUEUED -> AllIcons.RunConfigurations.TestNotRan
        CiStatus.RUNNING -> AnimatedIcon.Default.INSTANCE
        CiStatus.SUCCESS -> AllIcons.RunConfigurations.TestPassed
        CiStatus.FAILED -> AllIcons.RunConfigurations.TestError
        CiStatus.CANCELLED -> AllIcons.RunConfigurations.TestTerminated
        CiStatus.SKIPPED -> AllIcons.RunConfigurations.TestIgnored
        CiStatus.ACTION_REQUIRED -> AllIcons.General.Warning
    }

/** Laid out like the Git log: workflows on the left, runs in the middle, details of the selected run on the right. */
class CiPanel(
    private val project: Project,
    private val openLog: (CiClient, CiRun, CiJob, step: Int?) -> Unit,
) : SimpleToolWindowPanel(false, true), Disposable {
    private val scope = project.ciScope()
    private val repositories = ComboBox<CiRepository>()
    private val workflowModel = DefaultListModel<CiWorkflow>()
    val workflows = JBList(workflowModel)
    private val runModel = ListTableModel<CiRun>(
        column("Status", { it.status.text }) { it.status.icon },
        column("Run", { it.title }, { "#${it.number}  " }),
        column("Workflow", { it.workflow }),
        column("Branch", { it.branch }) { AllIcons.Vcs.Branch },
        column("Started", { DateFormatUtil.formatPrettyDateTime(it.started.toEpochMilli()) }),
    )
    private val runs = TableView(runModel)
    private val branchFilter = FilterAction("Branch", { repository?.branches().orEmpty() }, { it }, ::showHistory)
    private val statusFilter = FilterAction(
        "Status", { listOf(CiStatus.RUNNING, CiStatus.SUCCESS, CiStatus.FAILED, CiStatus.CANCELLED) }, { it.text }, ::showHistory,
    )
    private val older = ActionLink("Load older runs") { loadOlder() }
    private val runTitle = JBLabel().apply { font = JBUI.Fonts.label().asBold() }
    private val runDetails = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }
    private val jobRoot = DefaultMutableTreeNode()
    private val jobModel = DefaultTreeModel(jobRoot)
    private val jobs = Tree(jobModel)

    private var updating = false
    private var workflowLoad: Job? = null
    private var polling: Job? = null
    private var jobLoad: Job? = null
    private var olderLoad: Job? = null
    private var pages = 1
    private var shownRun: Long? = null
    private var shownJobs = emptyList<CiJob>()

    /** After a start the list is polled quickly and the new run gets selected once GitHub or GitLab lists it. */
    private class Awaited(val workflow: CiWorkflow, val lastKnownRun: Long, val until: Instant)

    private var awaited: Awaited? = null

    private val repository get() = repositories.selectedItem as? CiRepository
    private val client get() = repository?.client
    private val workflow get() = workflows.selectedValue?.takeIf { it !== ALL }
    private val run get() = runs.selectedObject

    init {
        val start = action("Run Workflow…", AllIcons.Actions.Execute, { runnable().isNotEmpty() }, ::startRun)
        val rerun = action("Re-run", AllIcons.Actions.Rerun, { run?.canRerun == true }) {
            change("Re-run", "Run it again with the same parameters?") { client, run -> client.rerun(run) }
        }
        val cancel = action("Cancel Run", AllIcons.Actions.Suspend, { run?.status?.active == true }) {
            change("Cancel", "Stop this run?") { client, run -> client.cancel(run) }
        }
        val browse = action("Open in Browser", AllIcons.General.Web, { run != null }) { BrowserUtil.browse(run!!.url) }
        val refresh = action("Refresh", AllIcons.Actions.Refresh, { client != null }, ::loadWorkflows)
        val manager = ActionManager.getInstance()
        toolbar = manager.createActionToolbar(ID, DefaultActionGroup(start, rerun, cancel).apply {
            addSeparator()
            addAll(refresh, browse)
        }, false).also { it.targetComponent = this }.component

        workflows.selectionMode = ListSelectionModel.SINGLE_SELECTION
        workflows.cellRenderer = WorkflowRenderer()
        workflows.accessibleContext.accessibleName = "Workflows"
        workflows.emptyText.text = "No workflows"
        workflows.addListSelectionListener { if (!it.valueIsAdjusting && !updating) showHistory() }
        PopupHandler.installPopupMenu(workflows, DefaultActionGroup(start, refresh), ID)
        onDoubleClick(workflows) { if (workflow?.runnable == true) startRun() }

        runs.setShowGrid(false)
        runs.selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
        runs.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true)
        runs.accessibleContext.accessibleName = "Runs"
        runs.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting && !updating) loadJobs() }
        listOf(100, 420, 140, 130, 135).forEachIndexed { index, width ->
            runs.columnModel.getColumn(index).preferredWidth = JBUI.scale(width)
        }
        // The status and the time stay readable when the tool window is narrow.
        for (index in listOf(0, 4)) runs.columnModel.getColumn(index).let { it.minWidth = it.preferredWidth }
        PopupHandler.installPopupMenu(runs, DefaultActionGroup(rerun, cancel, browse), ID)
        onDoubleClick(runs) { run?.let { BrowserUtil.browse(it.url) } }

        jobs.isRootVisible = false
        jobs.showsRootHandles = true
        jobs.cellRenderer = JobRenderer()
        jobs.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true)
        jobs.accessibleContext.accessibleName = "Jobs of the selected run"
        jobs.emptyText.text = "Select a run to see its jobs"
        // Otherwise a double-click would also fold the job.
        jobs.toggleClickCount = 0
        val log = action("Show Log", AllIcons.Actions.ToggleVisibility, { selectedJob() != null }, ::showLog)
        log.registerCustomShortcutSet(CommonShortcuts.ENTER, jobs)
        val browseJob = action("Open in Browser", AllIcons.General.Web, { selectedJob() != null }) { BrowserUtil.browse(selectedJob()!!.url) }
        PopupHandler.installPopupMenu(jobs, DefaultActionGroup(log, browseJob), ID)
        onDoubleClick(jobs, ::showLog)

        repositories.isVisible = false
        repositories.accessibleContext.accessibleName = "Repository"
        repositories.addActionListener { if (!updating) {
            branchFilter.value = null
            loadWorkflows()
        } }
        val left = BorderLayoutPanel().addToTop(repositories).addToCenter(ScrollPaneFactory.createScrollPane(workflows, true))
        left.minimumSize = JBUI.size(120, 0)
        val filters = manager.createActionToolbar(ID, DefaultActionGroup(branchFilter, statusFilter), true).also { it.targetComponent = runs }
        older.isVisible = false
        val history = BorderLayoutPanel()
            .addToTop(filters.component.apply { border = JBUI.Borders.customLineBottom(JBColor.border()) })
            .addToCenter(ScrollPaneFactory.createScrollPane(runs, true))
            .addToBottom(BorderLayoutPanel().addToLeft(older).withBorder(JBUI.Borders.empty(4, 8)))
        val header = BorderLayoutPanel(0, 4).addToTop(runTitle).addToCenter(runDetails).withBorder(JBUI.Borders.empty(8, 12))
        val right = OnePixelSplitter(false, "CiRunner.jobs", 0.7f).apply {
            firstComponent = history
            secondComponent = BorderLayoutPanel().addToTop(header).addToCenter(ScrollPaneFactory.createScrollPane(jobs, true))
            // A long run title must not take the space of the history.
            secondComponent.minimumSize = JBUI.size(160, 0)
        }
        setContent(OnePixelSplitter(false, "CiRunner.workflows", 0.18f).apply {
            firstComponent = left
            secondComponent = right
        })

        addHierarchyListener {
            if (it.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
                if (isShowing) pollRuns() else polling?.cancel()
            }
        }
        message("Looking for GitHub and GitLab repositories…")
        watchRepositories()
    }

    private fun watchRepositories() = scope.launch {
        val sources = CiHost.EP.extensionList.map { it.repositories(project) }
        val all = if (sources.isEmpty()) flowOf(emptyList()) else combine(sources) { found ->
            found.toList().flatten().sortedBy { it.order }.distinctBy { it.host to it.name.lowercase() }
        }
        all.distinctUntilChangedBy { found -> found.map { it.key } }.collect { found ->
            val selected = repository?.key
            updating = true
            repositories.removeAllItems()
            found.forEach(repositories::addItem)
            found.find { it.key == selected }?.let(repositories::setSelectedItem)
            if (repository?.key != selected) branchFilter.value = null
            repositories.isVisible = found.size > 1
            updating = false
            loadWorkflows()
        }
    }

    private fun loadWorkflows() {
        workflowLoad?.cancel()
        polling?.cancel()
        val repository = repository
        val client = repository?.client
        if (client == null) {
            showWorkflows(emptyList())
            showRuns(emptyList())
            return showNoClient()
        }
        workflows.setPaintBusy(true)
        workflowLoad = scope.launch {
            try {
                repository.loadBranches()
                showWorkflows(client.workflows(repository.preferredBranch()))
                showHistory()
            } catch (e: CiException) {
                showWorkflows(emptyList())
                showRuns(emptyList())
                failure(e)
            } finally {
                workflows.setPaintBusy(false)
            }
        }
    }

    private fun showNoClient() {
        val repository = repository
        if (repository == null) {
            message("No GitHub or GitLab repository in this project")
                .appendLine("Add a repository…", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { configure(project) }
            return
        }
        message("Log in to ${repository.host} to see the workflows of ${repository.name}")
            .appendLine("Log in…", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, repository.host)
            }
    }

    private fun showWorkflows(found: List<CiWorkflow>) {
        val selected = workflow?.id
        updating = true
        workflowModel.clear()
        if (found.isNotEmpty()) workflowModel.addElement(ALL)
        found.forEach(workflowModel::addElement)
        workflows.selectedIndex = (0 until workflowModel.size).firstOrNull { workflowModel[it].id == selected } ?: 0
        updating = false
    }

    /** Starts over with the newest page after the workflow or a filter changed. */
    private fun showHistory() {
        olderLoad?.cancel()
        pages = 1
        showRuns(emptyList())
        message("Loading runs…")
        pollRuns()
    }

    private fun filter() = RunFilter(workflow, branchFilter.value, statusFilter.value)

    private fun loadOlder() {
        val client = client ?: return
        olderLoad?.cancel()
        older.isEnabled = false
        olderLoad = scope.launch {
            try {
                val found = client.runs(filter(), pages + 1)
                pages++
                // A run started meanwhile shifts the pages, so the next one can repeat a run.
                showRuns((runModel.items + found).distinctBy { it.id })
                older.isVisible = found.size == PAGE_SIZE
            } catch (e: CiException) {
                notifyFailure("Loading older runs failed", e)
            } finally {
                older.isEnabled = true
            }
        }
    }

    /** Refreshes while the tool window is visible, often only when something is going on. */
    private fun pollRuns() {
        polling?.cancel()
        val client = client ?: return
        if (workflowModel.isEmpty || !isShowing) return
        val filter = filter()
        polling = scope.launch {
            while (true) {
                try {
                    val newest = client.runs(filter, 1)
                    showRuns(runModel.items.refreshedWith(newest))
                    if (pages == 1) older.isVisible = newest.size == PAGE_SIZE
                    if (newest.isEmpty()) message(if (filter.branch == null && filter.status == null) "No runs yet" else "No runs match the filters")
                } catch (e: CiException) {
                    showRuns(emptyList())
                    pages = 1
                    failure(e)
                }
                val waiting = awaited?.let { Instant.now() < it.until } ?: false
                delay(if (waiting) 2_000 else if (runModel.items.any { it.status.active }) 5_000 else 60_000)
            }
        }
    }

    private fun showRuns(found: List<CiRun>) {
        if (found.isEmpty()) older.isVisible = false
        val started = awaited?.let { start -> found.firstOrNull { it.id > start.lastKnownRun && it.workflowId == start.workflow.id } }
        if (started != null) awaited = null
        val selected = started?.id ?: run?.id
        updating = true
        runModel.items = found
        val index = found.indexOfFirst { it.id == selected }
        if (index >= 0) {
            runs.selectionModel.setSelectionInterval(index, index)
            if (started != null) runs.scrollRectToVisible(runs.getCellRect(index, 0, true))
        }
        updating = false
        if (run == null || run?.id != shownRun || run?.status?.active == true || shownJobs.any { it.status.active }) loadJobs()
    }

    private fun loadJobs() {
        jobLoad?.cancel()
        val run = run
        val client = client
        if (run?.id != shownRun) {
            shownRun = run?.id
            showJobs(emptyList())
        }
        showHeader()
        if (run == null || client == null) {
            jobs.emptyText.text = "Select a run to see its jobs"
            return
        }
        if (shownJobs.isEmpty()) jobs.emptyText.text = "Loading jobs…"
        jobLoad = scope.launch {
            try {
                showJobs(client.jobs(run))
                jobs.emptyText.text = "This run has no jobs yet"
            } catch (e: CiException) {
                showJobs(emptyList())
                jobs.emptyText.text = e.message.orEmpty()
            }
        }
    }

    private fun showHeader() {
        val run = run
        runTitle.icon = run?.status?.icon
        runTitle.text = run?.let { "${it.title}  #${it.number}" }.orEmpty()
        runTitle.toolTipText = run?.title
        runDetails.text = run?.let {
            listOfNotNull(it.status.text, shownJobs.duration()?.format(), it.branch, it.trigger).joinToString(" · ")
        }.orEmpty()
    }

    private fun showJobs(found: List<CiJob>) {
        if (found == shownJobs) return
        val known = shownJobs.map { it.name }.toSet()
        val expanded = nodes().filter { jobs.isExpanded(TreePath(it.path)) }.map { (it.userObject as CiJob).name }.toSet()
        shownJobs = found
        showHeader()
        jobRoot.removeAllChildren()
        found.forEach { job ->
            jobRoot.add(DefaultMutableTreeNode(job).apply { job.steps.forEach { add(DefaultMutableTreeNode(it, false)) } })
        }
        jobModel.reload()
        // Jobs that need attention open by themselves the first time they are shown.
        nodes().filter {
            val job = it.userObject as CiJob
            job.name in expanded || (job.name !in known && (job.status == CiStatus.FAILED || job.status == CiStatus.RUNNING))
        }.forEach { jobs.expandPath(TreePath(it.path)) }
    }

    /** The job itself or the one a selected step belongs to. */
    private fun selectedJob() = jobs.selectionPath?.path?.firstNotNullOfOrNull { (it as? DefaultMutableTreeNode)?.userObject as? CiJob }

    private fun showLog() {
        val job = selectedJob() ?: return
        val step = (jobs.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? CiStep
        openLog(client ?: return, run ?: return, job, step?.let { job.steps.indexOfFirst { other -> other === it } })
    }

    private fun nodes() = jobRoot.children().toList().filterIsInstance<DefaultMutableTreeNode>()

    private fun runnable(): List<CiWorkflow> = if (client == null) emptyList() else
        (workflow?.let(::listOf) ?: (0 until workflowModel.size).map(workflowModel::get)).filter { it.runnable }

    private fun startRun() {
        val choices = runnable()
        if (choices.size == 1) return openDialog(choices.single())
        JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
            .setTitle("Run Workflow")
            .setRenderer(WorkflowRenderer())
            .setNamerForFiltering { it.name }
            .setItemChosenCallback(::openDialog)
            .createPopup()
            .showInCenterOf(this)
    }

    private fun openDialog(workflow: CiWorkflow) {
        val repository = repository?.takeIf { it.client != null } ?: return
        val dialog = RunDialog(project, scope, repository, workflow)
        if (dialog.showAndGet()) {
            awaited = Awaited(workflow, dialog.lastKnownRun, Instant.now().plusSeconds(60))
            branchFilter.value = null
            statusFilter.value = null
            showHistory()
        }
    }

    private fun change(title: String, question: String, request: suspend (CiClient, CiRun) -> Unit) {
        val run = run ?: return
        val client = client ?: return
        if (!MessageDialogBuilder.okCancel("$title ${run.workflow} #${run.number}", question).yesText(title).noText("Close").ask(project)) return
        scope.launch {
            try {
                request(client, run)
                delay(1_000)
                pollRuns()
            } catch (e: CiException) {
                notifyFailure("$title failed", e)
            }
        }
    }

    private fun notifyFailure(title: String, e: CiException) = NotificationGroupManager.getInstance().getNotificationGroup(ID)
        .createNotification(title, StringUtil.escapeXmlEntities(e.message.orEmpty()), NotificationType.ERROR)
        .notify(project)

    private fun message(text: String): StatusText = runs.emptyText.setText(text)

    private fun failure(e: CiException) {
        message(e.message.orEmpty()).appendLine("Try again", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { loadWorkflows() }
    }

    override fun dispose() = scope.cancel()

    private class WorkflowRenderer : ColoredListCellRenderer<CiWorkflow>() {
        override fun customizeCellRenderer(list: JList<out CiWorkflow>, value: CiWorkflow, index: Int, selected: Boolean, hasFocus: Boolean) {
            if (value === ALL) {
                icon = AllIcons.Nodes.Folder
                append(value.name)
                return
            }
            icon = if (value.runnable) AllIcons.Actions.Execute else AllIcons.FileTypes.Yaml
            append(value.name, if (value.runnable) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes.GRAYED_ATTRIBUTES)
            append("  ${value.path.substringAfterLast('/')}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
            toolTipText = if (value.runnable) "Double-click to run" else "Cannot be started by hand: no workflow_dispatch trigger on the current or the default branch"
        }
    }

    private class JobRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
            val (name, status) = when (val item = (value as? DefaultMutableTreeNode)?.userObject) {
                is CiJob -> listOfNotNull(item.name, listOf(item).duration()?.takeIf { it.toSeconds() > 0 }?.format()).joinToString("  ") to item.status
                is CiStep -> item.name to item.status
                else -> return
            }
            icon = status.icon
            append(name)
            if (status != CiStatus.SUCCESS) append("  ${status.text}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }
}

private fun configure(project: Project) = ShowSettingsUtil.getInstance().showSettingsDialog(project, CiConfigurable::class.java)

private fun Duration.format() = StringUtil.formatDuration(toSeconds() * 1000)

private fun column(name: String, text: (CiRun) -> String, prefix: (CiRun) -> String = { "" }, icon: (CiRun) -> Icon? = { null }) = object : ColumnInfo<CiRun, String>(name) {
    override fun valueOf(run: CiRun) = text(run)

    override fun getRenderer(run: CiRun): TableCellRenderer = object : ColoredTableCellRenderer() {
        override fun customizeCellRenderer(table: JTable, value: Any?, selected: Boolean, hasFocus: Boolean, row: Int, column: Int) {
            this.icon = icon(run)
            // Extends the selection under the icon.
            setFocusBorderAroundIcon(true)
            append(prefix(run), SimpleTextAttributes.GRAYED_ATTRIBUTES)
            append(value?.toString().orEmpty())
        }
    }
}

/** A drop-down such as "Branch: main", the way the Git log filters commits. */
private class FilterAction<T : Any>(
    private val name: String,
    private val values: () -> List<T>,
    private val text: (T) -> String,
    private val changed: () -> Unit,
) : ComboBoxAction(), DumbAware {
    var value: T? = null

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.text = value?.let { "$name: ${text(it)}" } ?: name
    }

    override fun createPopupActionGroup(button: JComponent, context: DataContext) =
        DefaultActionGroup(listOf(choice("All", null)) + values().map { choice(text(it), it) })

    private fun choice(label: String, choice: T?) = object : DumbAwareAction() {
        init {
            // Branch names may contain underscores, which are mnemonics in action texts.
            templatePresentation.setText(label, false)
        }

        override fun actionPerformed(e: AnActionEvent) {
            value = choice
            changed()
        }
    }
}

internal fun action(text: String, icon: Icon, enabled: () -> Boolean, perform: () -> Unit) = object : DumbAwareAction(text, null, icon) {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = enabled()
    }
    override fun actionPerformed(e: AnActionEvent) = perform()
}

private fun onDoubleClick(component: JComponent, perform: () -> Unit) {
    object : DoubleClickListener() {
        override fun onDoubleClick(event: MouseEvent): Boolean {
            perform()
            return true
        }
    }.installOn(component)
}
