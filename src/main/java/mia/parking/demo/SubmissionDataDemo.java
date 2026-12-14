/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.nio.file.Path;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import mia.parking.core.*;
import mia.parking.core.persistence.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.*;

/** Creates an independent classroom installation from validated Core records and simulated observations.
 * Never clears an existing deployment. All receipts represent simulated payments. */
public final class SubmissionDataDemo {
    private SubmissionDataDemo() {}

    public static void main(String[] args) throws Exception {
        if ((args.length != 1 && !(args.length == 2 && args[0].equals("init"))) || !Set.of("init", "verify").contains(args[0]))
            throw new IllegalArgumentException("Usage: SubmissionDataDemo init [empty|normal|busy|peak|warning|suspension|congestion] | verify (MIA_DB_* selects a dedicated database)");
        var store = JdbcCoreStore.fromEnvironment();
        if (args[0].equals("init")) {
            store.createSchema();
            initialize(store, Instant.now(), args.length == 2 ? args[1] : null);
        }
        verify(store, Clock.systemUTC());
    }

    public static void initialize(CoreStore store, Instant installedAt) throws Exception {
        initialize(store, installedAt, null);
    }

    public static void initialize(CoreStore store, Instant installedAt, String profile) throws Exception {
        if (store.load().isPresent()) throw new IllegalStateException("Database already initialized; use verify or a NEW empty database.");
        var snapshot = InitialOperations.load(Path.of("files/config"), installedAt, profile).snapshot();
        EntryParkingService.fromSnapshot(snapshot, Clock.fixed(installedAt, ZoneOffset.UTC));
        store.initialize(snapshot);
    }

    public static void verify(CoreStore store, Clock clock) {
        var core = EntryParkingService.recover(store, clock); // Includes full snapshot consistency validation.
        var saved = store.load().orElseThrow().snapshot();
        require(saved.spaces().size() == 10_000, "Expected 10,000 persisted spaces");
        System.out.println("PASS: MySQL recovery validated | bays=" + saved.spaces().size()
                + " | sessions=" + saved.sessions().size() + " | parking payments=" + saved.payments().size()
                + " | physical exits=" + saved.exits().size() + " | members=" + core.getMembers().size()
                + " | monthly purchases=" + saved.operations().purchases().size());
        System.out.println("Active sessions restored: " + core.dashboard().activeSessions().size() + ". Devices reconnect when simulation starts.");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
