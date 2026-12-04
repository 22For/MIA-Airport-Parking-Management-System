/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.ErrorCode;
import mia.parking.domain.Hall;
import mia.parking.domain.OccupancyStatus;
import mia.parking.domain.OperationalStatus;
import mia.parking.domain.PaymentMethod;
import mia.parking.domain.PaymentStatus;
import mia.parking.domain.SessionStatus;
import mia.parking.domain.Vehicle;
import mia.parking.dto.AlertView;
import mia.parking.dto.EntryRequest;
import mia.parking.dto.EntryResult;
import mia.parking.dto.PaymentRequest;
import mia.parking.dto.SessionView;
import mia.parking.service.ParkingException;
import mia.parking.simulation.DeviceSimulation;
import mia.parking.simulation.SimulatedEntryTerminal;
import mia.parking.simulation.SimulatedExitSensor;
import mia.parking.simulation.SimulatedGateDevice;

/** Plays overlapping visitor journeys and injected device faults through the live Core and simulated devices. */
public final class TrafficSimulationDemo {
    private record Visit(TrafficScenario.Flow flow, Vehicle vehicle, EntryResult entry) {}

    private final OperationsDemoClock clock = new OperationsDemoClock();
    private final Instant start = clock.instant();
    private final Map<String, BayDevices> bays = new HashMap<>();
    private final Map<String, Instant> repairTimes = new HashMap<>();
    private final EntryParkingService core;
    private final CoreEventRouter router;
    private final TrafficTimeline timeline;
    private final TrafficScenario scenario;
    private final Consumer<String> output;
    private final SimulatedGateDevice entranceGate;
    private final SimulatedEntryTerminal entryTerminal;
    private final SimulatedGateDevice exitGate;
    private final SimulatedExitSensor exitSensor;

