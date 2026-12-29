package com.maslonka.pipelinedesk;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A line of the history or of the timeline: a run, a job of it when there is a {@code job}, or a step of that job when
 * {@code step} is not negative. A {@code note} stands below a run instead of its jobs. Unused parts are null.
 */
record Row(CiRun run, CiJob job, int step, String note) {
    /** The jobs of a run, or null and what went wrong. {@code run} is the state they belong to. */
    record Jobs(CiRun run, List<CiJob> jobs, String error) {
        boolean active() {
            return run.status().active() || jobs != null && jobs.stream().anyMatch(it -> it.status().active());
        }
    }

    static Row of(CiRun run) {
        return new Row(run, null, -1, null);
    }

    /** What an opened run shows, {@code open} has the ids of the opened rows. {@code known} is null until the jobs are loaded. */
    static List<Row> below(CiRun run, Jobs known, Set<String> open) {
        if (known == null) return List.of(note(run, "Loading jobs…"));
        if (known.error() != null) return List.of(note(run, known.error()));
        if (known.jobs().isEmpty()) return List.of(note(run, "No jobs yet"));
        List<Row> rows = new ArrayList<>();
        for (CiJob job : known.jobs()) {
            Row row = new Row(run, job, -1, null);
            rows.add(row);
            if (open.contains(row.id())) for (int i = 0; i < job.steps().size(); i++) rows.add(new Row(run, job, i, null));
        }
        return rows;
    }

    private static Row note(CiRun run, String text) {
        return new Row(run, null, -1, text);
    }

    /** Starts with the id of the row it belongs to and a slash. */
    String id() {
        return run.id() + (note != null ? "/note" : job == null ? "" : "/" + job.id() + (step < 0 ? "" : "/" + step));
    }

    /** 0 for a run, 1 for a job and 2 for a step. */
    int level() {
        return step >= 0 ? 2 : job != null || note != null ? 1 : 0;
    }

    boolean opens() {
        return note == null && step < 0 && (job == null || !job.steps().isEmpty());
    }

    String title() {
        return note != null ? note : step >= 0 ? job.steps().get(step).name() : job != null ? job.name() : run.title();
    }

    /** Null for a note. */
    CiStatus status() {
        return note != null ? null : step >= 0 ? job.steps().get(step).status() : job != null ? job.status() : run.status();
    }

    /** Null when it did not start. */
    Instant started() {
        if (note != null || job != null && (status() == CiStatus.QUEUED || status() == CiStatus.SKIPPED)) return null;
        return step >= 0 ? job.steps().get(step).started() : job != null ? job.started() : run.started();
    }

    /** Only of a job or a step; something that runs lasts until {@code now}. Null when it did not start. */
    Instant finished(Instant now) {
        Instant started = started();
        if (job == null || started == null) return null;
        Instant finished = step >= 0 ? job.steps().get(step).finished() : job.finished();
        Instant end = status() == CiStatus.RUNNING || finished == null ? now : finished;
        return end.isBefore(started) ? started : end;
    }

    /** Null when it did not start. */
    Duration duration(Instant now) {
        Instant finished = finished(now);
        return finished == null ? null : Duration.between(started(), finished);
    }
}
