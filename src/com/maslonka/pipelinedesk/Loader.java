package com.maslonka.pipelinedesk;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Loads one thing in the background, possibly again and again, and hands the answer over on the UI thread.
 * A new start or {@link #cancel} drops the answer of the last one. Only for the UI thread.
 */
final class Loader {
    interface Call<T> {
        T get() throws CiException;
    }

    private static final Logger LOG = Logger.getInstance(Loader.class);

    private final Project project;
    private final ModalityState modality;
    private Future<?> task;
    private int round;
    private boolean active;

    Loader(Project project) {
        this(project, ModalityState.nonModal());
    }

    Loader(Project project, ModalityState modality) {
        this.project = project;
        this.modality = modality;
    }

    /** Whether an answer is still awaited. */
    boolean active() {
        return active;
    }

    <T> void load(Call<T> call, Consumer<? super T> done, Consumer<CiException> failed) {
        cancel();
        active = true;
        int mine = round;
        task = AppExecutorUtil.getAppExecutorService().submit(() -> {
            try {
                T result = call.get();
                hand(mine, () -> done.accept(result));
            } catch (CiException e) {
                hand(mine, () -> failed.accept(e));
            } catch (CancellationException e) {
                hand(mine, () -> failed.accept(new CiException("The request was cancelled", e)));
            } catch (RuntimeException e) {
                LOG.error(e);
                hand(mine, () -> failed.accept(new CiException("The server sent an answer this plugin does not understand.", e)));
            }
        });
    }

    /** Runs {@code next} later, unless something else starts before that. */
    void after(int millis, Runnable next) {
        int mine = round;
        task = AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> hand(mine, next), millis, TimeUnit.MILLISECONDS);
    }

    void cancel() {
        round++;
        active = false;
        if (task != null) task.cancel(true);
    }

    private void hand(int mine, Runnable result) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (mine != round) return;
            active = false;
            result.run();
        }, modality, project.getDisposed());
    }
}