    private TrafficSimulationDemo(AirportLayout layout, PricingConfig pricing, TrafficScenario scenario,
            Consumer<String> output) {
        this.scenario = scenario;
        this.output = output;
        core = new EntryParkingService(layout, clock, pricing, Duration.ofMinutes(10), Duration.ofMinutes(15),
                Optional.empty());
        router = new CoreEventRouter(core);
        timeline = new TrafficTimeline(clock, scenario.speed());
        entranceGate = new SimulatedGateDevice("traffic-in-gate", scenario.entranceGateId(), clock, core);
        entryTerminal = new SimulatedEntryTerminal("traffic-in-terminal", scenario.entranceGateId(), clock, core);
        exitGate = new SimulatedGateDevice("traffic-out-gate", scenario.exitGateId(), clock, core);
        exitSensor = new SimulatedExitSensor("traffic-out-sensor", scenario.exitGateId(), clock, core);
        core.bindEntranceGate(scenario.entranceGateId(), entranceGate, entryTerminal.deviceId());
        core.bindExitGate(scenario.exitGateId(), exitGate, exitSensor);
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 3)
            throw new IllegalArgumentException("Usage: TrafficSimulationDemo [scenario-json] [airport-json] [pricing-json]");
        var scenario = TrafficScenario.load(Path.of(args.length > 0 ? args[0] : "files/config/traffic-scenario.json"));
        var airport = AirportLayout.load(Path.of(args.length > 1 ? args[1] : "files/config/airport-operations.json"));
        var pricing = PricingConfig.load(Path.of(args.length > 2 ? args[2] : "files/config/pricing-operations.json"));
        run(airport, pricing, scenario, System.out::println);
    }

    static EntryParkingService run(AirportLayout layout, PricingConfig pricing, TrafficScenario scenario,
            Consumer<String> output) throws InterruptedException {
        var demo = new TrafficSimulationDemo(layout, pricing, scenario, output);
        try (var simulation = new DeviceSimulation(demo.router)) {
            simulation.register(demo.entranceGate);
            simulation.register(demo.entryTerminal);
            simulation.register(demo.exitGate);
            simulation.register(demo.exitSensor);
            for (var configuredBay : layout.bays()) {
                String id = configuredBay.space().spaceId();
                demo.bays.put(id, BayDevices.register(simulation, demo.core, demo.clock, id));
            }
            demo.plan();
            simulation.startAll();
            demo.log("Traffic started at " + scenario.entranceGateId() + " / " + scenario.exitGateId());
            demo.timeline.play(demo.core::checkTimeouts);
        }
        var visits = demo.core.getVisitHistory(demo.start, demo.clock.instant().plusNanos(1));
        long closed = visits.stream().filter(v -> v.session().status() == SessionStatus.CLOSED).count();
        demo.log("Traffic finished: " + closed + " closed, " + (visits.size() - closed)
                + " other visits, " + demo.core.getAlerts().size() + " alerts and "
                + demo.core.getIncidents().size() + " incidents");
        return demo.core;
    }

    private void plan() {
        for (var fault : scenario.faults()) {
            if (!bays.containsKey(fault.spaceId()))
                throw new IllegalArgumentException("Unknown fault bay: " + fault.spaceId());
            timeline.at(start.plusSeconds(fault.atSeconds()), () -> fault(fault));
        }
        int flowNumber = 0;
        for (var flow : scenario.flows()) {
            var hall = new Hall(flow.hallId());
            if (!core.halls().contains(hall)) throw new IllegalArgumentException("Unknown hall: " + hall);
            if (flow.wrongBayId() != null && !bays.containsKey(flow.wrongBayId()))
                throw new IllegalArgumentException("Unknown wrong bay: " + flow.wrongBayId());
            Instant arrival = start.plusSeconds(flow.startSeconds());
            String prefix = "FLOW-" + ++flowNumber + "-";
            for (int car = 0; car < flow.count(); car++) {
                String plate = prefix + (car + 1);
                timeline.at(arrival, () -> enter(flow, hall, new Vehicle(plate, "US", flow.vehicleKind())));
                if (car + 1 < flow.count()) arrival = arrival.plusSeconds(flow.arrivalIntervalSeconds());
            }
        }
    }

    private void enter(TrafficScenario.Flow flow, Hall hall, Vehicle vehicle) {
        entryTerminal.simulateVehicleDetected(vehicle);
        router.verifyNoRejections();
        var request = new EntryRequest(UUID.randomUUID(), vehicle, null, hall, null, null,
                null, false, false, flow.tariffOptionId(), scenario.entranceGateId());
        EntryResult entry;
        try {
            entry = core.enter(request);
        } catch (ParkingException refusal) {
            if (refusal.code() != ErrorCode.NO_SPACE_AVAILABLE) throw refusal;
            log(vehicle.plateNumber() + " refused: " + refusal.code());
            return;
        }
        core.requestEntrance(entry.sessionId(), scenario.entranceGateId());
        if (!entranceGate.isOpen()) throw new IllegalStateException("Entrance did not open");
        entryTerminal.simulateEntrancePassage(entry.sessionId(), vehicle);
        router.verifyNoRejections();
        if (entranceGate.isOpen()) throw new IllegalStateException("Entrance stayed open after crossing");
        log(vehicle.plateNumber() + " entered for " + hall + ", assigned " + entry.spaceId());

        var visit = new Visit(flow, vehicle, entry);
        Instant firstBayAt = clock.instant().plusSeconds(flow.toBaySeconds());
        boolean wrongBay = flow.wrongBayId() != null && !flow.wrongBayId().equals(entry.spaceId());
        Instant assignedBayAt = wrongBay ? firstBayAt.plusSeconds(flow.wrongBaySeconds()) : firstBayAt;
        checkIfLate(visit, AlertView.Type.ARRIVAL_TIMEOUT, session(visit).arrivalDeadline(), assignedBayAt);
        if (wrongBay) {
            timeline.at(firstBayAt, () -> {
                if (session(visit).status() != SessionStatus.ASSIGNED) return;
                boolean recorded = observe(visit, flow.wrongBayId(), true);
                timeline.at(assignedBayAt, () -> {
                    if (recorded) observe(visit, flow.wrongBayId(), false);
                    park(visit);
                });
            });
        } else {
            timeline.at(assignedBayAt, () -> park(visit));
        }
    }

    private void park(Visit visit) {
        SessionView session = session(visit);
        if (session.status() != SessionStatus.ASSIGNED) return;
        if (!observe(visit, visit.entry().spaceId(), true)) {
            logAtDeadline(visit, AlertView.Type.ARRIVAL_TIMEOUT, session.arrivalDeadline());
            return;
        }
        Instant leavesAt = clock.instant().plusSeconds(visit.flow().parkingSeconds());
        checkIfLate(visit, AlertView.Type.PARKING_OVERTIME,
                clock.instant().plus(visit.entry().resolvedDuration()), leavesAt);
        timeline.at(leavesAt, () -> leaveBay(visit));
    }

    private void leaveBay(Visit visit) {
        if (!observe(visit, visit.entry().spaceId(), false)) return;
        Instant exitsAt = clock.instant().plusSeconds(visit.flow().toExitSeconds());
        checkIfLate(visit, AlertView.Type.EXIT_TIMEOUT, session(visit).exitDeadline(), exitsAt);
        timeline.at(exitsAt, () -> exit(visit));
    }

    private void exit(Visit visit) {
        var session = session(visit);
        if (session.amountDue().signum() > 0) {
            var payment = core.pay(new PaymentRequest(UUID.randomUUID(), session.sessionId(), session.amountDue(),
                    session.currency(), PaymentMethod.CARD));
            if (payment.status() != PaymentStatus.PAID) throw new IllegalStateException("Simulated payment failed");
        }
        try {
            core.requestExit(session.sessionId(), scenario.exitGateId());
        } catch (ParkingException refusal) {
            if (refusal.code() != ErrorCode.DEADLINE_EXCEEDED && refusal.code() != ErrorCode.INVALID_STATE)
                throw refusal;
            log(visit.vehicle().plateNumber() + " exit blocked: " + refusal.getMessage());
            return;
        }
        if (!exitGate.isOpen()) throw new IllegalStateException("Exit did not open");
        exitSensor.simulateExit(session.sessionId(), visit.vehicle());
        router.verifyNoRejections();
        if (exitGate.isOpen() || session(visit).status() != SessionStatus.CLOSED)
            throw new IllegalStateException("Physical exit did not close the gate and visit");
        log(visit.vehicle().plateNumber() + " closed at " + scenario.exitGateId());
    }

    private boolean observe(Visit visit, String bayId, boolean present) {
        var bay = bays.get(bayId);
        String observed = visit.vehicle().plateNumber() + (present ? " arrived at " : " left ") + bayId;
        if (present && core.dashboard().spaces().stream()
                .anyMatch(s -> s.spaceId().equals(bayId) && s.occupancy() == OccupancyStatus.OCCUPIED)) {
            log(visit.vehicle().plateNumber() + " could not park at occupied bay " + bayId);
            return false;
        }
        if (!bay.isOnline()) {
            log(observed + " (observation missed during device fault)");
            return false;
        }
        bay.observe(visit.entry().sessionId(), visit.vehicle(), present);
        router.verifyNoRejections();
        log(observed);
        return true;
    }

    private void fault(TrafficScenario.BayFault fault) {
        var bay = bays.get(fault.spaceId());
        var device = fault.device() == TrafficScenario.BayDevice.CAMERA ? bay.camera() : bay.sensor();
        Instant repairAt = clock.instant().plusSeconds(fault.repairAfterSeconds());
        repairTimes.merge(device.deviceId(), repairAt, (first, second) -> first.isAfter(second) ? first : second);
        device.reportFault("Scheduled failure at " + fault.spaceId());
        router.verifyNoRejections();
        log(device.deviceId() + " FAULT. Bay disabled.");
        timeline.at(repairAt, () -> {
            if (!repairTimes.remove(device.deviceId(), repairAt)) return;
            device.completeSelfTest();
            log(device.deviceId() + " passed its self-test");
            if (bay.isOnline()) {
                core.setSpaceOperation(fault.spaceId(), OperationalStatus.ENABLED);
                log(fault.spaceId() + " re-enabled by the simulated operator");
            }
        });
    }

    private void checkIfLate(Visit visit, AlertView.Type type, Instant deadline, Instant nextAction) {
        if (nextAction.isAfter(deadline)) logAtDeadline(visit, type, deadline);
    }

    private void logAtDeadline(Visit visit, AlertView.Type type, Instant deadline) {
        timeline.at(deadline.plusNanos(1), () -> {
            if (core.getAlerts().stream().anyMatch(a -> a.type() == type && visit.entry().sessionId().equals(a.sessionId())))
                log(visit.vehicle().plateNumber() + " " + type);
        });
    }

    private SessionView session(Visit visit) {
        return core.findSession(visit.entry().sessionId()).orElseThrow();
    }

    private void log(String message) {
        output.accept(clock.instant() + " | " + message);
    }
}
