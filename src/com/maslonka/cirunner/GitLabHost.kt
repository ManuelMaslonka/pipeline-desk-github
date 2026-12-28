package com.maslonka.cirunner

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.jetbrains.plugins.gitlab.GitLabProjectsManager
import org.jetbrains.plugins.gitlab.api.GitLabServerPath
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabCredentialsRefreshException
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabMissingCredentialsException

class GitLabHost : CiHost {
    private val accountManager get() = service<GitLabAccountManager>()

    override fun repositories(project: Project): Flow<List<CiRepository>> {
        val known = project.service<GitLabProjectsManager>().knownRepositoriesState
        // shortcut: the first account of a server is used, the GitLab plugin keeps its default account internal.
        return combine(known, accountManager.accountsState, project.service<CiSettings>().repositories) { mappings, accounts, added ->
            val own = mappings.map { mapping ->
                val path = mapping.repository.projectPath.fullPath()
                val account = accounts.firstOrNull { it.server == mapping.repository.serverPath }
                CiRepository("GitLab", path, account?.id, client(account, path), mapping.gitRepository, mapping.gitRemote)
            }
            own + added.mapNotNull(::parseRepositoryUrl).filter { it.server in servers(accounts) }.map {
                val account = accounts.firstOrNull { account -> account.server.address == it.server }
                CiRepository("GitLab", it.path, account?.id, client(account, it.path))
            }
        }
    }

    override fun knows(url: RepositoryUrl) = url.server in servers(accountManager.accountsState.value)

    private fun servers(accounts: Set<GitLabAccount>) = accounts.map { it.server.address } + "gitlab.com"

    private val GitLabServerPath.address get() = toURI().authority.lowercase()

    private fun client(account: GitLabAccount?, path: String) = account?.let {
        val http = CiHttp {
            try {
                accountManager.getAndRefreshCredentials(it).accessToken
            } catch (e: GitLabMissingCredentialsException) {
                throw CiException("Log in to GitLab again in Settings.", e)
            } catch (e: GitLabCredentialsRefreshException) {
                throw CiException("The GitLab login could not be renewed. Log in again in Settings.", e)
            }
        }
        GitLabClient(http, it.server.uri, path)
    }
}

class GitLabClient(private val http: CiHttp, private val server: String, private val path: String) : CiClient {
    private val project = "$server/api/v4/projects/${encode(path)}"

    override val acceptsVariables get() = true

    // shortcut: the first 100 branches are offered, any other can be typed; page through them if that is not enough.
    override suspend fun branches(): List<String> {
        val default = http.json(project).asJsonObject.string("default_branch")
        val names = http.json("$project/repository/branches?per_page=100").objects().map { it.string("name")!! }
        return (listOfNotNull(default) + names).distinct()
    }

    /** GitLab has a single pipeline definition per project. */
    override suspend fun workflows(branch: String) = listOf(CiWorkflow("pipeline", "Pipeline", ".gitlab-ci.yml", true))

    override suspend fun form(workflow: CiWorkflow, ref: String): CiForm {
        val variables = field("ciConfigVariables", "key value description valueOptions", ref)
        // Servers older than 17.10 do not know this field.
        val inputs = try {
            field("ciPipelineCreationInputs", "name type description required default options", ref)
        } catch (e: CiException) {
            if ("ciPipelineCreationInputs" in e.message.orEmpty()) JsonArray() else throw e
        }
        val note = if (variables == null || inputs == null) {
            "GitLab has not returned the parameters of this branch. Add them as variables or select the branch again."
        } else null
        return CiForm(inputs?.objects().orEmpty().map(::input) + variables?.objects().orEmpty().map(::variable), note)
    }

    // shortcut: conditional input options (`rules`) are not evaluated, GitLab validates them; add when a pipeline uses them.
    private fun input(json: JsonObject): CiInput {
        val options = json["options"]?.takeIf { it.isJsonArray }?.asJsonArray?.map { it.text() }.orEmpty()
        val type = InputType.valueOf(json.string("type")!!)
        return CiInput(
            name = json.string("name")!!,
            type = if (options.isNotEmpty() && type == InputType.STRING) InputType.CHOICE else type,
            description = json.string("description").orEmpty(),
            default = json.string("default"),
            required = json["required"].asBoolean,
            options = options,
        )
    }

    private fun variable(json: JsonObject): CiInput {
        val options = json["valueOptions"]?.takeIf { it.isJsonArray }?.asJsonArray?.map { it.text() }.orEmpty()
        return CiInput(
            name = json.string("key")!!,
            type = if (options.isEmpty()) InputType.STRING else InputType.CHOICE,
            description = json.string("description").orEmpty(),
            default = json.string("value").orEmpty(),
            options = options,
            variable = true,
        )
    }

