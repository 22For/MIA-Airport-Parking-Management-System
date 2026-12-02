/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.io.IOException;
import java.math.BigDecimal;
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
import mia.parking.simulation.SimulatedExitSensor;
import mia.parking.simulation.SimulatedGateDevice;
import mia.parking.simulation.SimulatedSpaceSensor;

/** Composition root for A/B integration. Core has no dependency on simulated devices. */
public final class DeviceSimulationDemo {
    private static final String RULE = "----------------------------------------------------------------------";

    private DeviceSimulationDemo() {}

    public static void main(String[] args) throws IOException {
        if (args.length > 3)
            throw new IllegalArgumentException("Usage: DeviceSimulationDemo [airport-json] [pricing-json] [exit-gate-id]");
        Path airport = Path.of(args.length == 0 ? "files/config/airport-config.json" : args[0]);
        List<Path> pricingFiles = args.length < 2
                ? List.of(Path.of("files/config/pricing-standard.json"), Path.of("files/config/pricing-flexible.json"))
                : List.of(Path.of(args[1]));
        Optional<String> requestedExitGate = args.length == 3 ? Optional.of(args[2]) : Optional.empty();
        Consumer<String> output = System.out::println;
        heading(output, "MIA PARKING | A/B DEVICE DEMO");
        output.accept("  Scenario: 5 min to bay -> park 3 h 1 min -> 20 min after leaving");
        output.accept("  Simulated time advances immediately; no real waiting.");
        output.accept("  Each configuration starts with its own fresh Core and devices.");

        List<EntryParkingService> results = new ArrayList<>();
        for (int i = 0; i < pricingFiles.size(); i++) {
            output.accept("");
            output.accept("  RUN " + (i + 1) + " / " + pricingFiles.size());
            results.add(run(airport, pricingFiles.get(i), requestedExitGate, output));
        }
        heading(output, results.size() > 1 ? "PRICE COMPARISON | Same parking: 3 h 1 min" : "PRICE RESULT | Parking: 3 h 1 min");
        output.accept(String.format("  %-26s %-10s %16s", "Pricing file", "Package", "Amount due"));
        output.accept("  " + RULE.substring(2));
        for (int i = 0; i < results.size(); i++) {
            EntryParkingService core = results.get(i);
            SessionView session = core.dashboard().activeSessions().getFirst();
            output.accept(String.format("  %-26s %-10s %16s", pricingFiles.get(i).getFileName(),
                    core.pricingCatalog().orElseThrow().defaultOptionId(), money(session.amountDue(), session.currency())));
        }
        output.accept("");
        if (results.size() > 1) output.accept("  Same program and parking journey; different pricing JSON.");
        output.accept("  Amounts are parking fees due, not payments received.");
        output.accept("  Physical exit is still awaiting confirmation (AWAITING_EXIT).");
        output.accept("  PASS: All displayed journeys completed their checks.");
        output.accept(RULE);
    }

    // Package-private to let integration tests run exactly the same wiring with an isolated layout.
    static EntryParkingService run(Path airport, Path pricingPath, Consumer<String> output) throws IOException {
        return run(airport, pricingPath, Optional.empty(), output);
    }

