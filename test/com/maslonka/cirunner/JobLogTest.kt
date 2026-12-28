package com.maslonka.cirunner

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class JobLogTest {
    @Test
    fun `cleans a GitHub log`() {
        val time = "2026-12-25T13:27:33.8936513Z "
        val raw = "\uFEFF$time##[group]Run tests\n$time[command]/usr/bin/git version\n$time\u001b[32mok\u001b[0m\n$time##[endgroup]\n" +
            "$time##[warning]Old action\n$time##[error]Process failed\n$time[main] INFO started\n\n$time done\n"

        assertEquals(
            listOf(
                LogLine("Run tests", LogKind.GROUP, collapsed = true),
                LogLine("/usr/bin/git version", LogKind.COMMAND),
                LogLine("\u001b[32mok\u001b[0m"),
                LogLine("", LogKind.GROUP_END),
                LogLine("Old action", LogKind.WARNING),
                LogLine("Process failed", LogKind.ERROR),
                LogLine("[main] INFO started"),
                LogLine(""),
                LogLine(" done"),
            ),
            parseLog(raw).map { it.copy(time = null) },
        )
    }

    @Test
    fun `cleans a GitLab log`() {
        val raw = "\u001b[0KRunning with gitlab-runner\u001b[0;m\n" +
            "section_start:1560896352:prepare_script[collapsed=true]\r\u001b[0K\u001b[36mPreparing\u001b[0;m\n" +
            "10%\r50%\r100%\r\n" +
            "section_end:1560896353:prepare_script\r\u001b[0Ksection_start:1560896353:build\r\u001b[0K\n" +
            "2026-12-25T10:20:39.739000Z 00O make\n" +
            "section_end:1560896354:build\r\u001b[0K\n"

        assertEquals(
            listOf(
                LogLine("Running with gitlab-runner\u001b[0;m"),
                LogLine("\u001b[36mPreparing\u001b[0;m", LogKind.GROUP),
                LogLine("100%"),
                LogLine("", LogKind.GROUP_END),
                LogLine("build", LogKind.GROUP),
                LogLine("make"),
                LogLine("", LogKind.GROUP_END),
            ),
            parseLog(raw).map { it.copy(time = null) },
        )
    }

    @Test
    fun `finds the steps of a GitHub log`() {
        fun step(name: String, from: Int, to: Int, status: CiStatus = CiStatus.SUCCESS) =
            CiStep(name, status, Instant.parse("2026-12-25T13:27:${from}Z"), Instant.parse("2026-12-25T13:27:${to}Z"))
        val lines = parseLog(
            """
            2026-12-25T13:27:33.1Z Current runner version
            2026-12-25T13:27:37.1Z ##[group]Run actions/checkout@v4
            2026-12-25T13:27:37.2Z ##[endgroup]
            2026-12-25T13:27:39.1Z last line of the checkout
            2026-12-25T13:27:39.2Z ##[group]Run docker/login-action@v3
            2026-12-25T13:27:39.3Z ##[group]Run docker/setup-buildx-action@v3
            a line without a time
            2026-12-25T13:27:41.1Z ##[group]Run ./comment.sh
            2026-12-25T13:27:42.1Z Post job cleanup.
            2026-12-25T13:27:42.2Z Post job cleanup.
            2026-12-25T13:27:42.3Z Cleaning up orphan processes
            """.trimIndent(),
        )
        val steps = listOf(
            step("Set up job", 33, 37),
            step("Checkout", 37, 39),
            step("Login", 39, 39),
            step("Buildx", 39, 41),
            step("Not needed", 41, 41, CiStatus.SKIPPED),
            step("Post a comment", 41, 42),
            step("Post Buildx", 42, 42),
            step("Post Checkout", 42, 42),
            step("Complete job", 42, 42),
            CiStep("Waiting", CiStatus.QUEUED),
        )

        assertEquals(listOf(0, 1, 4, 5, null, 7, 8, 9, 10, null), stepStarts(lines, steps))
    }
}
