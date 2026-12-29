package com.maslonka.pipelinedesk;

import com.intellij.execution.process.AnsiEscapeDecoder;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.ui.ConsoleViewContentType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

final class LogRenderer {
    record Span(int start, int end, ConsoleViewContentType type) {}

    record Fold(int start, int end, String title, boolean collapsed) {}

    /** {@code errors} are line numbers, and so are {@code steps}, with -1 for a step that printed nothing. */
    record Rendered(String text, List<Span> spans, List<Fold> folds, List<Integer> errors, int[] steps) {}

    private record Group(int start, boolean collapsed) {}

    private LogRenderer() {}

    static Rendered render(List<LogLine> lines, List<CiStep> steps) {
        StringBuilder text = new StringBuilder();
        List<Span> spans = new ArrayList<>();
        List<Fold> folds = new ArrayList<>();
        List<Integer> errors = new ArrayList<>();
        Deque<Group> open = new ArrayDeque<>();
        AnsiEscapeDecoder decoder = new AnsiEscapeDecoder();
        // The ends of groups are not shown, so they do not count.
        int[] shown = new int[lines.size()];
        int line = 0;
        for (int i = 0; i < lines.size(); i++) {
            LogLine item = lines.get(i);
            shown[i] = line;
            if (item.kind() == LogLine.Kind.GROUP_END) {
                Group group = open.pollLast();
                if (group == null) continue;
                int end = text.length() - 1;
                int title = text.indexOf("\n", group.start());
                // An empty group and one line cannot be folded.
                if (title >= 0 && title < end) folds.add(new Fold(group.start(), end, text.substring(group.start(), title) + " …", group.collapsed()));
                continue;
            }
            int start = text.length();
            if (item.kind() == LogLine.Kind.GROUP) open.addLast(new Group(start, item.collapsed()));
            decoder.escapeText(item.text(), ProcessOutputTypes.STDOUT, (chunk, key) -> {
                int from = text.length();
                text.append(chunk);
                ConsoleViewContentType type = ConsoleViewContentType.getConsoleViewType(key);
                if (type != ConsoleViewContentType.NORMAL_OUTPUT) spans.add(new Span(from, text.length(), type));
            });
            ConsoleViewContentType type = switch (item.kind()) {
                case ERROR -> ConsoleViewContentType.ERROR_OUTPUT;
                case WARNING -> ConsoleViewContentType.LOG_WARNING_OUTPUT;
                case COMMAND -> ConsoleViewContentType.USER_INPUT;
                case GROUP -> ConsoleViewContentType.SYSTEM_OUTPUT;
                default -> null;
            };
            if (type != null && text.length() > start) spans.add(new Span(start, text.length(), type));
            if (item.kind() == LogLine.Kind.ERROR) errors.add(line);
            text.append('\n');
            line++;
        }
        int[] starts = JobLog.stepStarts(lines, steps);
        for (int i = 0; i < starts.length; i++) if (starts[i] >= 0) starts[i] = shown[starts[i]];
        return new Rendered(text.toString(), spans, folds, errors, starts);
    }
}
