package com.maslonka.pipelinedesk;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** The times may be null. GitLab jobs have no steps. {@code after} has the ids of the jobs it waited for, null when that is not known. */
record CiJob(long id, String name, CiStatus status, String url, Instant started, Instant finished, List<CiStep> steps, Set<Long> after) {
    /** Null until all jobs are finished. Taken from the jobs: GitHub touches the run itself again months after it finished. */
    static Duration duration(List<CiJob> jobs) {
        Instant start = jobs.stream().map(CiJob::started).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
        Instant end = jobs.stream().map(CiJob::finished).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
        if (start == null || end == null || jobs.stream().anyMatch(it -> it.status.active())) return null;
        return end.isBefore(start) ? Duration.ZERO : Duration.between(start, end);
    }
}
