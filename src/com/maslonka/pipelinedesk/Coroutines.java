package com.maslonka.pipelinedesk;

import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import kotlin.Unit;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineStart;
import kotlinx.coroutines.Job;
import kotlinx.coroutines.flow.Flow;

/** The GitHub and GitLab plugins tell about repositories only through Kotlin coroutines, this is the way there from Java. */
@Service(Service.Level.PROJECT)
final class Coroutines {
    private final CoroutineScope scope;

    @SuppressWarnings("unused") // The platform creates it with the scope of the project.
    Coroutines(CoroutineScope scope) {
        this.scope = scope;
    }

    /** Calls {@code changed} in the background now and after each change, until the returned job is cancelled. */
    static <T> Job watch(Project project, Flow<T> flow, Runnable changed) {
        return BuildersKt.launch(project.getService(Coroutines.class).scope, EmptyCoroutineContext.INSTANCE, CoroutineStart.DEFAULT,
            (_, continuation) -> flow.collect((_, _) -> {
                changed.run();
                return Unit.INSTANCE;
            }, continuation));
    }
}
