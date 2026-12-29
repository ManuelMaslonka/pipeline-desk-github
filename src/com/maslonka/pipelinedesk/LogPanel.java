package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.command.undo.UndoUtil;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.editor.EditorSettings;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.actions.ScrollToTheEndToolbarAction;
import com.intellij.openapi.editor.actions.ToggleUseSoftWrapsToolbarAction;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapAppliancePlaces;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBPanelWithEmptyText;
import com.intellij.util.DocumentUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.Rectangle;
import java.time.Instant;
import java.util.List;

/** The log of one job next to its steps. It is an editor rather than a console, because a console drops the start of a long log. */
final class LogPanel extends SimpleToolWindowPanel implements Disposable {
    private final CiClient client;
    private final CiRun run;
    private final Loader loader;
    private final EditorEx editor;
    private final CollectionListModel<CiStep> stepModel = new CollectionListModel<>();
    private final JBList<CiStep> steps = new JBList<>(stepModel);
    /** The steps next to the log. */
    private final OnePixelSplitter divided = new OnePixelSplitter(false, "PipelineDesk.steps", 0.25f);
    private CiJob job;
    /** The step to show once the log is loaded, -1 for none. */
    private int step;
    private int[] stepLines = {};
    private List<Integer> errors = List.of();
    private boolean updating;

