package com.maslonka.pipelinedesk;

import java.util.List;
import java.util.Map;

/** Every call waits for the server, so none may be made on the UI thread. */
interface CiClient {
    boolean acceptsVariables();

    /** The default branch comes first. */
    List<String> branches() throws CiException;

    /** {@code branch} is the one checked out in the IDE, empty when nothing is pushed. */
    List<CiWorkflow> workflows(String branch) throws CiException;

    CiForm form(CiWorkflow workflow, String ref) throws CiException;

    void trigger(CiWorkflow workflow, String ref, Map<CiInput, String> values) throws CiException;

    List<CiRun> runs(RunFilter filter, int page) throws CiException;

    List<CiJob> jobs(CiRun run) throws CiException;

    String log(CiJob job) throws CiException;

    void cancel(CiRun run) throws CiException;

    void rerun(CiRun run) throws CiException;
}
