package com.maslonka.cirunner

import com.google.gson.JsonObject
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.jetbrains.plugins.github.api.GithubServerPath
import org.jetbrains.plugins.github.authentication.accounts.GHAccountManager
import org.jetbrains.plugins.github.authentication.accounts.GithubAccount
import org.jetbrains.plugins.github.authentication.accounts.GithubProjectDefaultAccountHolder
import org.jetbrains.plugins.github.util.GHHostedRepositoriesManager
import org.yaml.snakeyaml.error.YAMLException

class GitHubHost : CiHost {
    private val accountManager get() = service<GHAccountManager>()

    @OptIn(ExperimentalCoroutinesApi::class) // The GitHub plugin exposes its state through this API.
    override fun repositories(project: Project): Flow<List<CiRepository>> {
        val known = project.service<GHHostedRepositoriesManager>().knownRepositoriesState
        return combine(known, accountManager.accountsState, project.service<CiSettings>().repositories) { mappings, accounts, added ->
            val own = mappings.map { mapping ->
                val path = mapping.repository.repositoryPath
                val account = account(project, accounts.filter { it.server.equals(mapping.repository.serverPath, true) }, path.owner)
                CiRepository("GitHub", path.toString(), account?.id, client(account, path.owner, path.repository), mapping.gitRepository, mapping.gitRemote)
            }
            own + added.mapNotNull(::parseRepositoryUrl).filter { it.server in servers(accounts) && it.path.count { c -> c == '/' } == 1 }.map {
                val (owner, name) = it.path.split('/')
                val account = account(project, accounts.filter { account -> account.server.address == it.server }, owner)
                CiRepository("GitHub", it.path, account?.id, client(account, owner, name))
            }
        }
    }

    override fun knows(url: RepositoryUrl) = url.server in servers(accountManager.accountsState.value)

    private fun servers(accounts: Set<GithubAccount>) = accounts.map { it.server.address } + GithubServerPath.DEFAULT_HOST

    private val GithubServerPath.address get() = host.lowercase() + port?.let { ":$it" }.orEmpty()

    private fun account(project: Project, usable: List<GithubAccount>, owner: String) =
        project.service<GithubProjectDefaultAccountHolder>().account?.takeIf { it in usable }
            ?: usable.find { it.name.equals(owner, true) }
            ?: usable.firstOrNull()

    private fun client(account: GithubAccount?, owner: String, name: String) = account?.let {
        val http = CiHttp { accountManager.findCredentials(it) ?: throw CiException("Log in to GitHub again in Settings.") }
        GitHubClient(http, "${it.server.toApiUrl()}/repos/${encode(owner)}/${encode(name)}")
    }
}

class GitHubClient(private val http: CiHttp, private val repo: String) : CiClient {
    override val acceptsVariables get() = false

    // shortcut: the first 100 branches are offered, any other can be typed; page through them if that is not enough.
    override suspend fun branches(): List<String> {
        val default = http.json(repo).asJsonObject.string("default_branch")
        val names = http.json("$repo/branches?per_page=100").objects().map { it.string("name")!! }
        return (listOfNotNull(default) + names).distinct()
    }

    override suspend fun workflows(branch: String): List<CiWorkflow> = coroutineScope {
        http.json("$repo/actions/workflows?per_page=100").asJsonObject["workflows"].objects().map { workflow ->
            async {
                val path = workflow.string("path").orEmpty()
                // GitHub starts the version from the chosen branch, so the trigger may exist only there.
                val runnable = workflow.string("state") == "active" && path.startsWith(".github/") &&
                    (hasDispatch(path, null) || (branch.isNotEmpty() && hasDispatch(path, branch)))
                CiWorkflow(workflow.string("id")!!, workflow.string("name")!!, path, runnable)
            }
        }.awaitAll().sortedWith(compareBy({ !it.runnable }, { it.name.lowercase() }))
    }

    private suspend fun hasDispatch(path: String, ref: String?) = try {
        dispatchInputs(file(path, ref)) != null
    } catch (e: CiException) {
        // Missing on that branch or broken YAML; anything else is a real failure.
        if (e.status == 404 || e.cause is YAMLException) false else throw e
    }

    override suspend fun form(workflow: CiWorkflow, ref: String): CiForm {
        val inputs = dispatchInputs(file(workflow.path, ref))
            ?: throw CiException("${workflow.path} has no workflow_dispatch trigger on $ref.")
        val environments = environmentInputs(inputs)
        if (environments.isEmpty()) return CiForm(inputs)
        val names = try {
            http.json("$repo/environments?per_page=100").asJsonObject["environments"].objects().map { it.string("name")!! }
        } catch (e: CiException) {
            if (e.status == 403 || e.status == 404) emptyList() else throw e
        }
        // Without permission to list the environments the name has to be typed.
        val type = if (names.isEmpty()) InputType.STRING else InputType.CHOICE
        return CiForm(inputs.map { if (it.name in environments) it.copy(type = type, options = names) else it })
    }