    LogPanel(Project project, CiClient client, CiRun run, CiJob job, int step) {
        super(false, true);
        this.client = client;
        this.run = run;
        this.job = job;
        this.step = step;
        loader = new Loader(project);
        EditorFactory factory = EditorFactory.getInstance();
        editor = (EditorEx) factory.createViewer(factory.createDocument(""), project, EditorKind.CONSOLE);
        UndoUtil.disableUndoFor(editor.getDocument());
        EditorSettings settings = editor.getSettings();
        settings.setLineNumbersShown(true);
        settings.setFoldingOutlineShown(true);
        settings.setLineMarkerAreaShown(false);
        settings.setRightMarginShown(false);
        settings.setCaretRowShown(true);
        settings.setAdditionalLinesCount(0);
        editor.setBorder(JBUI.Borders.empty());
        setToolbar(Ui.toolbar(this, false, new DefaultActionGroup(
            Ui.action("Refresh", AllIcons.Actions.Refresh, () -> true, this::load),
            Ui.action("Previous Error", AllIcons.Actions.PreviousOccurence, () -> !errors.isEmpty(), () -> showError(false)),
            Ui.action("Next Error", AllIcons.Actions.NextOccurence, () -> !errors.isEmpty(), () -> showError(true)),
            new ToggleUseSoftWrapsToolbarAction(SoftWrapAppliancePlaces.CONSOLE) {
                @Override
                protected Editor getEditor(@NotNull AnActionEvent e) {
                    return editor;
                }
            },
            new ScrollToTheEndToolbarAction(editor),
            Ui.action("Open in Browser", AllIcons.General.Web, () -> true, () -> BrowserUtil.browse(this.job.url())))));
        steps.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        steps.getAccessibleContext().setAccessibleName("Steps");
        steps.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        steps.setCellRenderer(new StepRenderer());
        steps.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updating && steps.getSelectedIndex() >= 0) showStep(steps.getSelectedIndex());
        });
        divided.setFirstComponent(ScrollPaneFactory.createScrollPane(steps, true));
        showSteps();
        load();
    }

    /** Follows a running job until it finishes. */
    private void load() {
        if (editor.getDocument().getTextLength() == 0) message("Loading the log…");
        CiJob job = this.job;
        loader.load(() -> LogRenderer.render(JobLog.parse(client.log(job)), job.steps()), log -> {
            if (log.text().isBlank()) message("The log is empty");
            else show(log);
            follow();
        }, e -> {
            message(e.getMessage());
            follow();
        });
    }

    private void follow() {
        if (job.status().active()) loader.after(5_000, this::refresh);
    }

    /** The state is read before the log, so the last round gets the whole log. */
    private void refresh() {
        loader.load(() -> client.jobs(run), found -> {
            CiJob fresh = found.stream().filter(it -> it.id() == job.id()).findFirst().orElse(null);
            if (fresh == null) return;
            job = fresh;
            showSteps();
            load();
        }, e -> {
            message(e.getMessage());
            follow();
        });
    }

    private void showSteps() {
        int selected = steps.getSelectedIndex();
        updating = true;
        stepModel.replaceAll(job.steps());
        if (selected < stepModel.getSize()) steps.setSelectedIndex(selected);
        updating = false;
    }

    private void message(String text) {
        showContent(new JBPanelWithEmptyText().withEmptyText(text));
    }

    private void showContent(JComponent content) {
        // GitLab does not tell the steps.
        if (stepModel.isEmpty()) {
            setContent(content);
        } else {
            divided.setSecondComponent(content);
            if (getContent() != divided) setContent(divided);
        }
    }

    private void show(LogRenderer.Rendered log) {
        showContent(editor.getComponent());
        stepLines = log.steps();
        errors = log.errors();
        Document document = editor.getDocument();
        if (document.getTextLength() != log.text().length()) {
            boolean first = document.getTextLength() == 0;
            Rectangle visible = editor.getScrollingModel().getVisibleArea();
            boolean atEnd = visible.y + visible.height >= editor.getContentComponent().getHeight();
            DocumentUtil.writeInRunUndoTransparentAction(() -> document.setText(log.text()));
            editor.getMarkupModel().removeAllHighlighters();
            for (LogRenderer.Span span : log.spans()) {
                editor.getMarkupModel().addRangeHighlighter(
                    span.start(), span.end(), HighlighterLayer.SYNTAX, span.type().getAttributes(), HighlighterTargetArea.EXACT_RANGE);
            }
            editor.getFoldingModel().runBatchFoldingOperation(() -> {
                editor.getFoldingModel().clearFoldRegions();
                for (LogRenderer.Fold fold : log.folds()) {
                    FoldRegion region = editor.getFoldingModel().addFoldRegion(fold.start(), fold.end(), fold.title());
                    if (region != null) region.setExpanded(!fold.collapsed());
                }
            });
            if (step < 0) {
                if (first && !errors.isEmpty()) center(errors.getFirst());
                else if (job.status().active() && (first || atEnd)) center(document.getLineCount() - 1);
            }
        }
        if (step >= 0) showStep(step);
    }

    /** Puts the start of the step at the top, or waits for the log when it is not there yet. Nothing happens for -1. */
    void showStep(int index) {
        if (index < 0) return;
        if (index != steps.getSelectedIndex() && index < stepModel.getSize()) {
            updating = true;
            steps.setSelectedIndex(index);
            updating = false;
        }
        boolean printed = index < stepLines.length && stepLines[index] >= 0;
        step = printed ? -1 : index;
        if (printed) {
            moveTo(stepLines[index], () -> editor.getScrollingModel().scrollVertically(
                editor.visualPositionToXY(editor.getCaretModel().getVisualPosition()).y));
        }
    }

    private void showError(boolean next) {
        int line = editor.getCaretModel().getLogicalPosition().line;
        List<Integer> ahead = errors.stream().filter(it -> next ? it > line : it < line).toList();
        if (next) center(ahead.isEmpty() ? errors.getFirst() : ahead.getFirst());
        else center(ahead.isEmpty() ? errors.getLast() : ahead.getLast());
    }

    private void center(int line) {
        moveTo(line, () -> editor.getScrollingModel().scrollToCaret(ScrollType.CENTER));
    }

    private void moveTo(int line, Runnable scroll) {
        editor.getCaretModel().moveToLogicalPosition(new LogicalPosition(line, 0));
        // The size of the editor is only known after the tab was laid out.
        editor.getComponent().revalidate();
        SwingUtilities.invokeLater(() -> {
            if (!editor.isDisposed()) scroll.run();
        });
    }

    @Override
    public void dispose() {
        loader.cancel();
        EditorFactory.getInstance().releaseEditor(editor);
    }

    private final class StepRenderer extends ColoredListCellRenderer<CiStep> {
        @Override
        protected void customizeCellRenderer(@NotNull JList<? extends CiStep> list, CiStep value, int index, boolean selected, boolean hasFocus) {
            Row row = new Row(run, job, index, null);
            setIcon(value.status().icon());
            append(value.name(), value.status() == CiStatus.SKIPPED ? SimpleTextAttributes.GRAYED_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
            append("  " + Ui.duration(row.duration(Instant.now())), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
            setToolTipText(Ui.html(value.status().text + ": " + value.name()));
        }
    }
}
