package com.maslonka.pipelinedesk;

import org.junit.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class CiModelTest {
    private static final Instant START = Instant.parse("2026-01-01T10:00:00Z");

    private static CiRun run(long id) {
        return new CiRun(id, id, "run", "1", "CI", "main", "push", CiStatus.SUCCESS, Instant.EPOCH, "", true, "", "", null);
    }

    private static CiJob job(Instant start, Instant end, CiStatus status, CiStep... steps) {
        return new CiJob(1, "job", status, "", start, end, List.of(steps), Set.of());
    }

    private static CiInput input(String name, InputType type, String defaultValue, boolean required, boolean variable) {
        return new CiInput(name, type, "", defaultValue, required, List.of(), variable);
    }

    /** From the newest to the oldest. */
    private static List<CiRun> runs(long newest, long oldest) {
        return LongStream.rangeClosed(oldest, newest).map(it -> newest + oldest - it).mapToObj(CiModelTest::run).toList();
    }

    @Test
    public void aRefreshKeepsOlderHistoryAndDropsRunsThatStoppedMatching() {
        List<CiRun> loaded = runs(80, 1);
        List<CiRun> firstPage = Stream.concat(runs(81, 32).stream().filter(it -> it.id() != 40), Stream.of(run(31))).toList();

        assertEquals(runs(81, 1).stream().filter(it -> it.id() != 40).toList(), CiRun.refresh(loaded, firstPage));
        assertEquals(List.of(run(5)), CiRun.refresh(loaded, List.of(run(5))));
        assertEquals(List.of(), CiRun.refresh(loaded, List.of()));
    }

    @Test
    public void theDurationSpansAllFinishedJobs() {
        CiJob first = job(START, START.plusSeconds(60), CiStatus.SUCCESS);
        CiJob second = job(START.plusSeconds(50), START.plusSeconds(200), CiStatus.SUCCESS);

        assertEquals(Duration.ofSeconds(200), CiJob.duration(List.of(first, second)));
        assertNull(CiJob.duration(List.of(first, second, job(START, null, CiStatus.RUNNING))));
        assertNull(CiJob.duration(List.of()));
    }

    @Test
    public void anOpenedRunShowsItsJobsAndAnOpenedJobItsSteps() {
        CiRun run = run(5);
        CiJob job = job(START, START.plusSeconds(60), CiStatus.SUCCESS,
            new CiStep("Checkout", CiStatus.SUCCESS, START, START.plusSeconds(2)), new CiStep("Deploy", CiStatus.SKIPPED, START, START));
        Row.Jobs jobs = new Row.Jobs(run, List.of(job), null);

        assertEquals(List.of("5/1"), Row.below(run, jobs, Set.of("5")).stream().map(Row::id).toList());
        List<Row> opened = Row.below(run, jobs, Set.of("5", "5/1"));
        assertEquals(List.of("5/1", "5/1/0", "5/1/1"), opened.stream().map(Row::id).toList());
        assertEquals(Duration.ofSeconds(2), opened.get(1).duration(Instant.MAX));
        assertNull("a skipped step took no time", opened.get(2).duration(Instant.MAX));
        assertEquals("Loading jobs…", Row.below(run, null, Set.of()).getFirst().title());
        assertEquals("No access", Row.below(run, new Row.Jobs(run, null, "No access"), Set.of()).getFirst().title());
    }

    @Test
    public void somethingThatRunsLastsUntilNow() {
        Row row = new Row(run(5), job(START, null, CiStatus.RUNNING), -1, null);
        assertEquals(Duration.ofSeconds(90), row.duration(START.plusSeconds(90)));
        assertEquals("the clock of the server may be ahead", Duration.ZERO, row.duration(START.minusSeconds(5)));
    }

    @Test
    public void sendsChosenValuesAndLeavesTheRestToTheServer() {
        Map<CiInput, String> values = new LinkedHashMap<>();
        values.put(input("blank", InputType.STRING, null, false, false), "");
        values.put(input("cleared", InputType.STRING, "x", false, false), "");
        values.put(input("same", InputType.STRING, "x", false, false), "x");
        values.put(input("VAR_SAME", InputType.STRING, "x", false, true), "x");
        values.put(input("VAR_NEW", InputType.STRING, "x", false, true), "y");

        assertEquals(List.of("cleared", "same", "VAR_NEW"), CiInput.toSend(values).keySet().stream().map(CiInput::name).toList());
    }

    @Test
    public void readsExtraVariablesAndReportsABrokenLine() throws CiException {
        assertEquals(Map.of(CiInput.variable("A"), "1=2", CiInput.variable("B"), ""), RunDialog.parseVariables("A=1=2\n\n B = \n"));
        assertThrows(CiException.class, () -> RunDialog.parseVariables("no value"));
        assertThrows(CiException.class, () -> RunDialog.parseVariables("1A=x"));
    }

    @Test
    public void validatesValuesBeforeSendingThem() {
        CiInput text = input("a", InputType.STRING, null, false, false);
        CiInput number = input("a", InputType.NUMBER, null, false, false);
        CiInput array = input("a", InputType.ARRAY, null, false, false);
        assertNotNull(RunDialog.problem(input("a", InputType.STRING, null, true, false), ""));
        assertNull(RunDialog.problem(text, ""));
        assertNotNull(RunDialog.problem(number, "ten"));
        assertNull(RunDialog.problem(number, "1.5"));
        assertNotNull(RunDialog.problem(array, "a, b"));
        assertNull(RunDialog.problem(array, "[\"a\"]"));
    }

    @Test
    public void understandsTheAddressesPeopleCopy() {
        RepositoryUrl expected = new RepositoryUrl("git.example.com", "group/sub/app");
        for (String url : List.of(
            "https://git.example.com/group/sub/app", "https://me@git.example.com/group/sub/app.git/", "git@Git.example.com:group/sub/app.git",
            "ssh://git@git.example.com:2222/group/sub/app.git", "ssh://git@git.example.com/group/sub/app"
        )) assertEquals(url, expected, RepositoryUrl.parse(url));
        assertEquals(new RepositoryUrl("localhost:8080", "a/b"), RepositoryUrl.parse("http://localhost:8080/a/b"));
        for (String url : List.of("app", "https://github.com/owner", "https://github.com//app", "")) assertNull(url, RepositoryUrl.parse(url));
    }
}
