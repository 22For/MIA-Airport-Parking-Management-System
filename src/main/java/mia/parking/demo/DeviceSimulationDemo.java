/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.io.IOException;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.DeviceSimulation;
import mia.parking.simulation.SimulatedSpaceSensor;

/** Composition root for A/B integration. Core has no dependency on simulated devices. */
public final class DeviceSimulationDemo {
    private DeviceSimulationDemo() {}

    public static void main(String[] args) throws IOException {
        if (args.length > 2)
            throw new IllegalArgumentException("Usage: DeviceSimulationDemo [airport-json] [pricing-json]");
        Path airport = Path.of(args.length == 0 ? "files/config/airport-config.json" : args[0]);
        Path pricing = Path.of(args.length < 2 ? "files/config/pricing-standard.json" : args[1]);
        run(airport, pricing, System.out::println);
    }

    // Package-private to let integration tests run exactly the same wiring with an isolated layout.
    static EntryParkingService run(Path airport, Path pricingPath, Consumer<String> output) throws IOException {
        Objects.requireNonNull(output, "output");
        PricingConfig pricing = PricingConfig.load(pricingPath);
        AtomicReference<Instant> time = new AtomicReference<>(Instant.parse("2026-11-29T08:00:00Z"));
        Clock clock = demoClock(time, ZoneOffset.UTC);
        EntryParkingService core = new EntryParkingService(AirportLayout.load(airport), clock, pricing,
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        CoreEventRouter router = new CoreEventRouter(core);
        Map<String, SimulatedSpaceSensor> sensors = new LinkedHashMap<>();
        output.accept("A/B demo: " + pricing.schemeId() + ", default=" + pricing.defaultOptionId()
                + ", bays=" + core.dashboard().spaces().size());

        try (DeviceSimulation simulation = new DeviceSimulation(router)) {
            // Core generates the bay IDs. B's sensor uses the exact ID as its location binding.
            for (SpaceView bay : core.dashboard().spaces()) {
                SimulatedSpaceSensor sensor = new SimulatedSpaceSensor("sensor-" + bay.spaceId(), bay.spaceId(), clock, core);
                sensors.put(bay.spaceId(), sensor);
                simulation.register(sensor);
            }
            simulation.startAll();
            verifyDevices(core, sensors, DeviceView.Status.ONLINE);
            output.accept("Devices started: " + sensors.size() + "/" + sensors.size() + " ONLINE (reported to Core)");

            EntryResult entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("AB-DEMO", "US"),
                    "DEMO101", core.halls().get(0), "Demo Air", null, null, false, false));
            SessionView assigned = verifyState(core, entry, OccupancyStatus.RESERVED, SessionStatus.ASSIGNED);
            require(assigned.amountDue().signum() == 0, "Unconfirmed parking must have no charge");
            show(output, "Assigned", core, entry);
            SimulatedSpaceSensor sensor = Objects.requireNonNull(sensors.get(entry.spaceId()), "Assigned sensor");

            Instant arrival = time.updateAndGet(t -> t.plus(Duration.ofMinutes(5)));
            sensor.simulatePresence(entry.sessionId(), true);
            router.verifyNoRejections();
            SessionView parked = verifyState(core, entry, OccupancyStatus.OCCUPIED, SessionStatus.PARKED);
            require(arrival.equals(parked.parkingStartTime()), "Sensor and Core must share the same clock");
            show(output, "B sensor arrival", core, entry);

            Instant departure = time.updateAndGet(t -> t.plus(Duration.ofHours(3)).plus(Duration.ofMinutes(1)));
            sensor.simulatePresence(entry.sessionId(), false);
            router.verifyNoRejections();
            SessionView waiting = verifyState(core, entry, OccupancyStatus.FREE, SessionStatus.AWAITING_EXIT);
            require(departure.equals(waiting.leaveSpaceTime()), "Core must use the sensor departure time");
            require(waiting.exitTime() == null, "Physical exit has not been observed");
            show(output, "B sensor departure (parked PT3H1M)", core, entry);

            time.updateAndGet(t -> t.plus(Duration.ofMinutes(20)));
            SessionView later = verifyState(core, entry, OccupancyStatus.FREE, SessionStatus.AWAITING_EXIT);
            require(later.amountDue().compareTo(waiting.amountDue()) == 0, "Exit travel must not extend parking billing");
            output.accept("After 20 min exit travel: due=" + later.amountDue().toPlainString() + " " + later.currency()
                    + ", status=" + later.status());
            require(router.acceptedCount() == 2, "Expected Core to accept both sensor events");
            output.accept("Events accepted by Core: " + router.acceptedCount()
                    + "; deferred (not handled): " + router.deferredEvents().size());
        }
        verifyDevices(core, sensors, DeviceView.Status.OFFLINE);
        router.verifyNoRejections();
        output.accept("Devices stopped: " + sensors.size() + "/" + sensors.size() + " OFFLINE (reported to Core)");
        output.accept("PASS: A/B sensor wiring and parking lifecycle verified.");
        return core;
    }

    private static void verifyDevices(EntryParkingService core, Map<String, SimulatedSpaceSensor> sensors,
            DeviceView.Status expected) {
        List<DeviceView> reports = core.getDevices();
        require(reports.size() == sensors.size(), "Some device status reports are missing");
        for (DeviceView report : reports) {
            SimulatedSpaceSensor sensor = sensors.get(report.locationId());
            require(sensor != null && sensor.deviceId().equals(report.deviceId())
                    && report.deviceType() == DeviceView.DeviceType.SPACE_SENSOR
                    && report.operationalStatus() == expected, "Invalid sensor status/binding: " + report.deviceId());
        }
    }

    private static SessionView verifyState(EntryParkingService core, EntryResult entry,
            OccupancyStatus occupancy, SessionStatus status) {
        DashboardView snapshot = core.dashboard();
        SpaceView bay = snapshot.spaces().stream().filter(s -> s.spaceId().equals(entry.spaceId())).findFirst().orElseThrow();
        SessionView session = snapshot.activeSessions().stream()
                .filter(s -> s.sessionId().equals(entry.sessionId())).findFirst().orElseThrow();
        require(bay.occupancy() == occupancy && session.status() == status, "Unexpected bay/session state after device event");
        return session;
    }

    private static void show(Consumer<String> output, String label, EntryParkingService core, EntryResult entry) {
        SessionView session = core.findSession(entry.sessionId()).orElseThrow();
        SpaceView bay = core.dashboard().spaces().stream().filter(s -> s.spaceId().equals(entry.spaceId())).findFirst().orElseThrow();
        output.accept(label + ": " + entry.spaceId() + " " + bay.occupancy() + ", session=" + session.status()
                + ", due=" + session.amountDue().toPlainString() + " " + session.currency());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static Clock demoClock(AtomicReference<Instant> time, ZoneId zone) {
        return new Clock() {
            @Override public ZoneId getZone() { return zone; }
            @Override public Clock withZone(ZoneId newZone) { return demoClock(time, Objects.requireNonNull(newZone)); }
            @Override public Instant instant() { return time.get(); }
        };
    }
}
