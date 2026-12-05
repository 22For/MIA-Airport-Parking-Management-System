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
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mia-core-monitor"); t.setDaemon(true); return t;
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
        // Do not interrupt an in-flight database COMMIT. The daemon exits after that check completes.
    }
}