    override suspend fun trigger(workflow: CiWorkflow, ref: String, values: Map<CiInput, String>) {
        val body = JsonObject().apply {
            addProperty("ref", ref)
            add("inputs", JsonObject().apply { values.toSend().forEach { (input, value) -> addProperty(input.name, value) } })
        }
        http.text("$repo/actions/workflows/${workflow.id}/dispatches", body)
    }

    override suspend fun runs(filter: RunFilter, page: Int): List<CiRun> {
        val scope = filter.workflow?.let { "/workflows/${it.id}" }.orEmpty()
        val branch = filter.branch?.let { "&branch=${encode(it)}" }.orEmpty()
        val status = filter.status?.let { "&status=${filterValue(it)}" }.orEmpty()
        return http.json("$repo/actions$scope/runs?per_page=$PAGE_SIZE&page=$page$branch$status").asJsonObject["workflow_runs"].objects().map {
            val status = status(it)
            CiRun(
                id = it["id"].asLong,
                number = it["run_number"].asLong,
                title = it.string("display_title") ?: it.string("name").orEmpty(),
                workflowId = it.string("workflow_id").orEmpty(),
                workflow = it.string("name").orEmpty(),
                branch = it.string("head_branch").orEmpty(),
                trigger = listOfNotNull(it.string("event"), it["actor"]?.takeIf { a -> a.isJsonObject }?.asJsonObject?.string("login"))
                    .joinToString(" by "),
                status = status,
                started = it.instant("run_started_at") ?: it.instant("created_at")!!,
                url = it.string("html_url").orEmpty(),
                canRerun = !status.active,
            )
        }
    }

    override suspend fun jobs(run: CiRun) =
        http.json("$repo/actions/runs/${run.id}/jobs?per_page=100").asJsonObject["jobs"].objects().map { job ->
            val steps = job["steps"]?.takeIf { it.isJsonArray }?.objects().orEmpty()
            CiJob(
                id = job["id"].asLong,
                name = job.string("name")!!,
                status = status(job),
                url = job.string("html_url").orEmpty(),
                started = job.instant("started_at"),
                finished = job.instant("completed_at"),
                steps = steps.map { CiStep(it.string("name")!!, status(it), it.instant("started_at"), it.instant("completed_at")) },
            )
        }

    override suspend fun log(job: CiJob) = try {
        http.text("$repo/actions/jobs/${job.id}/logs")
    } catch (e: CiException) {
        throw when {
            e.status != 404 && e.status != 410 -> e
            job.status.active -> CiException("GitHub publishes the log when the job finishes", e)
            else -> CiException("This job has no log, or it has already expired", e)
        }
    }

    override suspend fun cancel(run: CiRun) = post("runs/${run.id}/cancel")

    override suspend fun rerun(run: CiRun) = post("runs/${run.id}/rerun")

    private suspend fun post(path: String) {
        http.text("$repo/actions/$path", JsonObject())
    }

    private suspend fun file(path: String, ref: String?): String {
        val query = ref?.let { "?ref=${encode(it)}" }.orEmpty()
        return http.text("$repo/contents/${path.split('/').joinToString("/", transform = ::encode)}$query", accept = "application/vnd.github.raw+json")
    }

    // shortcut: "Failed" leaves out timed out runs, the API filters by one conclusion; merge two requests if it matters.
    private fun filterValue(status: CiStatus) = when (status) {
        CiStatus.QUEUED -> "queued"
        CiStatus.RUNNING -> "in_progress"
        CiStatus.SUCCESS -> "success"
        CiStatus.FAILED -> "failure"
        CiStatus.CANCELLED -> "cancelled"
        CiStatus.SKIPPED -> "skipped"
        CiStatus.ACTION_REQUIRED -> "action_required"
    }

    private fun status(json: JsonObject) = when (json.string("status")) {
        "in_progress" -> CiStatus.RUNNING
        "waiting" -> CiStatus.ACTION_REQUIRED
        "completed" -> when (json.string("conclusion")) {
            "success", "neutral" -> CiStatus.SUCCESS
            "cancelled" -> CiStatus.CANCELLED
            "skipped", "stale" -> CiStatus.SKIPPED
            "action_required" -> CiStatus.ACTION_REQUIRED
            else -> CiStatus.FAILED
        }
        else -> CiStatus.QUEUED
    }
}
