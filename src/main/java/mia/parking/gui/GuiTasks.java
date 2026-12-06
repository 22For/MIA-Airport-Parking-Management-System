/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/** Serializes operator commands off the EDT; close waits without interrupting a database commit. */
final class GuiTasks implements AutoCloseable {
    @FunctionalInterface interface Work<T> { T run() throws Exception; }
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "mia-gui-commands");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();

    /** Start off the EDT and deliver completion on it, without blocking either worker. */
    <T> void submitAsync(Work<CompletionStage<T>> work, Consumer<T> success, Consumer<Exception> failure) {
        submit(work, stage -> stage.whenComplete((result, error) -> SwingUtilities.invokeLater(() -> {
            if (closed.get()) return;
            if (error == null) success.accept(result);
            else failure.accept(unwrap(error));
        })), error -> failure.accept(unwrap(error)));
    }

    private static Exception unwrap(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null)
            error = error.getCause();
        return error instanceof Exception ex ? ex : new RuntimeException(error);
    }

    <T> void submit(Work<T> work, Consumer<T> success, Consumer<Exception> failure) {
        if (closed.get()) return;
        try {
            worker.execute(() -> {
                if (closed.get()) return;
                try {
                    T result = work.run();
                    SwingUtilities.invokeLater(() -> { if (!closed.get()) success.accept(result); });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> { if (!closed.get()) failure.accept(ex); });
                }
            });
        } catch (RejectedExecutionException ex) {
            if (!closed.get()) throw ex;
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        worker.shutdown();
        boolean interrupted = false;
        for (;;) {
            try {
                if (worker.awaitTermination(1, TimeUnit.SECONDS)) break;
            } catch (InterruptedException ex) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
