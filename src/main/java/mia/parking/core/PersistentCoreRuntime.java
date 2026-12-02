/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import mia.parking.core.persistence.*;

/** Composition-owned timers for the shared persistent Core. Close when the desktop application exits. */
public final class PersistentCoreRuntime implements AutoCloseable {
    private final CoreMonitor monitor;
    private final PeriodicBackup backups;
    public PersistentCoreRuntime(EntryParkingService core, CoreStore store, Clock clock, Path backupDirectory, Duration backupInterval) {
        Objects.requireNonNull(core);
        backups = new PeriodicBackup(store, backupDirectory, clock, backupInterval, Duration.ofSeconds(1));
        monitor = new CoreMonitor(core, Duration.ofSeconds(1));
    }
    public PeriodicBackup backups() { return backups; }
    public Optional<RuntimeException> monitorFailure() { return monitor.failure(); }
    @Override public void close() { monitor.close(); backups.close(); }
}
