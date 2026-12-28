package com.maslonka.cirunner

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.Project
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.rows
import kotlinx.coroutines.flow.MutableStateFlow

/** Repositories shown in addition to those the open project was cloned from. */
@Service(Service.Level.PROJECT)
@State(name = "CiRunner", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class CiSettings : PersistentStateComponent<CiSettings.Saved> {
    class Saved {
        var repositories: MutableList<String> = mutableListOf()
    }

    val repositories = MutableStateFlow(emptyList<String>())

    override fun getState() = Saved().also { it.repositories = repositories.value.toMutableList() }

    override fun loadState(state: Saved) {
        repositories.value = state.repositories.toList()
    }
}

data class RepositoryUrl(val server: String, val path: String)

private val WEB_URL = Regex("https?://(?:[^@/]+@)?([^/]+)/(.+)")
private val SSH_URL = Regex("(?:ssh://)?[^@/]+@([^:/]+)(?::\\d+/|[:/])(.+)")

/** Accepts the browser address and both clone addresses of a repository. */
// shortcut: GitLab installed under a path such as host/gitlab is not recognised, add it when someone needs it.
fun parseRepositoryUrl(url: String): RepositoryUrl? {
    val match = WEB_URL.matchEntire(url.trim()) ?: SSH_URL.matchEntire(url.trim()) ?: return null
    val (server, rest) = match.destructured
    val path = rest.trimEnd('/').removeSuffix(".git")
    return RepositoryUrl(server.lowercase(), path).takeIf { path.split('/').let { parts -> parts.size > 1 && parts.none(String::isBlank) } }
}

class CiConfigurable(private val project: Project) : BoundSearchableConfigurable(ID, "", "com.maslonka.ci-runner") {
    private val settings = project.service<CiSettings>()

    override fun createPanel() = panel {
        row { comment("Repositories of the open project are found by themselves, using your GitHub and GitLab accounts.") }
        row {
            label("Also show these repositories:")
        }
        row {
            textArea().align(AlignX.FILL).rows(6)
                .comment("One address per line, for example https://github.com/owner/repository. The list belongs to this project.")
                .bindText({ settings.repositories.value.joinToString("\n") }, ::save)
        }
    }

    private fun save(text: String) {
        val urls = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        for (url in urls) {
            val parsed = parseRepositoryUrl(url) ?: throw ConfigurationException("This is not a repository address: $url")
            if (CiHost.EP.extensionList.none { it.knows(parsed) }) {
                throw ConfigurationException("Log in to ${parsed.server} in the GitHub or GitLab settings first.")
            }
        }
        settings.repositories.value = urls
    }
}
