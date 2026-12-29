package com.maslonka.pipelinedesk;

import org.junit.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class JobLogTest {
    private static LogLine line(String text, LogLine.Kind kind) {
        return new LogLine(text, kind, false, null);
    }

    private static LogLine line(String text) {
        return line(text, LogLine.Kind.TEXT);
    }

    private static List<LogLine> withoutTimes(String raw) {
        return JobLog.parse(raw).stream().map(it -> new LogLine(it.text(), it.kind(), it.collapsed(), null)).toList();
    }

    @Test
    public void cleansAGitHubLog() {
        String time = "2026-12-25T13:27:33.8936513Z ";
        String raw = "\uFEFF" + time + "##[group]Run tests\n" + time + "[command]/usr/bin/git version\n" + time + "\u001b[32mok\u001b[0m\n"
            + time + "##[endgroup]\n" + time + "##[warning]Old action\n" + time + "##[error]Process failed\n" + time + "[main] INFO started\n\n" + time + " done\n";

        assertEquals(List.of(
            new LogLine("Run tests", LogLine.Kind.GROUP, true, null),
            line("/usr/bin/git version", LogLine.Kind.COMMAND),
            line("\u001b[32mok\u001b[0m"),
            line("", LogLine.Kind.GROUP_END),
            line("Old action", LogLine.Kind.WARNING),
            line("Process failed", LogLine.Kind.ERROR),
            line("[main] INFO started"),
            line(""),
            line(" done")
        ), withoutTimes(raw));
    }

    @Test
    public void cleansAGitLabLog() {
        String raw = "\u001b[0KRunning with gitlab-runner\u001b[0;m\n"
            + "section_start:1560896352:prepare_script[collapsed=true]\r\u001b[0K\u001b[36mPreparing\u001b[0;m\n"
            + "10%\r50%\r100%\r\n"
            + "section_end:1560896353:prepare_script\r\u001b[0Ksection_start:1560896353:build\r\u001b[0K\n"
            + "2026-12-25T10:20:39.739000Z 00O make\n"
            + "section_end:1560896354:build\r\u001b[0K\n";

        assertEquals(List.of(
            line("Running with gitlab-runner\u001b[0;m"),
            line("\u001b[36mPreparing\u001b[0;m", LogLine.Kind.GROUP),
            line("100%"),
            line("", LogLine.Kind.GROUP_END),
            line("build", LogLine.Kind.GROUP),
            line("make"),
            line("", LogLine.Kind.GROUP_END)
        ), withoutTimes(raw));
    }

    private static CiStep step(String name, int from, int to, CiStatus status) {
        return new CiStep(name, status, Instant.parse("2026-12-25T13:27:" + from + "Z"), Instant.parse("2026-12-25T13:27:" + to + "Z"));
    }

    private static CiStep step(String name, int from, int to) {
        return step(name, from, to, CiStatus.SUCCESS);
    }

    private static final String STEPS = """
        2026-12-25T13:27:33.1Z Current runner version
        2026-12-25T13:27:37.1Z ##[group]Run actions/checkout@v4
        2026-12-25T13:27:37.2Z ##[endgroup]
        2026-12-25T13:27:39.1Z last line of the checkout
        2026-12-25T13:27:39.2Z ##[group]Run docker/login-action@v3
        2026-12-25T13:27:39.3Z ##[group]Run docker/setup-buildx-action@v3
        a line without a time
        2026-12-25T13:27:41.1Z ##[group]Run ./comment.sh
        2026-12-25T13:27:42.1Z Post job cleanup.
        2026-12-25T13:27:42.2Z Post job cleanup.
        2026-12-25T13:27:42.3Z Cleaning up orphan processes
        """;

    @Test
    public void findsTheStepsOfAGitHubLog() {
        List<CiStep> steps = List.of(
            step("Set up job", 33, 37),
            step("Checkout", 37, 39),
            step("Login", 39, 39),
            step("Buildx", 39, 41),
            step("Not needed", 41, 41, CiStatus.SKIPPED),
            step("Post a comment", 41, 42),
            step("Post Buildx", 42, 42),
            step("Post Checkout", 42, 42),
            step("Complete job", 42, 42),
            new CiStep("Waiting", CiStatus.QUEUED, null, null));

        assertArrayEquals(new int[]{0, 1, 4, 5, -1, 7, 8, 9, 10, -1}, JobLog.stepStarts(JobLog.parse(STEPS), steps));
    }

    @Test
    public void rendersFoldsErrorsAndTheLinesOfTheSteps() {
        LogRenderer.Rendered log = LogRenderer.render(JobLog.parse("""
            2026-12-25T13:27:33.1Z ##[group]Run make
            2026-12-25T13:27:33.2Z make all
            2026-12-25T13:27:33.3Z ##[endgroup]
            2026-12-25T13:27:34.1Z ##[error]Process failed
            2026-12-25T13:27:35.1Z ##[group]Run ./report.sh
            2026-12-25T13:27:35.2Z ##[endgroup]
            """), List.of(step("Build", 33, 34), step("Report", 35, 35)));

        assertEquals("Run make\nmake all\nProcess failed\nRun ./report.sh\n", log.text());
        assertEquals(List.of(new LogRenderer.Fold(0, 17, "Run make …", true)), log.folds());
        assertEquals(List.of(2), log.errors());
        assertArrayEquals("the hidden end of a group does not count", new int[]{0, 3}, log.steps());
    }
}
