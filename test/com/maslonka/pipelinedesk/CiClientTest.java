package com.maslonka.pipelinedesk;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class CiClientTest {
    private record Call(String target, String body, String authorization) {}

    private record Answer(int status, String body) {}

    private final List<Call> calls = new CopyOnWriteArrayList<>();
    /** The last answer of each address is repeated. */
    private final Map<String, Deque<Answer>> answers = new ConcurrentHashMap<>();
    private final CiWorkflow build = new CiWorkflow("7", "Build", ".github/workflows/build.yml", true);
    private HttpServer server;
    private String url;
    private CiHttp http;
    private CiClient github;
    private CiClient gitlab;

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String target = exchange.getRequestURI().toString();
            calls.add(new Call(target, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                exchange.getRequestHeaders().getFirst("Authorization")));
            Deque<Answer> queue = answers.get(target);
            Answer answer = queue == null ? new Answer(404, "{\"message\":\"Not Found\"}") : queue.size() > 1 ? queue.poll() : queue.peek();
            if (answer.status() == 302) exchange.getResponseHeaders().add("Location", answer.body());
            byte[] bytes = answer.status() == 302 || answer.status() == 204 ? new byte[0] : answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        http = new CiHttp(() -> "test-token");
        github = new GitHubClient(http, url + "/repos/o/r");
        gitlab = new GitLabClient(http, url, "group/app");
    }

    @After
    public void stop() {
        server.stop(0);
    }

    private void answer(int status, String target, String... bodies) {
        answers.put(target, new ArrayDeque<>(Arrays.stream(bodies).map(it -> new Answer(status, it)).toList()));
    }

    private void answer(String target, String... bodies) {
        answer(200, target, bodies);
    }

    private static CiInput input(String name, InputType type, String defaultValue, List<String> options, boolean variable) {
        return new CiInput(name, type, "", defaultValue, false, options, variable);
    }

    private static String entry(int id, String file) {
        return "{\"id\":%1$d,\"name\":\"W%1$d\",\"path\":\".github/workflows/%2$s\",\"state\":\"active\"}".formatted(id, file);
    }

    private static List<String> runnable(List<CiWorkflow> workflows) {
        return workflows.stream().map(it -> it.id() + " " + it.runnable()).toList();
    }

    @Test
    public void listsWorkflowsAndKnowsWhichOnesCanBeStarted() throws CiException {
        answer("/repos/o/r/actions/workflows?per_page=100",
            "{\"workflows\":[" + entry(1, "push.yml") + "," + entry(2, "run.yml") + "," + entry(3, "gone.yml") + "]}");
        answer("/repos/o/r/contents/.github/workflows/push.yml", "on: push");
        answer("/repos/o/r/contents/.github/workflows/run.yml", "on: workflow_dispatch");
        assertEquals(List.of("2 true", "1 false", "3 false"), runnable(github.workflows("develop")));

        answer("/repos/o/r/contents/.github/workflows/push.yml?ref=develop", "on: [push, workflow_dispatch]");
        assertEquals(List.of("1 true", "2 true", "3 false"), runnable(github.workflows("develop")));
    }

    @Test
    public void aServerFailureIsNotMistakenForAWorkflowWithoutTheTrigger() {
        answer("/repos/o/r/actions/workflows?per_page=100", "{\"workflows\":[" + entry(1, "a.yml") + "]}");
        answer(403, "/repos/o/r/contents/.github/workflows/a.yml", "{\"message\":\"rate limit\"}");

        assertEquals("rate limit (HTTP 403)", assertThrows(CiException.class, () -> github.workflows("")).getMessage());
    }

    @Test
    public void fillsEnvironmentsFromTheRepository() throws CiException {
        answer("/repos/o/r/contents/.github/workflows/build.yml?ref=feature%2Fa", "on: { workflow_dispatch: { inputs: { target: { type: environment } } } }");
        answer("/repos/o/r/environments?per_page=100", "{\"environments\":[{\"name\":\"dev\"},{\"name\":\"prod\"}]}");

        List<CiInput> inputs = github.form(build, "feature/a").inputs();
        assertEquals(List.of(input("target", InputType.CHOICE, null, List.of("dev", "prod"), false)), inputs);
    }

    @Test
    public void startsAGitHubWorkflowWithItsInputs() throws CiException {
        answer(204, "/repos/o/r/actions/workflows/7/dispatches", "");

        github.trigger(build, "main", Map.of(
            input("tests", InputType.BOOLEAN, null, List.of(), false), "true", input("note", InputType.STRING, null, List.of(), false), ""));

        assertEquals(1, calls.size());
        assertEquals(JsonParser.parseString("{\"ref\":\"main\",\"inputs\":{\"tests\":\"true\"}}"), JsonParser.parseString(calls.getFirst().body()));
        assertEquals("Bearer test-token", calls.getFirst().authorization());
    }

    @Test
    public void offersTheDefaultBranchFirst() throws CiException {
        for (String base : List.of("/repos/o/r", "/api/v4/projects/group%2Fapp")) {
            answer(base, "{\"default_branch\":\"main\"}");
            answer(base + (base.startsWith("/repos") ? "/branches" : "/repository/branches") + "?per_page=100", "[{\"name\":\"a\"},{\"name\":\"main\"}]");
        }
        assertEquals(List.of("main", "a"), github.branches());
        assertEquals(List.of("main", "a"), gitlab.branches());
    }

    @Test
    public void filtersHistoryOnTheServer() throws CiException {
        answer("/repos/o/r/actions/workflows/7/runs?per_page=50&page=2&branch=a%2Fb&status=failure", """
            {"workflow_runs":[{"id":5,"run_number":2,"display_title":"Fix","name":"Build","workflow_id":7,"head_branch":"a/b","event":"push",
             "actor":{"login":"me"},"status":"completed","conclusion":"timed_out","run_started_at":"2026-01-01T10:00:00Z","html_url":"x"}]}""");

        List<CiRun> runs = github.runs(new RunFilter(build, "a/b", CiStatus.FAILED), 2);

        assertEquals(1, runs.size());
        CiRun run = runs.getFirst();
        assertEquals(List.of("Fix", "7", "push by me", CiStatus.FAILED), List.of(run.title(), run.workflowId(), run.trigger(), run.status()));
    }

    @Test
    public void readsJobsWithAndWithoutSteps() throws CiException {
        CiRun run = new CiRun(5, 2, "", "7", "", "", "", CiStatus.RUNNING, Instant.EPOCH, "", false, "", "", null);
        answer("/repos/o/r/actions/runs/5/jobs?per_page=100", """
            {"jobs":[{"id":1,"name":"test","status":"in_progress","conclusion":null,"started_at":"2026-01-01T10:00:00Z","completed_at":null,
              "steps":[{"name":"Checkout","status":"completed","conclusion":"success","started_at":"2026-01-01T10:00:00Z","completed_at":"2026-01-01T10:00:02Z"}]},
             {"id":2,"name":"deploy","status":"queued","conclusion":null,"started_at":null,"completed_at":null}]}""");
        answer("/api/v4/projects/group%2Fapp/pipelines/5/jobs?per_page=100", """
            [{"id":9,"stage":"test","name":"unit","status":"failed","started_at":"2026-01-01T10:00:00.000Z","finished_at":"2026-01-01T10:01:00.000Z"},
             {"id":8,"stage":"build","name":"jar","status":"success"}]""");

        List<CiJob> jobs = github.jobs(run);
        assertEquals(List.of(CiStatus.RUNNING, CiStatus.QUEUED), jobs.stream().map(CiJob::status).toList());
        assertEquals("Checkout", jobs.getFirst().steps().getFirst().name());
        assertEquals(List.of(), jobs.get(1).steps());
        assertEquals("in the order they were created", List.of("build: jar", "test: unit"), gitlab.jobs(run).stream().map(CiJob::name).toList());
        assertEquals("a stage waits for the one before", List.of(Set.of(), Set.of(8L)), gitlab.jobs(run).stream().map(CiJob::after).toList());
        assertNull("a run without a file", jobs.get(1).after());
    }

    @Test
    public void readsTheOrderOfJobsFromTheWorkflowFile() throws CiException {
        CiRun run = new CiRun(5, 2, "", "7", "", "", "", CiStatus.RUNNING, Instant.EPOCH, "", false, build.path(), "abc", null);
        List<String> names = List.of("Lint", "test (ubuntu, 25)", "test (windows, 25)", "Image for arm", "checks / scan", "publish");
        String jobs = names.stream().map(it -> "{\"id\":%d,\"name\":\"%s\",\"status\":\"queued\"}".formatted(names.indexOf(it), it))
            .collect(Collectors.joining(","));
        answer("/repos/o/r/actions/runs/5/jobs?per_page=100", "{\"jobs\":[" + jobs + "]}");
        String file = "/repos/o/r/contents/.github/workflows/build.yml?ref=abc";
        answer(500, file, "{\"message\":\"busy\"}");
        assertNull("the jobs are shown anyway", github.jobs(run).getFirst().after());

        answer(file, """
            on: push
            jobs:
              lint: { name: Lint }
              test: { needs: lint, strategy: { matrix: { os: [ubuntu, windows], java: [25] } } }
              image: { name: "Image for ${{ matrix.cpu }}", needs: [lint] }
              checks: { uses: ./.github/workflows/checks.yml }
              publish: { needs: [test, image, checks] }
            """);
        List<Set<Long>> expected = List.of(Set.of(), Set.of(0L), Set.of(0L), Set.of(0L), Set.of(), Set.of(1L, 2L, 3L, 4L));
        assertEquals(expected, github.jobs(run).stream().map(CiJob::after).toList());
        github.jobs(run);
        assertEquals("the file is read once", 2, calls.stream().filter(it -> it.target().equals(file)).count());
    }

    @Test
    public void listsAndDownloadsArtifacts() throws CiException, IOException {
        CiRun run = new CiRun(5, 2, "", "7", "", "", "", CiStatus.SUCCESS, Instant.EPOCH, "", false, "", "", null);
        answer("/repos/o/r/actions/runs/5/artifacts?per_page=100",
            "{\"artifacts\":[{\"id\":3,\"name\":\"report\",\"size_in_bytes\":12,\"expired\":false},{\"id\":4,\"name\":\"old\",\"size_in_bytes\":1,\"expired\":true}]}");
        answer(302, "/repos/o/r/actions/artifacts/3/zip", "http://localhost:" + server.getAddress().getPort() + "/blob");
        answer("/blob", "the zip");
        answer("/api/v4/projects/group%2Fapp/pipelines/5/jobs?per_page=100", """
            [{"id":8,"name":"jar","artifacts_file":{"filename":"app.zip","size":7},"artifacts_expire_at":null},{"id":9,"name":"lint"}]""");
        answer("/api/v4/projects/group%2Fapp/jobs/8/artifacts", "the jar");

        List<CiArtifact> found = github.artifacts(run);
        assertEquals(List.of("report.zip false", "old.zip true"), found.stream().map(it -> it.file() + " " + it.expired()).toList());
        Path folder = Files.createTempDirectory("artifacts");
        Path target = folder.resolve("report.zip");
        github.download(found.getFirst(), target, null);
        assertEquals("the zip", Files.readString(target));
        assertNull("the token stays with GitHub", calls.getLast().authorization());

        gitlab.download(gitlab.artifacts(run).getFirst(), target, null);
        assertEquals("the jar", Files.readString(target));
        assertThrows(CiException.class, () -> github.download(found.getLast(), target, null));
        assertEquals("a failed download keeps the old file and leaves nothing else", "the jar", Files.readString(target));
        try (var files = Files.list(folder)) {
            assertEquals(1, files.count());
        }
        Files.delete(target);
        Files.delete(folder);
    }

    @Test
    public void theTokenDoesNotFollowARedirectToAnotherHost() throws CiException {
        answer(302, "/away", "http://localhost:" + server.getAddress().getPort() + "/target");
        answer("/target", "ok");

        assertEquals("ok", http.text(url + "/away", "text/plain"));
        assertEquals(Arrays.asList("Bearer test-token", null), calls.stream().map(Call::authorization).toList());
    }

    private static CiJob job(long id, CiStatus status) {
        return new CiJob(id, "job", status, "", null, null, List.of(), Set.of());
    }

    @Test
    public void readsALogAndExplainsAMissingOne() throws CiException {
        answer(302, "/repos/o/r/actions/jobs/1/logs", "http://localhost:" + server.getAddress().getPort() + "/blob");
        answer("/blob", "the log");
        answer("/api/v4/projects/group%2Fapp/jobs/1/trace", "the trace");

        assertEquals("the log", github.log(job(1, CiStatus.SUCCESS)));
        assertEquals("the trace", gitlab.log(job(1, CiStatus.SUCCESS)));
        assertEquals("GitHub publishes the log when the job finishes",
            assertThrows(CiException.class, () -> github.log(job(2, CiStatus.RUNNING))).getMessage());
        assertEquals("This job has no log, or it has already expired",
            assertThrows(CiException.class, () -> github.log(job(2, CiStatus.SKIPPED))).getMessage());
    }

    private CiWorkflow pipeline() throws CiException {
        return gitlab.workflows("main").getFirst();
    }

    @Test
    public void waitsUntilGitLabHasComputedTheParameters() throws CiException {
        answer("/api/graphql",
            "{\"data\":{\"project\":{\"ciConfigVariables\":null}}}",
            "{\"data\":{\"project\":{\"ciConfigVariables\":[{\"key\":\"ENV\",\"value\":\"dev\",\"description\":null,\"valueOptions\":[\"dev\",\"prod\"]}]}}}",
            "{\"data\":{\"project\":{\"ciPipelineCreationInputs\":[{\"name\":\"n\",\"type\":\"NUMBER\",\"description\":null,\"required\":false,\"default\":3,\"options\":null}]}}}");

        assertEquals(List.of(input("n", InputType.NUMBER, "3", List.of(), false), input("ENV", InputType.CHOICE, "dev", List.of("dev", "prod"), true)),
            gitlab.form(pipeline(), "main").inputs());
    }

    @Test
    public void anOlderGitLabWithoutInputsStillOffersVariables() throws CiException {
        answer("/api/graphql",
            "{\"data\":{\"project\":{\"ciConfigVariables\":[]}}}",
            "{\"errors\":[{\"message\":\"Field 'ciPipelineCreationInputs' doesn't exist on type 'Project'\"}]}");

        assertEquals(new CiForm(List.of(), null), gitlab.form(pipeline(), "main"));
    }

    @Test
    public void startsAGitLabPipelineWithTypedInputsAndChangedVariables() throws CiException {
        answer("/api/v4/projects/group%2Fapp/pipeline", "{}");
        Map<CiInput, String> values = new LinkedHashMap<>();
        values.put(input("n", InputType.NUMBER, null, List.of(), false), "3");
        values.put(input("b", InputType.BOOLEAN, null, List.of(), false), "false");
        values.put(input("l", InputType.ARRAY, null, List.of(), false), "[1]");
        values.put(input("ENV", InputType.STRING, "dev", List.of(), true), "prod");
        values.put(input("SAME", InputType.STRING, "x", List.of(), true), "x");

        gitlab.trigger(pipeline(), "main", values);

        assertEquals(1, calls.size());
        assertEquals(JsonParser.parseString("{\"ref\":\"main\",\"inputs\":{\"n\":3,\"b\":false,\"l\":[1]},\"variables\":[{\"key\":\"ENV\",\"value\":\"prod\"}]}"),
            JsonParser.parseString(calls.getFirst().body()));
    }

    @Test
    public void explainsRefusals() {
        assertEquals("{\"base\":[\"No stages\"]} (HTTP 400)", CiHttp.errorMessage(400, "{\"message\":{\"base\":[\"No stages\"]}}"));
        assertTrue(CiHttp.errorMessage(401, "<html>").contains("Log in again"));
    }
}
