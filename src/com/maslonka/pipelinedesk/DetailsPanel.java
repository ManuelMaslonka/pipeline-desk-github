package com.maslonka.pipelinedesk;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.JBColor;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** The selected run: what it is, and its jobs and steps as bars on a common time axis. */
final class DetailsPanel extends BorderLayoutPanel {
    private final JBLabel title = new JBLabel();
    private final JBLabel duration = fact(AllIcons.Actions.StopWatch);
    private final JBLabel workflow = fact(AllIcons.FileTypes.Yaml);
    private final JBLabel branch = fact(AllIcons.Vcs.Branch);
    private final JBLabel trigger = fact(AllIcons.General.User);
    private final JBLabel started = fact(AllIcons.Vcs.History);
    private final BarRenderer bar = new BarRenderer();
    final RunTable timeline = new RunTable("Job", 1, this::update,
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
        RunTable.column("Duration", null, it -> Ui.duration(it.duration(Instant.now()))));

    private CiRun run;
    private Row.Jobs jobs;
    /** All jobs fit between these two. */
    private Instant start = Instant.EPOCH;
    private Instant end = Instant.EPOCH;

    DetailsPanel() {
        title.setFont(JBUI.Fonts.label().asBold());
        JPanel facts = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        for (JBLabel fact : List.of(duration, workflow, branch, trigger, started)) facts.add(fact);
        BorderLayoutPanel header = new BorderLayoutPanel(0, JBUI.scale(6)).addToTop(title).addToCenter(facts);
        header.setBorder(JBUI.Borders.compound(JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(8, 12)));
        timeline.getAccessibleContext().setAccessibleName("Jobs of the selected run");
        timeline.widths(240, 360, 90);
        TableColumn time = timeline.getColumnModel().getColumn(2);
        time.setMinWidth(JBUI.scale(70));
        time.setMaxWidth(JBUI.scale(130));
        addToTop(header).addToCenter(ScrollPaneFactory.createScrollPane(timeline, true));
        // A long title must not take the space of the history.
        setMinimumSize(JBUI.size(200, 0));
        show(null, null);
    }

    private static JBLabel fact(Icon icon) {
        JBLabel label = new JBLabel(icon);
        label.setForeground(UIUtil.getContextHelpForeground());
        label.setBorder(JBUI.Borders.emptyRight(16));
        return label;
    }

    private static void set(JBLabel fact, String text) {
        fact.setText(text);
        fact.setVisible(!text.isEmpty());
    }

    /** Both may be null: no run is selected, or its jobs are not loaded yet. */
    void show(CiRun run, Row.Jobs jobs) {
        this.run = run;
        this.jobs = jobs;
        boolean loaded = jobs != null && jobs.jobs() != null;
        title.setIcon(run == null ? null : run.status().icon());
        title.setText(run == null ? " " : StringUtil.escapeXmlEntities(run.title()) + "  #" + run.number());
        title.setToolTipText(run == null ? null : Ui.html(run.status().text + ": " + run.title()));
        Duration time = loaded ? CiJob.duration(jobs.jobs()) : null;
        set(duration, run == null ? "" : time == null ? run.status().text : run.status().text + " in " + Ui.duration(time));
        set(workflow, run == null ? "" : run.workflow());
        set(branch, run == null ? "" : run.branch());
        set(trigger, run == null ? "" : run.trigger());
        set(started, run == null ? "" : DateFormatUtil.formatPrettyDateTime(run.started().toEpochMilli()));
        if (loaded) timeline.openNews(run, jobs.jobs());
        update();
    }

    private void update() {
        Instant now = Instant.now();
        List<Row> rows = run == null ? List.of() : Row.below(run, jobs, timeline.open);
        // shortcut: jobs a retry on GitLab took over keep their old times and stretch the axis; cut the gap out when it bothers.
        start = rows.stream().map(Row::started).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(now);
        end = rows.stream().map(it -> it.finished(now)).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(now);
        timeline.getEmptyText().setText("Select a run to see its jobs");
        timeline.show(rows);
    }

    private final class BarRenderer extends JComponent implements TableCellRenderer {
        private Row row;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int index, int column) {
            setBackground(selected ? UIUtil.getTableSelectionBackground(table.hasFocus()) : table.getBackground());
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
            g.setColor(JBColor.border());
            for (int quarter = 0; quarter < 4; quarter++) g.fillRect(width * quarter / 4, 0, 1, height);
            Instant from = row.started();
            if (from == null) return;
            double scale = (double) width / Math.max(1, Duration.between(start, end).toMillis());
            // Something that took no time still has to be visible.
            int size = Math.clamp((long) (row.duration(Instant.now()).toMillis() * scale), JBUI.scale(3), Math.max(JBUI.scale(3), width));
            int left = Math.clamp((long) (Duration.between(start, from).toMillis() * scale), 0, Math.max(0, width - size));
            int thickness = Math.min(JBUI.scale(row.step() < 0 ? 10 : 6), height);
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
