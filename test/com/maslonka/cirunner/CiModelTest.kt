package com.maslonka.cirunner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Duration
import java.time.Instant

class CiModelTest {
    @Test
    fun `a refresh keeps older history and drops runs that stopped matching`() {
        val loaded = (1L..80).map(::run).reversed()
        val firstPage = ((32L..80) + 81L).map(::run).reversed().filter { it.id != 40L } + run(31)

        val merged = loaded.refreshedWith(firstPage)

        assertEquals((81L downTo 1).filter { it != 40L }, merged.map { it.id })
        assertEquals(listOf(5L), loaded.refreshedWith(listOf(run(5))).map { it.id })
        assertEquals(emptyList<CiRun>(), loaded.refreshedWith(emptyList()))
    }

    @Test
    fun `the duration spans all finished jobs`() {
        val start = Instant.parse("2026-01-01T10:00:00Z")
        val jobs = listOf(job(start, start.plusSeconds(60)), job(start.plusSeconds(50), start.plusSeconds(200)))

        assertEquals(Duration.ofSeconds(200), jobs.duration())
        assertNull((jobs + job(start, null, CiStatus.RUNNING)).duration())
        assertNull(emptyList<CiJob>().duration())
    }

    @Test
    fun `sends chosen values and leaves the rest to the server`() {
        val values = mapOf(
            CiInput("blank") to "",
            CiInput("cleared", default = "x") to "",
            CiInput("same", default = "x") to "x",
            CiInput("VAR_SAME", default = "x", variable = true) to "x",
            CiInput("VAR_NEW", default = "x", variable = true) to "y",
        )

        assertEquals(listOf("cleared", "same", "VAR_NEW"), values.toSend().keys.map { it.name })
    }

    @Test
    fun `reads extra variables and reports a broken line`() {
        assertEquals(mapOf("A" to "1=2", "B" to ""), parseVariables("A=1=2\n\n B = \n").mapKeys { it.key.name })
        assertThrows(CiException::class.java) { parseVariables("no value") }
        assertThrows(CiException::class.java) { parseVariables("1A=x") }
    }

    @Test
    fun `validates values before sending them`() {
        assertNotNull(validate(CiInput("a", required = true), ""))
        assertNull(validate(CiInput("a"), ""))
        assertNotNull(validate(CiInput("a", InputType.NUMBER), "ten"))
        assertNull(validate(CiInput("a", InputType.NUMBER), "1.5"))
        assertNotNull(validate(CiInput("a", InputType.ARRAY), "a, b"))
        assertNull(validate(CiInput("a", InputType.ARRAY), "[\"a\"]"))
    }

    @Test
    fun `understands the addresses people copy`() {
        val expected = RepositoryUrl("git.example.com", "group/sub/app")
        for (url in listOf(
            "https://git.example.com/group/sub/app", "https://me@git.example.com/group/sub/app.git/", "git@Git.example.com:group/sub/app.git",
            "ssh://git@git.example.com:2222/group/sub/app.git", "ssh://git@git.example.com/group/sub/app",
        )) assertEquals(url, expected, parseRepositoryUrl(url))
        assertEquals(RepositoryUrl("localhost:8080", "a/b"), parseRepositoryUrl("http://localhost:8080/a/b"))
        for (url in listOf("app", "https://github.com/owner", "https://github.com//app", "")) assertNull(url, parseRepositoryUrl(url))
    }

    private fun run(id: Long) =
        CiRun(id, id, "run", "1", "CI", "main", "push", CiStatus.SUCCESS, Instant.EPOCH, "", true)

    private fun job(start: Instant, end: Instant?, status: CiStatus = CiStatus.SUCCESS) = CiJob(1, "job", status, "", start, end)
}
