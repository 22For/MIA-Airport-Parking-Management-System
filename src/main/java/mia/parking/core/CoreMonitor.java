/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.*;

/** Composition owns this resource. A storage failure stops the monitor and requires Core recovery. */
public final class CoreMonitor implements AutoCloseable {
    private volatile Thread workerThread;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mia-core-monitor"); t.setDaemon(true); workerThread = t; return t;
    });
    private volatile RuntimeException failure;
    public CoreMonitor(EntryParkingService core, Duration interval) {
        Objects.requireNonNull(core); Objects.requireNonNull(interval);
        long delay = interval.toMillis();
        if (delay <= 0) throw new IllegalArgumentException("Monitor interval must be at least one millisecond");
        worker.scheduleWithFixedDelay(() -> {
            try { core.checkTimeouts(); }
            catch (RuntimeException ex) { failure = ex; worker.shutdown(); }
        }, 0, delay, TimeUnit.MILLISECONDS);
    }
    public Optional<RuntimeException> failure() { return Optional.ofNullable(failure); }
    @Override public void close() {
        worker.shutdown();
        // Composition closes this resource off the UI thread. A commit must finish before exit.
        if (Thread.currentThread() == workerThread) return;
        boolean interrupted = false;
        try {
            while (!worker.isTerminated()) {
                try { worker.awaitTermination(1, TimeUnit.SECONDS); }
                catch (InterruptedException ex) { interrupted = true; }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
