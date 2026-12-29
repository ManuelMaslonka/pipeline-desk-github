package com.maslonka.pipelinedesk;

import java.util.List;

/** {@code note} may be null. */
record CiForm(List<CiInput> inputs, String note) {}
