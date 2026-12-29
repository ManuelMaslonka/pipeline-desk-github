package com.maslonka.pipelinedesk;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

record CiRun(
    long id, long number, String title, String workflowId, String workflow, String branch, String trigger, CiStatus status,
    Instant started, String url, boolean canRerun
) {
    static final int PAGE_SIZE = 50;

    /** Puts a fresh first page over the loaded history; runs that left the page range stay, ones that stopped matching go. */
    static List<CiRun> refresh(List<CiRun> loaded, List<CiRun> firstPage) {
        List<CiRun> result = new ArrayList<>(firstPage);
        if (firstPage.size() < PAGE_SIZE) return result;
        long oldest = firstPage.stream().mapToLong(CiRun::id).min().orElseThrow();
        loaded.stream().filter(it -> it.id < oldest).forEach(result::add);
        return result;
    }
}
