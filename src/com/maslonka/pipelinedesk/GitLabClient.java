package com.maslonka.pipelinedesk;

import com.intellij.openapi.progress.ProgressIndicator;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class GitLabClient implements CiClient {
    private final CiHttp http;
    private final String server;
    private final String path;
    /** The API address of the project. */
    private final String project;

    GitLabClient(CiHttp http, String server, String path) {
        this.http = http;
        this.server = server;
        this.path = path;
        project = server + "/api/v4/projects/" + CiHttp.encode(path);
    }

    @Override
    public boolean acceptsVariables() {
        return true;
    }

    // shortcut: the first 100 branches are offered, any other can be typed; page through them if that is not enough.
    @Override
    public List<String> branches() throws CiException {
        String main = Json.string(http.json(project).getAsJsonObject(), "default_branch");
        Stream<String> names = Json.objects(http.json(project + "/repository/branches?per_page=100")).stream().map(it -> Json.string(it, "name"));
        return Stream.concat(Stream.ofNullable(main), names).distinct().toList();
    }

    /** GitLab has a single pipeline definition per project. */
    @Override
    public List<CiWorkflow> workflows(String branch) {
        return List.of(new CiWorkflow("pipeline", "Pipeline", ".gitlab-ci.yml", true));
    }

    @Override
    public CiForm form(CiWorkflow workflow, String ref) throws CiException {
        JsonElement variables = field("ciConfigVariables", "key value description valueOptions", ref);
        JsonElement inputs;
        try {
            inputs = field("ciPipelineCreationInputs", "name type description required default options", ref);
        } catch (CiException e) {
            // Servers older than 17.10 do not know this field.
            if (!e.getMessage().contains("ciPipelineCreationInputs")) throw e;
            inputs = new JsonArray();
        }
        String note = variables != null && inputs != null ? null
            : "GitLab has not returned the parameters of this branch. Add them as variables or select the branch again.";
        return new CiForm(Stream.concat(
            Json.objects(inputs).stream().map(GitLabClient::input), Json.objects(variables).stream().map(GitLabClient::variable)).toList(), note);
    }

    // shortcut: conditional input options (`rules`) are not evaluated, GitLab validates them; add when a pipeline uses them.
    private static CiInput input(JsonObject json) {
        List<String> options = Json.elements(json.get("options")).stream().map(Json::text).toList();
        InputType type = InputType.valueOf(Json.string(json, "type"));
        return new CiInput(Json.string(json, "name"), !options.isEmpty() && type == InputType.STRING ? InputType.CHOICE : type,
            Json.string(json, "description", ""), Json.string(json, "default"), json.get("required").getAsBoolean(), options, false);
    }

    private static CiInput variable(JsonObject json) {
        List<String> options = Json.elements(json.get("valueOptions")).stream().map(Json::text).toList();
        return new CiInput(Json.string(json, "key"), options.isEmpty() ? InputType.STRING : InputType.CHOICE,
            Json.string(json, "description", ""), Json.string(json, "value", ""), false, options, true);
    }

    /** GitLab computes these fields in the background and answers null until they are ready. Null when they never were. */
    private JsonElement field(String name, String selection, String ref) throws CiException {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("path", path);
        arguments.addProperty("ref", ref);
        JsonObject body = new JsonObject();
        body.addProperty("query", "query($path: ID!, $ref: String!) { project(fullPath: $path) { " + name + "(ref: $ref) { " + selection + " } } }");
        body.add("variables", arguments);
        for (int attempt = 0; attempt < 6; attempt++) {
            if (attempt > 0) pause();
            JsonObject response = http.json(server + "/api/graphql", body).getAsJsonObject();
            if (response.has("errors")) {
                throw new CiException(Json.objects(response.get("errors")).stream().map(it -> Json.string(it, "message", "")).collect(Collectors.joining(", ")));
            }
            if (!(response.getAsJsonObject("data").get("project") instanceof JsonObject found)) {
                throw new CiException("Your GitLab account cannot access " + path + ".");
            }
            if (!found.get(name).isJsonNull()) return found.get(name);
        }
        return null;
    }

    private static void pause() throws CiException {
        try {
            Thread.sleep(1_000);
        } catch (InterruptedException e) {
            throw new CiException("Interrupted", e);
        }
    }

    @Override
    public void trigger(CiWorkflow workflow, String ref, Map<CiInput, String> values) throws CiException {
        JsonObject inputs = new JsonObject();
        JsonArray variables = new JsonArray();
        CiInput.toSend(values).forEach((input, value) -> {
            if (!input.variable()) {
                inputs.add(input.name(), typed(input, value));
                return;
            }
            JsonObject variable = new JsonObject();
            variable.addProperty("key", input.name());
            variable.addProperty("value", value);
            variables.add(variable);
        });
        JsonObject body = new JsonObject();
        body.addProperty("ref", ref);
        if (!inputs.isEmpty()) body.add("inputs", inputs);
        if (!variables.isEmpty()) body.add("variables", variables);
        http.post(project + "/pipeline", body);
    }

    private static JsonElement typed(CiInput input, String value) {
        return switch (input.type()) {
            case BOOLEAN -> new JsonPrimitive(Boolean.parseBoolean(value));
            case NUMBER -> new JsonPrimitive(new BigDecimal(value));
            case ARRAY -> JsonParser.parseString(value);
            default -> new JsonPrimitive(value);
        };
    }

    @Override
    public List<CiRun> runs(RunFilter filter, int page) throws CiException {
        String url = project + "/pipelines?per_page=" + CiRun.PAGE_SIZE + "&page=" + page
            + (filter.branch() == null ? "" : "&ref=" + CiHttp.encode(filter.branch()))
            + (filter.status() == null ? "" : "&status=" + filterValue(filter.status()));
        return Json.objects(http.json(url)).stream().map(GitLabClient::run).toList();
    }

    private static CiRun run(JsonObject json) {
        CiStatus status = status(json);
        long id = json.get("id").getAsLong();
        return new CiRun(id, id, Json.string(json, "name", "Pipeline"), "pipeline", "Pipeline", Json.string(json, "ref", ""), Json.string(json, "source", ""),
            status, Json.instant(json, "created_at"), Json.string(json, "web_url", ""),
            // GitLab only retries the jobs that did not succeed.
            status == CiStatus.FAILED || status == CiStatus.CANCELLED, "", "",
            CiRun.finished(status, Json.instant(json, "created_at"), Json.instant(json, "updated_at")));
    }

    // shortcut: a job waits for the whole stage before it; `needs` is only in the GraphQL API, use that when somebody skips stages.
    @Override
    public List<CiJob> jobs(CiRun run) throws CiException {
        List<JsonObject> found = Json.objects(http.json(project + "/pipelines/" + run.id() + "/jobs?per_page=100")).stream()
            .sorted(Comparator.comparingLong(it -> it.get("id").getAsLong())).toList();
        Map<String, Set<Long>> stages = new LinkedHashMap<>();
        for (JsonObject job : found) stages.computeIfAbsent(Json.string(job, "stage", ""), _ -> new HashSet<>()).add(job.get("id").getAsLong());
        Map<String, Set<Long>> after = new HashMap<>();
        Set<Long> last = Set.of();
        for (Map.Entry<String, Set<Long>> stage : stages.entrySet()) {
            after.put(stage.getKey(), last);
            last = stage.getValue();
        }
        return found.stream()
            .map(it -> new CiJob(it.get("id").getAsLong(), Json.string(it, "stage") + ": " + Json.string(it, "name"), status(it),
                Json.string(it, "web_url", ""), Json.instant(it, "started_at"), Json.instant(it, "finished_at"), List.of(),
                after.get(Json.string(it, "stage", ""))))
            .toList();
    }

    @Override
    public String log(CiJob job) throws CiException {
        return http.text(project + "/jobs/" + job.id() + "/trace", "text/plain");
    }

    @Override
    public List<CiArtifact> artifacts(CiRun run) throws CiException {
        return Json.objects(http.json(project + "/pipelines/" + run.id() + "/jobs?per_page=100")).stream()
            .filter(it -> it.get("artifacts_file") instanceof JsonObject)
            .map(it -> {
                JsonObject file = it.getAsJsonObject("artifacts_file");
                Instant expires = Json.instant(it, "artifacts_expire_at");
                String name = Json.string(file, "filename", "artifacts.zip");
                return new CiArtifact(Json.string(it, "name") + ": " + name, name, file.get("size").getAsLong(),
                    expires != null && expires.isBefore(Instant.now()), project + "/jobs/" + it.get("id").getAsLong() + "/artifacts");
            })
            .toList();
    }

    @Override
    public void download(CiArtifact artifact, Path target, ProgressIndicator indicator) throws CiException {
        http.download(artifact.url(), target, indicator);
    }

    @Override
    public void cancel(CiRun run) throws CiException {
        http.post(project + "/pipelines/" + run.id() + "/cancel", new JsonObject());
    }

    @Override
    public void rerun(CiRun run) throws CiException {
        http.post(project + "/pipelines/" + run.id() + "/retry", new JsonObject());
    }

    private static String filterValue(CiStatus status) {
        return switch (status) {
            case QUEUED -> "pending";
            case CANCELLED -> "canceled";
            case ACTION_REQUIRED -> "manual";
            default -> status.name().toLowerCase(Locale.ROOT);
        };
    }

    private static CiStatus status(JsonObject json) {
        return switch (Json.string(json, "status", "")) {
            case "running", "canceling" -> CiStatus.RUNNING;
            case "success" -> CiStatus.SUCCESS;
            case "failed" -> CiStatus.FAILED;
            case "canceled" -> CiStatus.CANCELLED;
            case "skipped" -> CiStatus.SKIPPED;
            case "manual" -> CiStatus.ACTION_REQUIRED;
            default -> CiStatus.QUEUED;
        };
    }
}
