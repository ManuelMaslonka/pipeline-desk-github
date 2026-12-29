package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPanelWithEmptyText;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** The selected run: what it is, its jobs and steps on a common time axis, its jobs as a graph, a log and the artifacts. */
final class DetailsPanel extends BorderLayoutPanel implements Disposable {
    static final int GRAPH = 1;
    static final int LOGS = 2;
    static final int ARTIFACTS = 3;

    private final Project project;
    private final JBLabel status = Headline.fact(null);
    private final JBLabel branch = Headline.fact(AllIcons.Vcs.Branch);
    private final JBLabel started = Headline.fact(AllIcons.Vcs.History);
    private final JBLabel trigger = Headline.fact(null);
    private final JBLabel title = Headline.fact(null);
    private final Headline headline = new Headline(() -> BrowserUtil.browse(this.run.url()), status, branch, started, trigger, title);
    private final Cards cards = new Cards("Duration", "Stages", "Result");
    private final BarRenderer bar = new BarRenderer();
    final RunTable timeline = new RunTable("Stage", this::update,
        new ColumnInfo<>("Timeline") {
            @Override
            public String valueOf(Row row) {
                return "";
            }

            @Override
            public TableCellRenderer getRenderer(Row row) {
                bar.row = row;
                return bar;
            }
        },
        RunTable.column("Time", true, true, it -> Ui.duration(it.duration(Instant.now()))));
    final LogTail tail;
    final PipelineGraph graph;
    final ArtifactsPanel artifacts;
    private final BorderLayoutPanel logs = new BorderLayoutPanel();
    final FlatTabs tabs = new FlatTabs();

    private final Loader tailLoader;
    /** The job whose end is shown or being loaded. */
    private CiJob tailOf;
    private LogPanel log;
    private long logOf;
    private CiClient client;
    private CiRun run;
    private Row.Jobs jobs;
    /** All jobs fit between these two. */
    private Instant start = Instant.EPOCH;
    private Instant end = Instant.EPOCH;

    /** {@code openJob} gets the id of the row of a job. */
    DetailsPanel(Project project, Consumer<String> openJob) {
        this.project = project;
        tailLoader = new Loader(project);
        graph = new PipelineGraph(openJob);
        artifacts = new ArtifactsPanel(project);
        tail = new LogTail(() -> {
            if (tailOf != null) openJob.accept(new Row(run, tailOf, -1, null).id());
        });
        timeline.getAccessibleContext().setAccessibleName("Jobs of the selected run");
        timeline.widths(210, 400, 80);
        FlatHeader.install(timeline, 4, true);
        timeline.getColumnModel().getColumn(1).setHeaderRenderer(new AxisHeader());
        TableColumn time = timeline.getColumnModel().getColumn(2);
        time.setMinWidth(JBUI.scale(70));
        time.setMaxWidth(JBUI.scale(90));
        tabs.addTab("Timeline", new TimelinePane(timeline, tail));
        tabs.addTab("Stages", ScrollPaneFactory.createScrollPane(graph, true));
        tabs.addTab("Logs", logs);
        tabs.addTab("Artifacts", artifacts);
        tabs.addChangeListener(_ -> showTab(true));
        addToTop(new BorderLayoutPanel().addToTop(headline).addToCenter(cards)).addToCenter(tabs);
        // A long title must not take the space of the history.
        setMinimumSize(JBUI.size(200, 0));
        show(null, null, null);
    }

    /** What is only nice to have leaves a low tool window to the timeline. */
    @Override
    public void doLayout() {
        cards.setVisible(getHeight() >= JBUI.scale(260));
        super.doLayout();
    }

    /** All may be null: no run is selected, or its jobs are not loaded yet. */
    void show(CiClient client, CiRun run, Row.Jobs jobs) {
        boolean same = run != null && this.run != null && run.id() == this.run.id() && client == this.client;
        this.client = client;
        this.run = run;
        this.jobs = jobs;
        List<CiJob> loaded = jobs == null ? null : jobs.jobs();
        String time = run == null ? "" : Ui.duration(run.duration(loaded, Instant.now()));
        if (run == null) headline.show(null, "", "", null);
        else headline.show(run.status().icon(), run.workflow(), "#" + run.number(), Ui.html(run.title()));
        Headline.set(status, run == null ? "" : run.status().text);
        if (run != null) status.setForeground(run.status().color());
        Headline.set(branch, run == null ? "" : run.branch());
        Headline.set(started, run == null ? "" : Ui.when(run.started().toEpochMilli()));
        started.setToolTipText(run == null ? null : DateFormatUtil.formatDateTime(run.started().toEpochMilli()));
        Headline.set(trigger, run == null ? "" : run.trigger());
        Headline.set(title, run == null ? "" : run.title());
        cards.show(0, time, null);
        cards.show(1, loaded == null ? "" : loaded.stream().filter(it -> !it.status().active()).count() + " / " + loaded.size(), null);
        cards.show(2, run == null ? "" : run.status().text, run == null ? null : run.status().color());
        update();
        // The log of another run would go on loading.
        if (!same) closeLog();
        showTab(!same);
    }

    private void update() {
        Instant now = Instant.now();
        List<Row> rows = run == null ? List.of() : Row.below(run, jobs, timeline.open);
        // shortcut: jobs a retry on GitLab took over keep their old times and stretch the axis; cut the gap out when it bothers.
        start = rows.stream().map(Row::started).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(now);
        end = rows.stream().map(it -> it.finished(now)).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(now);
        timeline.getEmptyText().setText("Select a run to see its jobs");
        timeline.show(rows);
        showGraph(now);
    }

