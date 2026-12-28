package com.maslonka.cirunner

import java.time.Instant

enum class LogKind { TEXT, COMMAND, WARNING, ERROR, GROUP, GROUP_END }

/** [collapsed] applies to a [LogKind.GROUP]: GitHub shows its groups closed, GitLab shows its sections open. */
data class LogLine(val text: String, val kind: LogKind = LogKind.TEXT, val collapsed: Boolean = false, val time: Instant? = null)

private const val ESC = '\u001b'

/** GitLab adds a stream id such as `00O` after the time. */
private val TIME = Regex("^(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(?:\\.\\d{1,9})?Z) (?:\\d\\d[OE][ +]?)?")
private val SECTION = Regex("section_(start|end):\\d+:([^\\r\\[$ESC]+)(?:\\[[^]]*])?\\r?(?:$ESC\\[0K)?")
private val ERASE = Regex("$ESC\\[[0-9;]*[KJ]")
private val MARKER = Regex("^(?:##)?\\[(group|endgroup|error|warning|command|notice|debug|section)](.*)$")

/** Turns the raw log of a GitHub or GitLab job into lines without timestamps and control marks; colours stay. */
fun parseLog(raw: String): List<LogLine> = buildList {
    // Not lineSequence(), which would also split at the \r inside a line.
    for (line in raw.removePrefix("\uFEFF").trimEnd().split('\n')) {
        val stamp = TIME.find(line)
        val time = stamp?.let { runCatching { Instant.parse(it.groupValues[1]) }.getOrNull() }
        val plain = line.substring(stamp?.value?.length ?: 0)
        val sections = SECTION.findAll(plain).toList()
        // A progress bar rewrites its line, only the last state matters.
        val text = ERASE.replace(SECTION.replace(plain, ""), "").trimEnd('\r').substringAfterLast('\r')
        if (sections.isNotEmpty()) {
            sections.filter { it.groupValues[1] == "end" }.forEach { _ -> add(LogLine("", LogKind.GROUP_END)) }
            val start = sections.lastOrNull { it.groupValues[1] == "start" }
            if (start != null) add(LogLine(text.ifBlank { start.groupValues[2] }, LogKind.GROUP)) else if (text.isNotBlank()) add(LogLine(text))
            continue
        }
        val marker = MARKER.matchEntire(text)
        val rest = marker?.groupValues?.get(2).orEmpty()
        when (marker?.groupValues?.get(1)) {
            "group" -> add(LogLine(rest, LogKind.GROUP, collapsed = true, time = time))
            "endgroup" -> add(LogLine("", LogKind.GROUP_END))
            "error" -> add(LogLine(rest, LogKind.ERROR, time = time))
            "warning" -> add(LogLine(rest, LogKind.WARNING, time = time))
            "command" -> add(LogLine(rest, LogKind.COMMAND, time = time))
            null -> add(LogLine(text, time = time))
            else -> add(LogLine(rest, time = time))
        }
    }
}

private val UNMARKED_STEPS = setOf("Set up job", "Initialize containers", "Stop containers")

/**
 * The index in [lines] where each of the [steps] starts, null for a step without output. GitHub does not mark steps in
 * the log and gives their times in whole seconds, so steps of the same second are told apart by the line they open with.
 * shortcut: a composite action opens its inner steps with the same line, so a step that starts in the second in which
 * such an action ends can point into it; upgrade when GitHub marks steps in the log.
 */
fun stepStarts(lines: List<LogLine>, steps: List<CiStep>): List<Int?> {
    var next = 0
    return steps.map { step ->
        val started = step.started
        if (started == null || step.status == CiStatus.SKIPPED) return@map null
        val end = step.finished?.plusSeconds(1) ?: Instant.MAX
        val isPost = steps.any { step.name == "Post ${it.name}" }
        fun opens(line: LogLine) = when {
            isPost -> line.text == "Post job cleanup."
            step.name == "Complete job" -> line.text == "Cleaning up orphan processes"
            else -> line.kind == LogKind.GROUP && line.text.startsWith("Run ")
        }
        val during = (next..<lines.size).asSequence().filter { i -> lines[i].time?.let { it >= started && it < end } == true }
        val marked = if (step.name in UNMARKED_STEPS) null else during.firstOrNull { opens(lines[it]) }
        if (marked != null) next = marked + 1
        marked ?: during.firstOrNull()
    }
}
