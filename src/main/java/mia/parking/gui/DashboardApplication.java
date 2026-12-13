/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import mia.parking.core.*;
import mia.parking.core.persistence.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.demo.FlightScheduleDemo;
import mia.parking.simulation.TrafficSimulationRuntime;

/** GUI composition only. Core and Devices keep their existing shared contracts. */
final class DashboardApplication implements AutoCloseable {
    record Files(Path airport, Path pricing, Path scenario, boolean builtInDemo) {
        Files(Path airport, Path pricing, Path scenario) {
            this(airport, pricing, scenario, false);
        }

        static Files parse(String[] args) {
            if (args.length > 3) throw new IllegalArgumentException(
                    "Usage: ParkingDashboardApp [airport-json] [pricing-json] [traffic-json]");
            return new Files(
                    Path.of(args.length > 0 ? args[0] : "files/config/airport-10000.json"),
                    Path.of(args.length > 1 ? args[1] : "files/config/pricing-operations.json"),
                    Path.of(args.length > 2 ? args[2] : "files/config/traffic-scenario.json"), args.length == 0);
        }
    }

    final EntryParkingService core;
    final SimulationClock clock;
    final TrafficSimulationRuntime traffic;
    final AutoCloseable monitor;
    final String storageDescription;

    private DashboardApplication(EntryParkingService core, SimulationClock clock,
            TrafficSimulationRuntime traffic, AutoCloseable monitor, String storageDescription) {
        this.core = core; this.clock = clock; this.traffic = traffic;
        this.monitor = monitor; this.storageDescription = storageDescription;
    }

    static DashboardApplication open(Files files, SimulationClock clock, CoreStore store, Path backups) throws Exception {
        EntryParkingService core;
        AutoCloseable monitor = null;
        TrafficSimulationRuntime traffic = null;
        try {
            Supplier<Optional<RuntimeException>> failure;
            List<mia.parking.domain.ParkingSession> sessions = List.of();
            if (store == null) {
                var layout = AirportLayout.load(files.airport());
                if (files.builtInDemo() && !layout.operations().flights().isEmpty())
                    layout = layout.withInitialFlights(FlightScheduleDemo.upcomingSample(layout.operations().flights(), clock.instant()));
                core = new EntryParkingService(layout, clock,
                        PricingConfig.load(files.pricing()), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
                CoreMonitor memoryMonitor = new CoreMonitor(core, Duration.ofMillis(250));
                monitor = memoryMonitor;
                failure = memoryMonitor::failure;
            } else {
                ParkingSnapshot snapshot = store.load().orElseThrow(() ->
                        new PersistenceException("No deployment exists. Initialize the database with RecoveryDemo first.")).snapshot();
                // Accelerated demos can contain observations later than wall time after a restart.
                sessions = snapshot.sessions();
                clock.setVirtualStart(latestObservation(snapshot, clock.instant()));
                core = EntryParkingService.recover(store, clock);
                PersistentCoreRuntime persistent = new PersistentCoreRuntime(core, store, clock, backups, Duration.ofMinutes(5));
                monitor = persistent;
                failure = persistent::monitorFailure;
            }
            String db = Objects.toString(System.getenv("MIA_DB_URL"), "local");
            var deployment = UUID.nameUUIDFromBytes(db.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            // Keep the compact plan for older deployments that only define H1 and H2.
            Path scenario = files.scenario();
            if (files.builtInDemo() && core.halls().stream().map(h -> h.id()).toList()
                    .containsAll(List.of("H1", "H2", "H3", "H4", "H5", "H6")))
                scenario = scenario.resolveSibling("traffic-showcase.json");
            traffic = new TrafficSimulationRuntime(core, clock, scenario, failure, System.out::println,
                    store == null ? null : backups.resolve("journeys").resolve(deployment.toString()), sessions);
            return new DashboardApplication(core, clock, traffic, monitor,
                    store == null ? "In memory · configuration files" : "MySQL · recovered deployment");
        } catch (Exception ex) {
            if (traffic != null) try { traffic.close(); } catch (Exception close) { ex.addSuppressed(close); }
            if (monitor != null) try { monitor.close(); } catch (Exception close) { ex.addSuppressed(close); }
            throw ex;
        }
    }

    static Instant latestObservation(ParkingSnapshot snapshot, Instant now) {
        List<Instant> observed = new ArrayList<>();
        observed.add(now);
        snapshot.spaces().forEach(s -> observed.add(s.updatedAt()));
        snapshot.sessions().forEach(s -> {
            observed.add(s.entryTime()); observed.add(s.parkingStartTime());
            observed.add(s.leaveSpaceTime()); observed.add(s.exitTime());
        });
        snapshot.events().forEach(e -> observed.add(e.occurredAt()));
        snapshot.payments().forEach(p -> observed.add(p.attemptedAt()));
        snapshot.operations().alerts().forEach(a -> { observed.add(a.raisedAt()); observed.add(a.resolvedAt()); });
        snapshot.operations().updates().forEach(u -> observed.add(u.occurredAt()));
        snapshot.operations().purchases().forEach(p -> observed.add(p.occurredAt()));
        snapshot.operations().journal().forEach(r -> observed.add(r.at()));
        return observed.stream().filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(now);
    }

    @Override public void close() throws Exception {
        try { traffic.close(); } finally { monitor.close(); }
    }
}
