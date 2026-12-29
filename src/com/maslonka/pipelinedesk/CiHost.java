package com.maslonka.pipelinedesk;

import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import kotlinx.coroutines.flow.Flow;

import java.util.List;

interface CiHost {
    ExtensionPointName<CiHost> EP = ExtensionPointName.create("com.maslonka.pipeline-desk-github.host");

    List<CiRepository> repositories(Project project);

    /** {@link #repositories} has to be asked again when one of these changes. */
    List<Flow<?>> sources(Project project);

    /** Whether the server of a repository from the settings belongs to this host. */
    boolean knows(RepositoryUrl url);
}
