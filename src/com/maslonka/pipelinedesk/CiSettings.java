package com.maslonka.pipelinedesk;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import kotlinx.coroutines.flow.MutableStateFlow;
import kotlinx.coroutines.flow.StateFlowKt;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Repositories shown in addition to those the open project was cloned from. */
@Service(Service.Level.PROJECT)
@State(name = "PipelineDesk", storages = @Storage(StoragePathMacros.WORKSPACE_FILE))
final class CiSettings implements PersistentStateComponent<CiSettings.Saved> {
    public static final class Saved {
        public List<String> repositories = new ArrayList<>();
    }

    final MutableStateFlow<List<String>> repositories = StateFlowKt.MutableStateFlow(List.of());

    static CiSettings of(Project project) {
        return project.getService(CiSettings.class);
    }

    List<RepositoryUrl> urls() {
        return repositories.getValue().stream().map(RepositoryUrl::parse).filter(Objects::nonNull).toList();
    }

    @Override
    public Saved getState() {
        Saved saved = new Saved();
        saved.repositories.addAll(repositories.getValue());
        return saved;
    }

    @Override
    public void loadState(@NotNull Saved saved) {
        repositories.setValue(List.copyOf(saved.repositories));
    }
}
