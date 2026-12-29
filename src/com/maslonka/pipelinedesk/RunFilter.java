package com.maslonka.pipelinedesk;

/** Each part may be null. The server filters, so the history also covers runs that are not loaded yet. */
record RunFilter(CiWorkflow workflow, String branch, CiStatus status) {}