    static EntryParkingService run(Path airport, Path pricingPath, Optional<String> requestedExitGate,
            Consumer<String> output) throws IOException {
        Objects.requireNonNull(output, "output");
        PricingConfig pricing = PricingConfig.load(pricingPath);
        AtomicReference<Instant> time = new AtomicReference<>(Instant.parse("2026-11-29T08:00:00Z"));
        Clock clock = demoClock(time, ZoneOffset.UTC);
        EntryParkingService core = new EntryParkingService(AirportLayout.load(airport), clock, pricing,
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        List<String> gateIds = core.getGateIds();
        String exitGateId = requestedExitGate.orElseGet(gateIds::getFirst);
        if (!gateIds.contains(exitGateId))
            throw new IllegalArgumentException("Unknown exit gate ID: " + exitGateId + ". Configured gates: " + gateIds);
        CoreEventRouter router = new CoreEventRouter(core);
        Map<String, SimulatedSpaceSensor> sensors = new LinkedHashMap<>();
        Map<String, DeviceBinding> bindings = new LinkedHashMap<>();
        heading(output, pricing.schemeId());
        output.accept("  File     : " + pricingPath);
        output.accept("  Package  : " + pricing.defaultOptionId() + " / " + durationText(pricing.defaultOption().duration())
                + " / " + money(pricing.defaultOption().price(), pricing.currency()));
        output.accept("  Overtime : " + money(pricing.billing().overtime().feePerUnit(), pricing.currency()) + " per started hour");
        output.accept("  Layout   : " + core.dashboard().spaces().size() + " bays");

        try (DeviceSimulation simulation = new DeviceSimulation(router)) {
            // Core generates the bay IDs. B's sensor uses the exact ID as its location binding.
            for (SpaceView bay : core.dashboard().spaces()) {
                SimulatedSpaceSensor sensor = new SimulatedSpaceSensor("sensor-" + bay.spaceId(), bay.spaceId(), clock, core);
                sensors.put(bay.spaceId(), sensor);
                simulation.register(sensor);
                bindings.put(sensor.deviceId(), new DeviceBinding(DeviceView.DeviceType.SPACE_SENSOR, bay.spaceId()));
            }
            for (String gateId : gateIds) {
                SimulatedGateDevice gate = new SimulatedGateDevice("gate-" + gateId, gateId, clock, core);
                simulation.register(gate);
                bindings.put(gate.deviceId(), new DeviceBinding(DeviceView.DeviceType.GATE, gateId));
            }
            SimulatedExitSensor exitSensor = new SimulatedExitSensor("exit-" + exitGateId, exitGateId, clock, core);
            simulation.register(exitSensor);
            bindings.put(exitSensor.deviceId(), new DeviceBinding(DeviceView.DeviceType.EXIT_SENSOR, exitGateId));
            simulation.startAll();
            verifyDevices(core, bindings, DeviceView.Status.ONLINE);
            step(output, "1", "Start devices");
            output.accept("  Gates: " + String.join(", ", gateIds));
            output.accept("  Exit sensor: " + exitSensor.deviceId() + " at " + exitGateId);
            output.accept("  Devices: " + bindings.size() + "/" + bindings.size() + " ONLINE (reported to Core)");

            EntryResult entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("AB-DEMO", "US"),
                    "DEMO101", core.halls().get(0), "Demo Air", null, null, false, false));
            SessionView assigned = verifyState(core, entry, OccupancyStatus.RESERVED, SessionStatus.ASSIGNED);
            require(assigned.amountDue().signum() == 0, "Unconfirmed parking must have no charge");
            step(output, "2", "Parking journey | Bay " + entry.spaceId());
            output.accept("  Entrance-to-bay travel: 5 min (excluded from parking fees)");
            output.accept(String.format("  %-14s %-11s %-15s %14s", "Stage", "Bay", "Session", "Amount due"));
            output.accept("  " + RULE.substring(2));
            show(output, "Assigned", core, entry);
            SimulatedSpaceSensor sensor = Objects.requireNonNull(sensors.get(entry.spaceId()), "Assigned sensor");

            Instant arrival = time.updateAndGet(t -> t.plus(Duration.ofMinutes(5)));
            sensor.simulatePresence(entry.sessionId(), true);
            router.verifyNoRejections();
            SessionView parked = verifyState(core, entry, OccupancyStatus.OCCUPIED, SessionStatus.PARKED);
            require(arrival.equals(parked.parkingStartTime()), "Sensor and Core must share the same clock");
            show(output, "B: arrived", core, entry);

            Instant departure = time.updateAndGet(t -> t.plus(Duration.ofHours(3)).plus(Duration.ofMinutes(1)));
            sensor.simulatePresence(entry.sessionId(), false);
            router.verifyNoRejections();
            SessionView waiting = verifyState(core, entry, OccupancyStatus.FREE, SessionStatus.AWAITING_EXIT);
            require(departure.equals(waiting.leaveSpaceTime()), "Core must use the sensor departure time");
            require(waiting.exitTime() == null, "Physical exit has not been observed");
            show(output, "B: left bay", core, entry);
            showCharge(output, pricing, waiting);

            time.updateAndGet(t -> t.plus(Duration.ofMinutes(20)));
            SessionView later = verifyState(core, entry, OccupancyStatus.FREE, SessionStatus.AWAITING_EXIT);
            require(later.amountDue().compareTo(waiting.amountDue()) == 0, "Exit travel must not extend parking billing");
            step(output, "4", "20 min after leaving the bay");
            output.accept("  Amount due: " + money(later.amountDue(), later.currency()) + " (unchanged)");
            output.accept("  Session   : " + later.status() + " (physical exit not confirmed)");
            require(router.acceptedCount() == 2, "Expected Core to accept both sensor events");
        }
        verifyDevices(core, bindings, DeviceView.Status.OFFLINE);
        router.verifyNoRejections();
        step(output, "5", "Finish checks and stop devices");
        output.accept("  Devices: " + bindings.size() + "/" + bindings.size() + " OFFLINE (normal shutdown)");
        output.accept("  Events accepted by Core: " + router.acceptedCount()
                + "; deferred (not handled): " + router.deferredEvents().size());
        output.accept("PASS: A/B device wiring and parking lifecycle verified.");
        return core;
    }

    private static void verifyDevices(EntryParkingService core, Map<String, DeviceBinding> bindings,
            DeviceView.Status expected) {
        List<DeviceView> reports = core.getDevices();
        require(reports.size() == bindings.size(), "Unexpected number of device status reports");
        for (DeviceView report : reports) {
            DeviceBinding binding = bindings.get(report.deviceId());
            require(binding != null && report.deviceType() == binding.type()
                    && report.locationId().equals(binding.locationId())
                    && report.operationalStatus() == expected, "Invalid device status/binding: " + report.deviceId());
        }
    }

    private record DeviceBinding(DeviceView.DeviceType type, String locationId) {}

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
        output.accept(String.format("  %-14s %-11s %-15s %14s", label, bay.occupancy(), session.status(),
                money(session.amountDue(), session.currency())));
    }

    private static void showCharge(Consumer<String> output, PricingConfig pricing, SessionView session) {
        Duration parked = Duration.between(session.parkingStartTime(), session.leaveSpaceTime());
        Duration extra = parked.minus(pricing.defaultOption().duration());
        if (extra.isNegative()) extra = Duration.ZERO;
        long startedHours = extra.toHours();
        if (!extra.minusHours(startedHours).isZero()) startedHours++;
        step(output, "3", "Parking charge | " + durationText(parked));
        output.accept("  Extra time: " + durationText(extra) + " -> " + startedHours + " started hour(s)");
        // Show the loaded rules, but always take the actual total from Core's quote.
        output.accept("  Calculation: " + money(pricing.defaultOption().price(), pricing.currency())
                + " + " + startedHours + " x " + money(pricing.billing().overtime().feePerUnit(), pricing.currency()));
        output.accept("  TOTAL DUE  : " + money(session.amountDue(), session.currency()));
    }

    private static String money(BigDecimal amount, Currency currency) {
        return currency + " " + amount.toPlainString();
    }

    private static String durationText(Duration duration) {
        List<String> parts = new ArrayList<>();
        if (duration.toHours() > 0) parts.add(duration.toHours() + " h");
        if (duration.toMinutesPart() > 0) parts.add(duration.toMinutesPart() + " min");
        if (duration.toSecondsPart() > 0) parts.add(duration.toSecondsPart() + " s");
        return parts.isEmpty() ? "0 min" : String.join(" ", parts);
    }

    private static void heading(Consumer<String> output, String title) {
        output.accept("");
        output.accept(RULE);
        output.accept("  " + title);
        output.accept(RULE);
    }

    private static void step(Consumer<String> output, String number, String title) {
        output.accept("");
        output.accept("  [" + number + "] " + title);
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
