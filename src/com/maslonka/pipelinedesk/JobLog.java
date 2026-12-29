package com.maslonka.pipelinedesk;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class JobLog {
    /** GitLab adds a stream id such as {@code 00O} after the time. */
    private static final Pattern TIME = Pattern.compile("^(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(?:\\.\\d{1,9})?Z) (?:\\d\\d[OE][ +]?)?");
    private static final Pattern SECTION = Pattern.compile("section_(start|end):\\d+:([^\\r\\[\u001b]+)(?:\\[[^]]*])?\\r?(?:\u001b\\[0K)?");
    private static final Pattern ERASE = Pattern.compile("\u001b\\[[0-9;]*[KJ]");
    private static final Pattern MARKER = Pattern.compile("^(?:##)?\\[(group|endgroup|error|warning|command|notice|debug|section)](.*)$");

    private static final Set<String> UNMARKED_STEPS = Set.of("Set up job", "Initialize containers", "Stop containers");

    private JobLog() {}

    /** Turns the raw log of a GitHub or GitLab job into lines without timestamps and control marks; colours stay. */
    static List<LogLine> parse(String raw) {
        List<LogLine> lines = new ArrayList<>();
        String body = (raw.startsWith("\uFEFF") ? raw.substring(1) : raw).stripTrailing();
        // Not lines(), which would also split at the \r inside a line.
        for (String line : body.split("\n", -1)) {
            Matcher stamp = TIME.matcher(line);
            boolean stamped = stamp.find();
            Instant time = stamped ? instant(stamp.group(1)) : null;
            String plain = stamped ? line.substring(stamp.end()) : line;
            List<MatchResult> sections = SECTION.matcher(plain).results().toList();
            // A progress bar rewrites its line, only the last state matters.
            String text = ERASE.matcher(SECTION.matcher(plain).replaceAll("")).replaceAll("").replaceFirst("\r+$", "");
            text = text.substring(text.lastIndexOf('\r') + 1);
            if (!sections.isEmpty()) {
                String started = null;
                for (MatchResult section : sections) {
                    if (section.group(1).equals("end")) lines.add(new LogLine("", LogLine.Kind.GROUP_END, false, null));
                    else started = section.group(2);
                }
                if (started != null) lines.add(new LogLine(text.isBlank() ? started : text, LogLine.Kind.GROUP, false, null));
                else if (!text.isBlank()) lines.add(new LogLine(text, LogLine.Kind.TEXT, false, null));
                continue;
            }
            Matcher marker = MARKER.matcher(text);
            if (!marker.matches()) {
                lines.add(new LogLine(text, LogLine.Kind.TEXT, false, time));
                continue;
            }
            String rest = marker.group(2);
            lines.add(switch (marker.group(1)) {
                case "group" -> new LogLine(rest, LogLine.Kind.GROUP, true, time);
                case "endgroup" -> new LogLine("", LogLine.Kind.GROUP_END, false, null);
                case "error" -> new LogLine(rest, LogLine.Kind.ERROR, false, time);
                case "warning" -> new LogLine(rest, LogLine.Kind.WARNING, false, time);
                case "command" -> new LogLine(rest, LogLine.Kind.COMMAND, false, time);
                default -> new LogLine(rest, LogLine.Kind.TEXT, false, time);
            });
        }
        return lines;
    }

    private static Instant instant(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeException _) {
            // Only looked like a time.
            return null;
        }
    }

    /**
     * The index in {@code lines} where each of the {@code steps} starts, -1 for a step without output. GitHub does not mark
     * steps in the log and gives their times in whole seconds, so steps of the same second are told apart by the line they
     * open with.
     * shortcut: a composite action opens its inner steps with the same line, so a step that starts in the second in which
     * such an action ends can point into it; upgrade when GitHub marks steps in the log.
     */
    static int[] stepStarts(List<LogLine> lines, List<CiStep> steps) {
        int[] starts = new int[steps.size()];
        Arrays.fill(starts, -1);
        int next = 0;
        for (int i = 0; i < starts.length; i++) {
            CiStep step = steps.get(i);
            if (step.started() == null || step.status() == CiStatus.SKIPPED) continue;
            Instant end = step.finished() == null ? Instant.MAX : step.finished().plusSeconds(1);
            boolean post = steps.stream().anyMatch(it -> step.name().equals("Post " + it.name()));
            int first = -1;
            int marked = -1;
            for (int line = next; line < lines.size() && marked < 0; line++) {
                Instant time = lines.get(line).time();
                if (time == null || time.isBefore(step.started()) || !time.isBefore(end)) continue;
                if (first < 0) first = line;
                if (UNMARKED_STEPS.contains(step.name())) break;
                if (opens(lines.get(line), step, post)) marked = line;
            }
            if (marked >= 0) next = marked + 1;
            starts[i] = marked >= 0 ? marked : first;
        }
        return starts;
    }

    private static boolean opens(LogLine line, CiStep step, boolean post) {
        if (post) return line.text().equals("Post job cleanup.");
        if (step.name().equals("Complete job")) return line.text().equals("Cleaning up orphan processes");
        return line.kind() == LogLine.Kind.GROUP && line.text().startsWith("Run ");
    }
}
