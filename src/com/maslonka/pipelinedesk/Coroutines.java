package com.maslonka.pipelinedesk;

import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineStart;
import kotlinx.coroutines.Job;
import kotlinx.coroutines.flow.Flow;

/** The GitHub and GitLab plugins offer their accounts and repositories only to Kotlin coroutines, this is the way there from Java. */
@Service(Service.Level.PROJECT)
final class Coroutines {
    interface Call<T> {
        /** Passes the continuation on to a suspend function and returns what that returned. */
        Object start(Continuation<? super T> continuation) throws Exception;
    }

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

    /** Waits for a suspend function. What it throws comes out as it is, also a checked exception. */
    static <T> T await(Call<T> call) throws Exception {
        return BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (_, continuation) -> {
            try {
                return call.start(continuation);
            } catch (Exception e) {
                throw Coroutines.<RuntimeException>unchecked(e);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static <E extends Exception> E unchecked(Exception e) throws E {
        throw (E) e;
    }
}
