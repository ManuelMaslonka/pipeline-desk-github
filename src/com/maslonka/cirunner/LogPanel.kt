package com.maslonka.cirunner

import com.intellij.execution.process.AnsiEscapeDecoder
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.undo.UndoUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.actions.ScrollToTheEndToolbarAction
import com.intellij.openapi.editor.actions.ToggleUseSoftWrapsToolbarAction
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.softwrap.SoftWrapAppliancePlaces
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.swing.SwingUtilities

private const val PLACE = "CiRunnerLog"

private class Span(val start: Int, val end: Int, val type: ConsoleViewContentType)

private class Fold(val start: Int, val end: Int, val title: String, val collapsed: Boolean)

private class RenderedLog(val text: String, val spans: List<Span>, val folds: List<Fold>, val errorLine: Int?, val stepLines: List<Int?>)

/** The log of one job. It is an editor rather than a console, because a console drops the start of a log over 1 MB. */
class LogPanel(
    project: Project,
    private val client: CiClient,
    private val run: CiRun,
    private var job: CiJob,
    /** The index of the step to show once the log is loaded. */
    private var step: Int?,
) : SimpleToolWindowPanel(false, true), Disposable {
    private val scope = project.ciScope()
    private val editor = EditorFactory.getInstance().run {
        createViewer(createDocument(""), project, EditorKind.CONSOLE) as EditorEx
    }
    private var loading: Job? = null
    private var stepLines = emptyList<Int?>()

    init {
        UndoUtil.disableUndoFor(editor.document)
        editor.settings.apply {
            isLineNumbersShown = true
            isFoldingOutlineShown = true
            isLineMarkerAreaShown = false
            isRightMarginShown = false
            isCaretRowShown = true
            additionalLinesCount = 0
        }
        editor.setBorder(JBUI.Borders.empty())
        val wrap = object : ToggleUseSoftWrapsToolbarAction(SoftWrapAppliancePlaces.CONSOLE) {
            override fun getEditor(e: AnActionEvent): Editor = editor
        }
        val group = DefaultActionGroup(
            action("Refresh", AllIcons.Actions.Refresh, { true }, ::load),
            wrap,
            ScrollToTheEndToolbarAction(editor),
            action("Open in Browser", AllIcons.General.Web, { true }) { BrowserUtil.browse(job.url) },
        )
        toolbar = ActionManager.getInstance().createActionToolbar(PLACE, group, false).also { it.targetComponent = this }.component
        load()
    }

    /** Follows a running job until it finishes. */
    private fun load() {
        loading?.cancel()
        if (editor.document.textLength == 0) message("Loading the log…")
        loading = scope.launch {
            while (true) {
                try {
                    val raw = client.log(job)
                    val log = withContext(Dispatchers.Default) { render(parseLog(raw), job.steps) }
                    if (log.text.isBlank()) message("The log is empty") else show(log)
                } catch (e: CiException) {
                    message(e.message.orEmpty())
                }
                if (!job.status.active) return@launch
                delay(5_000)
                // The state is read before the log, so the last round gets the whole log.
                try {
                    job = client.jobs(run).find { it.id == job.id } ?: return@launch
                } catch (e: CiException) {
                    message(e.message.orEmpty())
                }
            }
        }
    }

    private fun message(text: String) = setContent(JBPanelWithEmptyText().withEmptyText(text))

    private fun show(log: RenderedLog) {
        setContent(editor.component)
        stepLines = log.stepLines
        val document = editor.document
        if (document.textLength == log.text.length) return
        val first = document.textLength == 0
        val atEnd = editor.scrollingModel.visibleArea.let { it.y + it.height >= editor.contentComponent.height }
        runWriteAction { document.setText(log.text) }
        editor.markupModel.removeAllHighlighters()
        log.spans.forEach {
            editor.markupModel.addRangeHighlighter(it.start, it.end, HighlighterLayer.SYNTAX, it.type.attributes, HighlighterTargetArea.EXACT_RANGE)
        }
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.clearFoldRegions()
            log.folds.forEach { fold ->
                editor.foldingModel.addFoldRegion(fold.start, fold.end, fold.title)?.isExpanded = !fold.collapsed
            }
        }
        if (step?.let(::showStep) == true) return
        val line = when {
            log.errorLine != null && first -> log.errorLine
            job.status.active && (first || atEnd) -> document.lineCount - 1
            else -> return
        }
        moveTo(line) { editor.scrollingModel.scrollToCaret(ScrollType.CENTER) }
    }

    /** Puts the start of the step at the top; false when the log is not loaded yet or the step printed nothing. */
    fun showStep(index: Int): Boolean {
        val line = stepLines.getOrNull(index)
        step = index.takeIf { line == null }
        if (line != null) moveTo(line) { editor.scrollingModel.scrollVertically(editor.visualPositionToXY(editor.caretModel.visualPosition).y) }
        return line != null
    }

    private fun moveTo(line: Int, scroll: () -> Unit) {
        editor.caretModel.moveToLogicalPosition(LogicalPosition(line, 0))
        // The size of the editor is only known after the tab was laid out.
        editor.component.revalidate()
        SwingUtilities.invokeLater { if (!editor.isDisposed) scroll() }
    }

    override fun dispose() {
        scope.cancel()
        EditorFactory.getInstance().releaseEditor(editor)
    }
}

private fun render(lines: List<LogLine>, steps: List<CiStep>): RenderedLog {
    val text = StringBuilder()
    val spans = mutableListOf<Span>()
    val folds = mutableListOf<Fold>()
    val open = ArrayDeque<Pair<Int, LogLine>>()
    val decoder = AnsiEscapeDecoder()
    var line = 0
    var errorLine: Int? = null
    for (item in lines) {
        if (item.kind == LogKind.GROUP_END) {
            val (start, group) = open.removeLastOrNull() ?: continue
            val end = text.length - 1
            // An empty group and one line cannot be folded.
            if (text.indexOf("\n", start) in 0..<end) folds += Fold(start, end, text.substring(start, text.indexOf("\n", start)) + " …", group.collapsed)
            continue
        }
        if (item.kind == LogKind.GROUP) open.addLast(text.length to item)
        val start = text.length
        decoder.escapeText(item.text, ProcessOutputTypes.STDOUT) { chunk, key ->
            val from = text.length
            text.append(chunk)
            val type = ConsoleViewContentType.getConsoleViewType(key)
            if (type != ConsoleViewContentType.NORMAL_OUTPUT) spans += Span(from, text.length, type)
        }
        val type = when (item.kind) {
            LogKind.ERROR -> ConsoleViewContentType.ERROR_OUTPUT
            LogKind.WARNING -> ConsoleViewContentType.LOG_WARNING_OUTPUT
            LogKind.COMMAND -> ConsoleViewContentType.USER_INPUT
            LogKind.GROUP -> ConsoleViewContentType.SYSTEM_OUTPUT
            else -> null
        }
        if (type != null && text.length > start) spans += Span(start, text.length, type)
        if (item.kind == LogKind.ERROR && errorLine == null) errorLine = line
        text.append('\n')
        line++
    }
    // The ends of groups are not shown, so they do not count.
    val shown = lines.runningFold(0) { count, item -> if (item.kind == LogKind.GROUP_END) count else count + 1 }
    return RenderedLog(text.toString(), spans, folds, errorLine, stepStarts(lines, steps).map { it?.let(shown::get) })
}