    /** GitLab computes these fields in the background and answers null until they are ready. */
    private suspend fun field(name: String, selection: String, ref: String): JsonElement? {
        val body = JsonObject().apply {
            addProperty("query", "query(\$path: ID!, \$ref: String!) { project(fullPath: \$path) { $name(ref: \$ref) { $selection } } }")
            add("variables", JsonObject().apply {
                addProperty("path", path)
                addProperty("ref", ref)
            })
        }
        repeat(6) { attempt ->
            if (attempt > 0) delay(1000)
            val response = http.json("$server/api/graphql", body).asJsonObject
            response["errors"]?.let { throw CiException(it.objects().joinToString { error -> error.string("message").orEmpty() }) }
            val project = response["data"].asJsonObject["project"]
            if (project.isJsonNull) throw CiException("Your GitLab account cannot access $path.")
            project.asJsonObject[name].takeUnless { it.isJsonNull }?.let { return it }
        }
        return null
    }

    override suspend fun trigger(workflow: CiWorkflow, ref: String, values: Map<CiInput, String>) {
        val (variables, inputs) = values.toSend().entries.partition { it.key.variable }
        val body = JsonObject().apply {
            addProperty("ref", ref)
            if (inputs.isNotEmpty()) add("inputs", JsonObject().apply { inputs.forEach { (input, value) -> add(input.name, typed(input, value)) } })
            if (variables.isNotEmpty()) add("variables", JsonArray().apply {
                variables.forEach { (input, value) ->
                    add(JsonObject().apply {
                        addProperty("key", input.name)
                        addProperty("value", value)
                    })
                }
            })
        }
        http.text("$project/pipeline", body)
    }

    private fun typed(input: CiInput, value: String): JsonElement = when (input.type) {
        InputType.BOOLEAN -> JsonPrimitive(value.toBoolean())
        InputType.NUMBER -> JsonPrimitive(value.toBigDecimal())
        InputType.ARRAY -> JsonParser.parseString(value)
        else -> JsonPrimitive(value)
    }

    override suspend fun runs(filter: RunFilter, page: Int): List<CiRun> {
        val branch = filter.branch?.let { "&ref=${encode(it)}" }.orEmpty()
        val status = filter.status?.let { "&status=${filterValue(it)}" }.orEmpty()
        return http.json("$project/pipelines?per_page=$PAGE_SIZE&page=$page$branch$status").objects().map(::run)
    }

    private fun run(it: JsonObject): CiRun {
        val status = status(it)
        return CiRun(
            id = it["id"].asLong,
            number = it["id"].asLong,
            title = it.string("name") ?: "Pipeline",
            workflowId = "pipeline",
            workflow = "Pipeline",
            branch = it.string("ref").orEmpty(),
            trigger = it.string("source").orEmpty(),
            status = status,
            started = it.instant("created_at")!!,
            url = it.string("web_url").orEmpty(),
            // GitLab only retries the jobs that did not succeed.
            canRerun = status == CiStatus.FAILED || status == CiStatus.CANCELLED,
        )
    }

    override suspend fun jobs(run: CiRun) = http.json("$project/pipelines/${run.id}/jobs?per_page=100").objects()
        .sortedBy { it["id"].asLong }
        .map {
            CiJob(
                id = it["id"].asLong,
                name = "${it.string("stage")}: ${it.string("name")}",
                status = status(it),
                url = it.string("web_url").orEmpty(),
                started = it.instant("started_at"),
                finished = it.instant("finished_at"),
            )
        }

    override suspend fun log(job: CiJob) = http.text("$project/jobs/${job.id}/trace", accept = "text/plain")

    override suspend fun cancel(run: CiRun) = post("pipelines/${run.id}/cancel")

    override suspend fun rerun(run: CiRun) = post("pipelines/${run.id}/retry")

    private suspend fun post(path: String) {
        http.text("$project/$path", JsonObject())
    }

    private fun filterValue(status: CiStatus) = when (status) {
        CiStatus.QUEUED -> "pending"
        CiStatus.CANCELLED -> "canceled"
        CiStatus.ACTION_REQUIRED -> "manual"
        else -> status.name.lowercase()
    }

    private fun status(json: JsonObject) = when (json.string("status")) {
        "running", "canceling" -> CiStatus.RUNNING
        "success" -> CiStatus.SUCCESS
        "failed" -> CiStatus.FAILED
        "canceled" -> CiStatus.CANCELLED
        "skipped" -> CiStatus.SKIPPED
        "manual" -> CiStatus.ACTION_REQUIRED
        else -> CiStatus.QUEUED
    }
}
