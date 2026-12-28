package com.maslonka.cirunner

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

class CiClientTest {
    private class Call(val target: String, val body: String, val authorization: String?)

    private val calls = mutableListOf<Call>()
    private val answers = mutableMapOf<String, ArrayDeque<Pair<Int, String>>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            val target = exchange.requestURI.toString()
            synchronized(calls) {
                calls += Call(target, exchange.requestBody.reader().readText(), exchange.requestHeaders.getFirst("Authorization"))
            }
            val queue = answers[target]
            val (status, body) = queue?.let { if (it.size > 1) it.removeFirst() else it.first() } ?: (404 to """{"message":"Not Found"}""")
            if (status == 302) exchange.responseHeaders.add("Location", body)
            val bytes = if (status == 302 || status == 204) ByteArray(0) else body.toByteArray()
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}"
    private val http = CiHttp { "test-token" }
    private val github = GitHubClient(http, "$url/repos/o/r")
    private val gitlab = GitLabClient(http, url, "group/app")
    private val build = CiWorkflow("7", "Build", ".github/workflows/build.yml", true)

    @After
    fun stop() = server.stop(0)

    private fun answer(target: String, vararg bodies: String, status: Int = 200) {
        answers[target] = ArrayDeque(bodies.map { status to it })
    }

    @Test
    fun `lists workflows and knows which ones can be started`() = runBlocking {
        fun entry(id: Int, file: String) = """{"id":$id,"name":"W$id","path":".github/workflows/$file","state":"active"}"""
        answer("/repos/o/r/actions/workflows?per_page=100", """{"workflows":[${entry(1, "push.yml")},${entry(2, "run.yml")},${entry(3, "gone.yml")}]}""")
        answer("/repos/o/r/contents/.github/workflows/push.yml", "on: push")
        answer("/repos/o/r/contents/.github/workflows/run.yml", "on: workflow_dispatch")

        assertEquals(listOf("2" to true, "1" to false, "3" to false), github.workflows("develop").map { it.id to it.runnable })

        answer("/repos/o/r/contents/.github/workflows/push.yml?ref=develop", "on: [push, workflow_dispatch]")
        assertEquals(listOf("1" to true, "2" to true, "3" to false), github.workflows("develop").map { it.id to it.runnable })
    }

    @Test
    fun `a server failure is not mistaken for a workflow without the trigger`() {
        answer("/repos/o/r/actions/workflows?per_page=100", """{"workflows":[{"id":1,"name":"W","path":".github/workflows/a.yml","state":"active"}]}""")
        answer("/repos/o/r/contents/.github/workflows/a.yml", """{"message":"rate limit"}""", status = 403)

        val failure = assertThrows(CiException::class.java) { runBlocking { github.workflows("") } }
        assertEquals("rate limit (HTTP 403)", failure.message)
    }

    @Test
    fun `fills environments from the repository`() = runBlocking {
        answer("/repos/o/r/contents/.github/workflows/build.yml?ref=feature%2Fa", "on: { workflow_dispatch: { inputs: { target: { type: environment } } } }")
        answer("/repos/o/r/environments?per_page=100", """{"environments":[{"name":"dev"},{"name":"prod"}]}""")

        assertEquals(listOf("dev", "prod"), github.form(build, "feature/a").inputs.single().options)
    }

    @Test
    fun `starts a GitHub workflow with its inputs`() = runBlocking {
        answer("/repos/o/r/actions/workflows/7/dispatches", "", status = 204)

        github.trigger(build, "main", mapOf(CiInput("tests", InputType.BOOLEAN) to "true", CiInput("note") to ""))

        assertEquals(JsonParser.parseString("""{"ref":"main","inputs":{"tests":"true"}}"""), JsonParser.parseString(calls.single().body))
        assertEquals("Bearer test-token", calls.single().authorization)
    }

    @Test
    fun `offers the default branch first`() = runBlocking {
        for ((client, base, path) in listOf(Triple(github, "/repos/o/r", "/branches"), Triple(gitlab, "/api/v4/projects/group%2Fapp", "/repository/branches"))) {
            answer(base, """{"default_branch":"main"}""")
            answer("$base$path?per_page=100", """[{"name":"a"},{"name":"main"}]""")
            assertEquals(listOf("main", "a"), client.branches())
        }
    }

    @Test
    fun `filters history on the server`() = runBlocking {
        answer(
            "/repos/o/r/actions/workflows/7/runs?per_page=50&page=2&branch=a%2Fb&status=failure",
            """{"workflow_runs":[{"id":5,"run_number":2,"display_title":"Fix","name":"Build","workflow_id":7,"head_branch":"a/b","event":"push",
               "actor":{"login":"me"},"status":"completed","conclusion":"timed_out","run_started_at":"2026-01-01T10:00:00Z","html_url":"x"}]}""",
        )

        val run = github.runs(RunFilter(build, "a/b", CiStatus.FAILED), 2).single()

        assertEquals(listOf("Fix", "7", "push by me", CiStatus.FAILED), listOf(run.title, run.workflowId, run.trigger, run.status))
    }

    @Test
    fun `the token does not follow a redirect to another host`() = runBlocking {
        answer("/away", "http://localhost:${server.address.port}/target", status = 302)
        answer("/target", "ok")

        assertEquals("ok", http.text("$url/away"))
        assertEquals(listOf("Bearer test-token", null), calls.map { it.authorization })
    }

    @Test
    fun `reads a log and explains a missing one`() = runBlocking {
        fun job(id: Long, status: CiStatus) = CiJob(id, "job", status, "", null, null)
        answer("/repos/o/r/actions/jobs/1/logs", "http://localhost:${server.address.port}/blob", status = 302)
        answer("/blob", "the log")
        answer("/api/v4/projects/group%2Fapp/jobs/1/trace", "the trace")

        assertEquals("the log", github.log(job(1, CiStatus.SUCCESS)))
        assertEquals("the trace", gitlab.log(job(1, CiStatus.SUCCESS)))
        val running = assertThrows(CiException::class.java) { runBlocking { github.log(job(2, CiStatus.RUNNING)) } }
        assertEquals("GitHub publishes the log when the job finishes", running.message)
        val skipped = assertThrows(CiException::class.java) { runBlocking { github.log(job(2, CiStatus.SKIPPED)) } }
        assertEquals("This job has no log, or it has already expired", skipped.message)
    }

    @Test
    fun `waits until GitLab has computed the parameters`() = runBlocking {
        answers["/api/graphql"] = ArrayDeque(
            listOf(
                """{"data":{"project":{"ciConfigVariables":null}}}""",
                """{"data":{"project":{"ciConfigVariables":[{"key":"ENV","value":"dev","description":null,"valueOptions":["dev","prod"]}]}}}""",
                """{"data":{"project":{"ciPipelineCreationInputs":[{"name":"n","type":"NUMBER","description":null,"required":false,"default":3,"options":null}]}}}""",
            ).map { 200 to it },
        )

        assertEquals(
            listOf(
                CiInput("n", InputType.NUMBER, default = "3"),
                CiInput("ENV", InputType.CHOICE, default = "dev", options = listOf("dev", "prod"), variable = true),
            ),
            gitlab.form(gitlab.workflows("main").single(), "main").inputs,
        )
    }

    @Test
    fun `an older GitLab without inputs still offers variables`() = runBlocking {
        answers["/api/graphql"] = ArrayDeque(
            listOf(
                """{"data":{"project":{"ciConfigVariables":[]}}}""",
                """{"errors":[{"message":"Field 'ciPipelineCreationInputs' doesn't exist on type 'Project'"}]}""",
            ).map { 200 to it },
        )

        assertEquals(CiForm(emptyList()), gitlab.form(gitlab.workflows("main").single(), "main"))
    }

    @Test
    fun `starts a GitLab pipeline with typed inputs and changed variables`() = runBlocking {
        answer("/api/v4/projects/group%2Fapp/pipeline", "{}")

        gitlab.trigger(
            gitlab.workflows("main").single(), "main",
            mapOf(
                CiInput("n", InputType.NUMBER) to "3",
                CiInput("b", InputType.BOOLEAN) to "false",
                CiInput("l", InputType.ARRAY) to "[1]",
                CiInput("ENV", variable = true, default = "dev") to "prod",
                CiInput("SAME", variable = true, default = "x") to "x",
            ),
        )

        assertEquals(
            JsonParser.parseString("""{"ref":"main","inputs":{"n":3,"b":false,"l":[1]},"variables":[{"key":"ENV","value":"prod"}]}"""),
            JsonParser.parseString(calls.single().body),
        )
    }

    @Test
    fun `explains refusals`() {
        assertEquals("""{"base":["No stages"]} (HTTP 400)""", errorMessage(400, """{"message":{"base":["No stages"]}}"""))
        assertTrue(errorMessage(401, "<html>").contains("Log in again"))
    }
}
