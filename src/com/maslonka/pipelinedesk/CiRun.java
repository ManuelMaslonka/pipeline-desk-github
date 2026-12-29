package com.maslonka.pipelinedesk;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** {@code file} is the workflow it ran at that {@code commit}, both are empty on GitLab. {@code finished} may be null. */
record CiRun(
    long id, long number, String title, String workflowId, String workflow, String branch, String trigger, CiStatus status,
    Instant started, String url, boolean canRerun, String file, String commit, Instant finished
) {
    static final int PAGE_SIZE = 50;

    /** The jobs may be null, without them it is only about right. Null when it did not start or the server does not tell. */
    Duration duration(List<CiJob> jobs, Instant now) {
        if (status == CiStatus.QUEUED) return null;
        Duration exact = jobs == null ? null : CiJob.duration(jobs);
        if (exact != null) return exact;
        Instant end = status.active() ? now : finished;
        return end == null ? null : end.isBefore(started) ? Duration.ZERO : Duration.between(started, end);
    }

    /** A server touches a run again long after it finished, for example when its logs expire. That is not the end of the run. */
    static Instant finished(CiStatus status, Instant started, Instant updated) {
        return status.active() || started == null || updated == null || Duration.between(started, updated).toDays() > 0 ? null : updated;
    }

    /** Puts a fresh first page over the loaded history; runs that left the page range stay, ones that stopped matching go. */
    static List<CiRun> refresh(List<CiRun> loaded, List<CiRun> firstPage) {
        List<CiRun> result = new ArrayList<>(firstPage);
        if (firstPage.size() < PAGE_SIZE) return result;
        long oldest = firstPage.stream().mapToLong(CiRun::id).min().orElseThrow();
        loaded.stream().filter(it -> it.id < oldest).forEach(result::add);
        return result;
    }
}
