package com.maslonka.pipelinedesk;

/** A file a run left behind. {@code file} is the name to save it under; an expired one cannot be downloaded any more. */
record CiArtifact(String name, String file, long size, boolean expired, String url) {}
