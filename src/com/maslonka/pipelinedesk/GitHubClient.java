package com.maslonka.pipelinedesk;

import com.intellij.openapi.progress.ProgressIndicator;
import com.google.gson.JsonObject;
import org.yaml.snakeyaml.error.YAMLException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class GitHubClient implements CiClient {
    private final CiHttp http;
    /** The API address of the repository. */
    private final String repo;
    /** By file and commit, so they never change. Empty when there is no such file. */
    private final Map<String, List<WorkflowYaml.Plan>> plans = new ConcurrentHashMap<>();

    GitHubClient(CiHttp http, String repo) {
        this.http = http;
        this.repo = repo;
    }

    @Override
    public boolean acceptsVariables() {
        return false;
    }

    // shortcut: the first 100 branches are offered, any other can be typed; page through them if that is not enough.
    @Override
    public List<String> branches() throws CiException {
        String main = Json.string(http.json(repo).getAsJsonObject(), "default_branch");
        Stream<String> names = Json.objects(http.json(repo + "/branches?per_page=100")).stream().map(it -> Json.string(it, "name"));
        return Stream.concat(Stream.ofNullable(main), names).distinct().toList();
    }

    @Override
    public List<CiWorkflow> workflows(String branch) throws CiException {
        List<Callable<CiWorkflow>> calls = Json.objects(http.json(repo + "/actions/workflows?per_page=100").getAsJsonObject().get("workflows")).stream()
            .<Callable<CiWorkflow>>map(it -> () -> workflow(it, branch))
            .toList();
        return CiHttp.all(calls).stream()
            .sorted(Comparator.comparing((CiWorkflow it) -> !it.runnable()).thenComparing(CiWorkflow::name, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    private CiWorkflow workflow(JsonObject json, String branch) throws CiException {
        String path = Json.string(json, "path", "");
        // GitHub starts the version from the chosen branch, so the trigger may exist only there.
        boolean runnable = "active".equals(Json.string(json, "state")) && path.startsWith(".github/")
            && (hasDispatch(path, null) || !branch.isEmpty() && hasDispatch(path, branch));
        return new CiWorkflow(Json.string(json, "id"), Json.string(json, "name"), path, runnable);
    }

    private boolean hasDispatch(String path, String ref) throws CiException {
        try {
            return WorkflowYaml.dispatchInputs(file(path, ref)) != null;
        } catch (CiException e) {
            // Missing on that branch or broken YAML; anything else is a real failure.
            if (e.status == 404 || e.getCause() instanceof YAMLException) return false;
            throw e;
        }
    }

    @Override
    public CiForm form(CiWorkflow workflow, String ref) throws CiException {
        List<CiInput> inputs = WorkflowYaml.dispatchInputs(file(workflow.path(), ref));
        if (inputs == null) throw new CiException(workflow.path() + " has no workflow_dispatch trigger on " + ref + ".");
        Set<String> environments = WorkflowYaml.environmentInputs(inputs);
        if (environments.isEmpty()) return new CiForm(inputs, null);
        List<String> names = environments();
        // Without permission to list the environments the name has to be typed.
        InputType type = names.isEmpty() ? InputType.STRING : InputType.CHOICE;
        return new CiForm(inputs.stream().map(it -> environments.contains(it.name()) ? it.with(type, names) : it).toList(), null);
    }

    private List<String> environments() throws CiException {
        try {
            return Json.objects(http.json(repo + "/environments?per_page=100").getAsJsonObject().get("environments")).stream()
                .map(it -> Json.string(it, "name")).toList();
        } catch (CiException e) {
            if (e.status == 403 || e.status == 404) return List.of();
            throw e;
        }
    }

    @Override
    public void trigger(CiWorkflow workflow, String ref, Map<CiInput, String> values) throws CiException {
        JsonObject inputs = new JsonObject();
        CiInput.toSend(values).forEach((input, value) -> inputs.addProperty(input.name(), value));
        JsonObject body = new JsonObject();
        body.addProperty("ref", ref);
        body.add("inputs", inputs);
        http.post(repo + "/actions/workflows/" + workflow.id() + "/dispatches", body);
    }

    @Override
    public List<CiRun> runs(RunFilter filter, int page) throws CiException {
        String url = repo + "/actions" + (filter.workflow() == null ? "" : "/workflows/" + filter.workflow().id())
            + "/runs?per_page=" + CiRun.PAGE_SIZE + "&page=" + page
            + (filter.branch() == null ? "" : "&branch=" + CiHttp.encode(filter.branch()))
            + (filter.status() == null ? "" : "&status=" + filterValue(filter.status()));
        return Json.objects(http.json(url).getAsJsonObject().get("workflow_runs")).stream().map(GitHubClient::run).toList();
    }

    private static CiRun run(JsonObject json) {
        CiStatus status = status(json);
        Instant started = Objects.requireNonNullElseGet(Json.instant(json, "run_started_at"), () -> Json.instant(json, "created_at"));
        String name = Json.string(json, "name", "");
        String actor = json.get("actor") instanceof JsonObject user ? Json.string(user, "login") : null;
        return new CiRun(
            json.get("id").getAsLong(),
            json.get("run_number").getAsLong(),
            Json.string(json, "display_title", name),
            Json.string(json, "workflow_id", ""),
            name,
            Json.string(json, "head_branch", ""),
            Stream.of(Json.string(json, "event"), actor).filter(Objects::nonNull).collect(Collectors.joining(" by ")),
            status,
            started,
            Json.string(json, "html_url", ""),
            !status.active(),
            Json.string(json, "path", "").replaceFirst("@.*", ""),
            Json.string(json, "head_sha", ""),
            CiRun.finished(status, started, Json.instant(json, "updated_at")));
    }

    @Override
    public List<CiJob> jobs(CiRun run) throws CiException {
        List<JsonObject> found = Json.objects(http.json(repo + "/actions/runs/" + run.id() + "/jobs?per_page=100").getAsJsonObject().get("jobs"));
        Map<Long, Set<Long>> after = found.size() < 2 ? Map.of() : after(found, plans(run));
        return found.stream()
            .map(job -> new CiJob(
                job.get("id").getAsLong(),
                Json.string(job, "name"),
                status(job),
                Json.string(job, "html_url", ""),
                Json.instant(job, "started_at"),
                Json.instant(job, "completed_at"),
                Json.objects(job.get("steps")).stream()
                    .map(it -> new CiStep(Json.string(it, "name"), status(it), Json.instant(it, "started_at"), Json.instant(it, "completed_at")))
                    .toList(),
                found.size() < 2 ? Set.of() : after.get(job.get("id").getAsLong())))
            .toList();
    }

    /** The API does not tell what a job waited for, only the workflow file does. Empty when that is not known. */
    private List<WorkflowYaml.Plan> plans(CiRun run) {
        // Runs of GitHub itself, such as Dependabot, have no file.
        if (!run.file().startsWith(".github/")) return List.of();
        String key = run.file() + "@" + run.commit();
        List<WorkflowYaml.Plan> known = plans.get(key);
        if (known != null) return known;
        try {
            known = WorkflowYaml.jobs(file(run.file(), run.commit()));
        } catch (CiException e) {
            // The jobs are worth showing without it. Another failure may be over the next time.
            known = List.of();
            if (e.status != 404 && !(e.getCause() instanceof YAMLException)) return known;
        }
        plans.put(key, known);
        return known;
    }

    // shortcut: the jobs of a called workflow stand next to each other, read its file too when their order matters.
    private static Map<Long, Set<Long>> after(List<JsonObject> jobs, List<WorkflowYaml.Plan> plans) {
        Map<Long, WorkflowYaml.Plan> planned = new HashMap<>();
        Map<String, Set<Long>> ids = new HashMap<>();
        for (JsonObject job : jobs) {
            WorkflowYaml.Plan plan = WorkflowYaml.Plan.of(Json.string(job, "name", ""), plans);
            if (plan == null) continue;
            long id = job.get("id").getAsLong();
            planned.put(id, plan);
            ids.computeIfAbsent(plan.id(), _ -> new HashSet<>()).add(id);
        }
        Map<Long, Set<Long>> after = new HashMap<>();
        planned.forEach((id, plan) -> after.put(id, plan.needs().stream().flatMap(it -> ids.getOrDefault(it, Set.of()).stream()).collect(Collectors.toSet())));
        return after;
    }

    @Override
    public String log(CiJob job) throws CiException {
        try {
            return http.text(repo + "/actions/jobs/" + job.id() + "/logs", "application/json");
        } catch (CiException e) {
            if (e.status != 404 && e.status != 410) throw e;
            throw new CiException(job.status().active()
                ? "GitHub publishes the log when the job finishes" : "This job has no log, or it has already expired", e);
        }
    }

    @Override
    public List<CiArtifact> artifacts(CiRun run) throws CiException {
        return Json.objects(http.json(repo + "/actions/runs/" + run.id() + "/artifacts?per_page=100").getAsJsonObject().get("artifacts")).stream()
            .map(it -> new CiArtifact(Json.string(it, "name", ""), Json.string(it, "name", "") + ".zip", it.get("size_in_bytes").getAsLong(),
                it.get("expired").getAsBoolean(), repo + "/actions/artifacts/" + it.get("id").getAsLong() + "/zip"))
            .toList();
    }

    @Override
    public void download(CiArtifact artifact, Path target, ProgressIndicator indicator) throws CiException {
        http.download(artifact.url(), target, indicator);
    }

    @Override
    public void cancel(CiRun run) throws CiException {
        http.post(repo + "/actions/runs/" + run.id() + "/cancel", new JsonObject());
    }

    @Override
    public void rerun(CiRun run) throws CiException {
        http.post(repo + "/actions/runs/" + run.id() + "/rerun", new JsonObject());
    }

    /** {@code ref} is null for the default branch. */
    private String file(String path, String ref) throws CiException {
        String encoded = Arrays.stream(path.split("/")).map(CiHttp::encode).collect(Collectors.joining("/"));
        return http.text(repo + "/contents/" + encoded + (ref == null ? "" : "?ref=" + CiHttp.encode(ref)), "application/vnd.github.raw+json");
    }

    // shortcut: "Failed" leaves out timed out runs, the API filters by one conclusion; merge two requests if it matters.
    private static String filterValue(CiStatus status) {
        return switch (status) {
            case QUEUED -> "queued";
            case RUNNING -> "in_progress";
            case SUCCESS -> "success";
            case FAILED -> "failure";
            case CANCELLED -> "cancelled";
            case SKIPPED -> "skipped";
            case ACTION_REQUIRED -> "action_required";
        };
    }

    private static CiStatus status(JsonObject json) {
        return switch (Json.string(json, "status", "")) {
            case "in_progress" -> CiStatus.RUNNING;
            case "waiting" -> CiStatus.ACTION_REQUIRED;
            case "completed" -> switch (Json.string(json, "conclusion", "")) {
                case "success", "neutral" -> CiStatus.SUCCESS;
                case "cancelled" -> CiStatus.CANCELLED;
                case "skipped", "stale" -> CiStatus.SKIPPED;
                case "action_required" -> CiStatus.ACTION_REQUIRED;
                default -> CiStatus.FAILED;
            };
            default -> CiStatus.QUEUED;
        };
    }
}
