/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Explicitly owned periodic backup. A failed attempt is visible and retried; archives are never overwritten. */
public final class PeriodicBackup implements AutoCloseable {
    private final CoreStore store;
    private final Path directory;
    private final Clock clock;
    private final Duration interval;
    private final ScheduledExecutorService worker;
    private Instant next;
    // The Swing status view must not wait for a database export to finish.
    private volatile Path lastArchive;
    private volatile Exception failure;
    private boolean closed;

    public PeriodicBackup(CoreStore store, Path directory, Clock clock, Duration interval, Duration polling) {
        this.store = Objects.requireNonNull(store); this.directory = Objects.requireNonNull(directory).toAbsolutePath().normalize();
        this.clock = Objects.requireNonNull(clock); this.interval = Objects.requireNonNull(interval);
        if (interval.isNegative() || interval.isZero() || polling.toMillis() <= 0) throw new IllegalArgumentException("Positive intervals required");
        next = clock.instant();
        worker = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "mia-periodic-backup"); t.setDaemon(true); return t; });
        worker.scheduleWithFixedDelay(this::runIfDue, polling.toMillis(), polling.toMillis(), TimeUnit.MILLISECONDS);
    }
    /** Also callable after advancing a demonstration clock; no real waiting is needed. */
    public synchronized void runIfDue() {
        if (closed || clock.instant().isBefore(next)) return;
        try {
            Path file = directory.resolve("mia-" + clock.instant().toEpochMilli() + "-" + UUID.randomUUID() + ".json");
            CoreBackup.exportTo(store, file, clock);
            lastArchive = file; failure = null; next = clock.instant().plus(interval);
        } catch (Exception ex) { failure = ex; }
    }
    public Optional<Path> lastArchive() { return Optional.ofNullable(lastArchive); }
    public Optional<Exception> failure() { return Optional.ofNullable(failure); }
    @Override public synchronized void close() { closed = true; worker.shutdown(); }
}
