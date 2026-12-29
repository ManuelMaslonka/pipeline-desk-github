package com.maslonka.pipelinedesk;

import java.time.Instant;

/** The times may be null. */
record CiStep(String name, CiStatus status, Instant started, Instant finished) {}
