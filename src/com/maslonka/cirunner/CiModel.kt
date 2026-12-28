package com.maslonka.cirunner

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import git4idea.repo.GitRemote
import git4idea.repo.GitRepository
import kotlinx.coroutines.flow.Flow
import java.time.Duration
import java.time.Instant

enum class CiStatus(val text: String) {
    QUEUED("Queued"),
    RUNNING("Running"),
    SUCCESS("Success"),
    FAILED("Failed"),
    CANCELLED("Cancelled"),
    SKIPPED("Skipped"),
    ACTION_REQUIRED("Action required");

    val active get() = this == QUEUED || this == RUNNING
}

enum class InputType { STRING, NUMBER, BOOLEAN, CHOICE, ARRAY }

/** [variable] marks a GitLab CI/CD variable, as opposed to a typed pipeline input. */
data class CiInput(
    val name: String,
    val type: InputType = InputType.STRING,
    val description: String = "",
    val default: String? = null,
    val required: Boolean = false,
    val options: List<String> = emptyList(),
    val variable: Boolean = false,
)

data class CiForm(val inputs: List<CiInput>, val note: String? = null)

data class CiWorkflow(val id: String, val name: String, val path: String, val runnable: Boolean)

data class CiRun(
    val id: Long,
    val number: Long,
    val title: String,
    val workflowId: String,
    val workflow: String,
    val branch: String,
    val trigger: String,
    val status: CiStatus,
    val started: Instant,
    val url: String,
    val canRerun: Boolean,
)

/** [branch] and [status] narrow the history on the server, so they also cover runs that are not loaded yet. */
data class RunFilter(val workflow: CiWorkflow? = null, val branch: String? = null, val status: CiStatus? = null)

data class CiJob(
    val id: Long,
    val name: String,
    val status: CiStatus,
    val url: String,
    val started: Instant?,
    val finished: Instant?,
    val steps: List<CiStep> = emptyList(),
)

/** Taken from the jobs: GitHub touches the run itself again months after it finished. */
fun List<CiJob>.duration(): Duration? {
    val start = mapNotNull { it.started }.minOrNull()
    val end = mapNotNull { it.finished }.maxOrNull()
    if (start == null || end == null || any { it.status.active }) return null
    return Duration.between(start, end).coerceAtLeast(Duration.ZERO)
}

const val PAGE_SIZE = 50

/** Puts a fresh first page over the loaded history; runs that left the page range stay, ones that stopped matching go. */
fun List<CiRun>.refreshedWith(firstPage: List<CiRun>): List<CiRun> {
    val oldest = firstPage.minOfOrNull { it.id } ?: return emptyList()
    return firstPage + if (firstPage.size < PAGE_SIZE) emptyList() else filter { it.id < oldest }
}

data class CiStep(val name: String, val status: CiStatus, val started: Instant? = null, val finished: Instant? = null)

/** [status] is the HTTP status when the server refused the request. */
class CiException(message: String, cause: Throwable? = null, val status: Int? = null) : Exception(message, cause)

interface CiClient {
    val acceptsVariables: Boolean

    /** The default branch comes first. */
    suspend fun branches(): List<String>

    /** [branch] is the one checked out in the IDE, empty when nothing is pushed. */
    suspend fun workflows(branch: String): List<CiWorkflow>
    suspend fun form(workflow: CiWorkflow, ref: String): CiForm
    suspend fun trigger(workflow: CiWorkflow, ref: String, values: Map<CiInput, String>)
    suspend fun runs(filter: RunFilter, page: Int): List<CiRun>
    suspend fun jobs(run: CiRun): List<CiJob>
    suspend fun log(job: CiJob): String
    suspend fun cancel(run: CiRun)
    suspend fun rerun(run: CiRun)
}

/** A repository on GitHub or GitLab; [client] is null when the IDE has no account for its server. */
class CiRepository(
    val host: String,
    val name: String,
    val accountId: String?,
    val client: CiClient?,
    /** The clone in the open project, or null for a repository added in the settings. */
    private val repository: GitRepository? = null,
    private val remote: GitRemote? = null,
) {
    private var loadedBranches = emptyList<String>()

    val key get() = listOf(host, name, accountId, remote?.name, repository?.root?.path)

    /** The repository of the project folder first, then nested ones, then those from the settings. */
    val order: Int get() = when {
        repository == null -> 2
        repository.root.path == repository.project.basePath -> 0
        else -> 1
    }

    suspend fun loadBranches() {
        if (repository == null) loadedBranches = client?.branches().orEmpty()
    }

    fun branches(): List<String> = if (repository == null) loadedBranches else repository.branches.remoteBranches
        .filter { it.remote == remote }
        .map { it.nameForRemoteOperations }
        .filter { it != "HEAD" }
        .sorted()

    /** The checked out branch if it is pushed, otherwise the usual main branch. */
    fun preferredBranch(): String {
        val branches = branches()
        if (repository == null) return branches.firstOrNull().orEmpty()
        return listOf(repository.currentBranchName, "main", "master").firstOrNull { it in branches }
            ?: branches.firstOrNull().orEmpty()
    }

    override fun toString() = "$name ($host)"
}

interface CiHost {
    fun repositories(project: Project): Flow<List<CiRepository>>

    /** Whether the server of a repository from the settings belongs to this host. */
    fun knows(url: RepositoryUrl): Boolean

    companion object {
        val EP = ExtensionPointName<CiHost>("com.maslonka.ci-runner.host")
    }
}

/** Values worth sending: blanks without a default and untouched GitLab variables are left to the server. */
fun Map<CiInput, String>.toSend() = filterNot { (input, value) ->
    (value.isEmpty() && input.default == null) || (input.variable && value == input.default)
}
