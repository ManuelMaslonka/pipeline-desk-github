package com.maslonka.pipelinedesk;

import java.time.Instant;

/**
 * {@code collapsed} applies to a {@link Kind#GROUP}: GitHub shows its groups closed, GitLab shows its sections open.
 * {@code time} may be null.
 */
record LogLine(String text, Kind kind, boolean collapsed, Instant time) {
    enum Kind { TEXT, COMMAND, WARNING, ERROR, GROUP, GROUP_END }
}