    private void showGraph(Instant now) {
        List<CiJob> found = jobs == null || jobs.jobs() == null ? List.of() : jobs.jobs();
        // One without the others would look as if it waited for nothing.
        if (found.stream().anyMatch(it -> it.after() == null)) {
            graph.show(List.of(), "The order of these jobs is not known, see the timeline");
            return;
        }
        graph.show(found.stream().map(job -> {
            Row row = new Row(run, job, -1, null);
            return new PipelineGraph.Node(row.id(), job.name(), job.status(), Ui.duration(row.duration(now)),
                job.after().stream().map(it -> run.id() + "/" + it).collect(Collectors.toSet()));
        }).toList(), run == null ? "Select a run to see its jobs" : jobs == null ? "Loading jobs…" : jobs.error() != null ? jobs.error() : "No jobs yet");
    }

    /** Loads what only the open tab needs. {@code changed} says that the tab or the run is another one. */
    private void showTab(boolean changed) {
        int tab = tabs.getSelectedIndex();
        if (tab == 0) showTail();
        else if (tab == LOGS) showLog(changed);
        else if (tab == ARTIFACTS) artifacts.show(client, run);
    }

    /** The job that says most about the run: one that failed, or else the last one that has finished. Null when there is none. */
    private CiJob telling() {
        if (jobs == null || jobs.jobs() == null) return null;
        return jobs.jobs().stream().filter(it -> it.status() == CiStatus.FAILED).findFirst().orElseGet(() -> jobs.jobs().stream()
            .filter(it -> it.finished() != null && it.status() != CiStatus.SKIPPED).max(Comparator.comparing(CiJob::finished)).orElse(null));
    }

    private void showTail() {
        CiJob job = telling();
        if (job != null && tailOf != null && job.id() == tailOf.id()) return;
        tailOf = job;
        CiClient client = this.client;
        if (job == null || client == null) {
            tailLoader.cancel();
            tail.show("", run == null ? "" : jobs != null && jobs.error() != null ? jobs.error() : "No job has finished yet");
            return;
        }
        tail.show(job.name(), "Loading…");
        tailLoader.cancel();
        // Somebody who walks through the history does not need the log of every run.
        tailLoader.after(400, () -> tailLoader.load(() -> {
            LogRenderer.Rendered log = LogRenderer.render(JobLog.parse(client.log(job)), List.of());
            return LogTail.last(log.text(), log.errors().isEmpty() ? log.text().length() : endOfLine(log.text(), log.errors().getLast()));
        }, text -> tail.show(job.name(), text), e -> tail.show(job.name(), e.getMessage())));
    }

    /** What comes after the last error is only the cleaning up. */
    private static int endOfLine(String text, int line) {
        int end = -1;
        for (int i = 0; i <= line; i++) end = text.indexOf('\n', end + 1);
        return end;
    }

    /** The log of the job selected in the timeline, or of the one that says most. It stays when only the state of the run changed. */
    private void showLog(boolean choose) {
        if (!choose && log != null) return;
        Row row = timeline.getSelectedObject();
        CiJob job = row != null && row.job() != null ? row.job() : telling();
        if (job == null && jobs != null && jobs.jobs() != null && !jobs.jobs().isEmpty()) job = jobs.jobs().getFirst();
        if (log != null && job != null && logOf == job.id()) {
            if (row != null) log.showStep(row.step());
            return;
        }
        closeLog();
        if (job == null || client == null) {
            logs.addToCenter(new JBPanelWithEmptyText().withEmptyText(run == null ? "Select a run to see its logs" : "No jobs yet"));
        } else {
            logOf = job.id();
            log = new LogPanel(project, client, run, job, row == null ? -1 : row.step());
            logs.addToCenter(log);
        }
        logs.revalidate();
        logs.repaint();
    }

    private void closeLog() {
        logs.removeAll();
        if (log != null) Disposer.dispose(log);
        log = null;
    }

    @Override
    public void dispose() {
        tailLoader.cancel();
        artifacts.cancel();
        closeLog();
    }

    private final class BarRenderer extends JComponent implements TableCellRenderer {
        private Row row;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int index, int column) {
            setBackground(selected ? Look.SELECTED : table.getBackground());
            Instant from = row.started();
            setToolTipText(from == null ? null : row.status().text + ", started at " + DateFormatUtil.formatTimeWithSeconds(from.toEpochMilli())
                + ", " + StringUtil.escapeXmlEntities(Ui.duration(row.duration(Instant.now()))));
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            int width = getWidth();
            int height = getHeight();
            g.setColor(getBackground());
            g.fillRect(0, 0, width, height);
            g.setColor(Look.LINE);
            for (int quarter = 0; quarter < 4; quarter++) g.fillRect(width * quarter / 4, 0, 1, height);
            Instant from = row.started();
            if (from == null) return;
            double scale = (double) width / Math.max(1, Duration.between(start, end).toMillis());
            // Something that took no time still has to be visible.
            int size = Math.clamp((long) (row.duration(Instant.now()).toMillis() * scale), JBUI.scale(3), Math.max(JBUI.scale(3), width));
            int left = Math.clamp((long) (Duration.between(start, from).toMillis() * scale), 0, Math.max(0, width - size));
            int thickness = Math.min(JBUI.scale(row.step() < 0 ? 8 : 5), height);
            Graphics2D paint = (Graphics2D) g.create();
            try {
                GraphicsUtil.setupAAPainting(paint);
                paint.setColor(row.status().color());
                paint.fillRoundRect(left, (height - thickness) / 2, size, thickness, JBUI.scale(4), JBUI.scale(4));
            } finally {
                paint.dispose();
            }
        }
    }
}
