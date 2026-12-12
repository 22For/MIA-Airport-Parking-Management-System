/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import static mia.parking.simulation.TrafficSchedule.Type.*;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import mia.parking.core.EntryParkingService;
import mia.parking.device.DeviceStatusReporter;
import mia.parking.domain.ErrorCode;
import mia.parking.domain.Hall;
import mia.parking.domain.OccupancyStatus;
import mia.parking.domain.OperationalStatus;
import mia.parking.domain.PaymentMethod;
import mia.parking.domain.PaymentStatus;
import mia.parking.domain.SessionStatus;
import mia.parking.domain.Vehicle;
import mia.parking.dto.AlertView;
import mia.parking.dto.DeviceView;
import mia.parking.dto.EntryRequest;
import mia.parking.dto.EntryResult;
import mia.parking.dto.PaymentRequest;
import mia.parking.dto.SessionView;
import mia.parking.dto.SpaceView;
import mia.parking.service.ParkingException;

/** Device wiring and traffic actions used by both playback modes. The driver owns all mutations. */
final class TrafficRun implements AutoCloseable {
    private record Arrival(TrafficScenario.Flow flow, Hall hall, String plate) {}
    private record Visit(TrafficScenario.Flow flow, Vehicle vehicle, EntryResult entry) {}

    private final Clock clock;
    private final Map<String, BayDevices> bays = new HashMap<>();
    private final Map<String, Instant> repairTimes = new HashMap<>();
    private final Deque<Arrival> waiting = new ArrayDeque<>();
    private final Set<UUID> scenarioVisits = new HashSet<>();
    private final EntryParkingService core;
    private final TrafficSchedule schedule = new TrafficSchedule();
    private final TrafficScenario scenario;
    private final Consumer<String> output;
    private final BooleanSupplier closing;
    private final SimulatedGateDevice entranceGate;
    private final SimulatedEntryTerminal entryTerminal;
    private final SimulatedGateDevice exitGate;
    private final SimulatedExitSensor exitSensor;
    private final DeviceSimulation simulation;
    private final List<SimulatedDevice> devices;
    private RuntimeException deviceFailure;

    TrafficRun(EntryParkingService core, Clock clock, TrafficScenario scenario,
            Consumer<String> output, BooleanSupplier closing) {
        this.core = Objects.requireNonNull(core);
        this.clock = Objects.requireNonNull(clock);
        this.scenario = Objects.requireNonNull(scenario);
        this.output = Objects.requireNonNull(output);
        this.closing = Objects.requireNonNull(closing);
        var bayIds = core.dashboard().spaces().stream().map(SpaceView::spaceId).toList();
        validate(bayIds);
        DeviceStatusReporter reporter = status -> {
            try {
                core.reportDeviceStatus(status);
            } catch (RuntimeException failure) {
                recordFailure("Core rejected the status of " + status.deviceId(), failure);
            }
        };
        entranceGate = new SimulatedGateDevice("traffic-in-gate", scenario.entranceGateId(), clock, reporter);
        entryTerminal = new SimulatedEntryTerminal("traffic-in-terminal", scenario.entranceGateId(), clock, reporter);
        exitGate = new SimulatedGateDevice("traffic-out-gate", scenario.exitGateId(), clock, reporter);
        exitSensor = new SimulatedExitSensor("traffic-out-sensor", scenario.exitGateId(), clock, reporter);
        core.bindEntranceGate(scenario.entranceGateId(), entranceGate, entryTerminal.deviceId());
        core.bindExitGate(scenario.exitGateId(), exitGate, exitSensor);
        simulation = new DeviceSimulation(event -> {
            try {
                core.onDeviceEvent(event);
            } catch (RuntimeException failure) {
                recordFailure("Core rejected " + event.type() + " from " + event.deviceId()
                        + " at " + event.occurredAt(), failure);
            }
        });
        var registered = new ArrayList<SimulatedDevice>(List.of(entranceGate, entryTerminal, exitGate, exitSensor));
        registered.forEach(simulation::register);
        for (String id : bayIds) {
            var bay = BayDevices.register(simulation, reporter, clock, id);
            bays.put(id, bay);
            registered.add(bay.camera());
            registered.add(bay.sensor());
        }
        devices = List.copyOf(registered);
    }

    private void validate(List<String> bayIds) {
        var gates = core.getGateIds();
        if (!gates.contains(scenario.entranceGateId()) || !gates.contains(scenario.exitGateId()))
            throw new IllegalArgumentException("Scenario gates must exist in the airport layout");
        for (var fault : scenario.faults()) {
            if (!bayIds.contains(fault.spaceId()))
                throw new IllegalArgumentException("Unknown fault bay: " + fault.spaceId());
        }
        for (var flow : scenario.flows()) {
            if (!core.halls().contains(new Hall(flow.hallId())))
                throw new IllegalArgumentException("Unknown hall: " + flow.hallId());
            if (flow.wrongBayId() != null && !bayIds.contains(flow.wrongBayId()))
                throw new IllegalArgumentException("Unknown wrong bay: " + flow.wrongBayId());
        }
    }

    Instant start(String prefix) {
        startDevices();
        Instant start = clock.instant();
        plan(start, prefix);
        log("Traffic started at " + scenario.entranceGateId() + " / " + scenario.exitGateId());
        return start;
    }

    private void startDevices() {
        checkClosing();
        simulation.startAll();
        verifyDevices();
    }

    TrafficSchedule schedule() {
        return schedule;
    }

    int waitingVehicles() { return waiting.size(); }

    DeviceView.Status setBayDeviceActive(String spaceId, DeviceView.DeviceType type, boolean active) {
        checkClosing();
        var bay = bays.get(spaceId);
        if (bay == null) throw new ParkingException(ErrorCode.NOT_FOUND, "Unknown simulated bay");
        var device = switch (type) {
            case CAMERA -> bay.camera();
            case SPACE_SENSOR -> bay.sensor();
            default -> throw new ParkingException(ErrorCode.INVALID_REQUEST, "Select a bay camera or sensor");
        };
        var current = device.operationalStatus();
        if (current == DeviceView.Status.UNKNOWN)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Start the simulation to connect the bay devices");
        if (current == DeviceView.Status.FAULT)
            throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Wait for repair before changing the device operation");
        if (active) device.start();
        else if (current != DeviceView.Status.OFFLINE) {
            var space = core.getBayDetails(spaceId).space();
            if (space.operation() != OperationalStatus.DISABLED || space.occupancy() != OccupancyStatus.FREE)
                throw new ParkingException(ErrorCode.INVALID_STATE, "Disable and clear the bay before deactivating a device");
            device.stop();
            verifyDevices();
            // A competing operator could have enabled the bay before the OFFLINE report reached Core.
            space = core.getBayDetails(spaceId).space();
            if (space.operation() != OperationalStatus.DISABLED || space.occupancy() != OccupancyStatus.FREE) {
                device.start();
                verifyDevices();
                throw new ParkingException(ErrorCode.INVALID_STATE, "The bay changed during deactivation. Retry when it is disabled and clear.");
            }
        }
        verifyDevices();
        return device.operationalStatus();
    }

    void stopAdmissions() {
        waiting.clear();
        schedule.stopAdmissions();
    }

    private void checkClosing() {
        if (closing.getAsBoolean()) throw new CancellationException("Traffic runtime closing");
    }

    private void recordFailure(String detail, RuntimeException failure) {
        if (deviceFailure == null) {
            String reason = Objects.toString(failure.getMessage(), failure.getClass().getSimpleName());
            deviceFailure = new IllegalStateException(detail + ": " + reason, failure);
        }
    }

    private void verifyDevices() {
        var failure = deviceFailure;
        deviceFailure = null;
        if (failure != null) throw failure;
    }

    @Override public void close() {
        schedule.clear();
        waiting.clear();
        repairTimes.clear();
        simulation.close();
        verifyDevices();
    }

    private void plan(Instant start, String prefix) {
        for (var fault : scenario.faults()) {
            checkClosing();
            schedule.at(start.plusSeconds(fault.atSeconds()), FAULT, () -> fault(fault));
        }
        int flowNumber = 0;
        for (var flow : scenario.flows()) {
            var hall = new Hall(flow.hallId());
            Instant arrival = start.plusSeconds(flow.startSeconds());
            String flowPrefix = prefix + "FLOW-" + ++flowNumber + "-";
            for (int car = 0; car < flow.count(); car++) {
                checkClosing();
                String plate = flowPrefix + (car + 1);
                schedule.at(arrival, ADMISSION, () -> offer(new Arrival(flow, hall, plate)));
                if (car + 1 < flow.count()) arrival = arrival.plusSeconds(flow.arrivalIntervalSeconds());
            }
        }
    }

    private void offer(Arrival arrival) {
        waiting.addLast(arrival);
        if (!canAdmit()) log(arrival.plate() + " waiting for a traffic slot");
        admitWaiting();
    }

    private boolean canAdmit() {
        return scenario.maxConcurrentVehicles() == 0 || scenarioVisits.size() < scenario.maxConcurrentVehicles();
    }

    private void admitWaiting() {
        if (waiting.isEmpty() || !canAdmit()) return;
        var arrival = waiting.removeFirst();
        enter(arrival.flow(), arrival.hall(), arrival.plate());
        if (canAdmit()) resumeWaiting();
    }

    private void finishVisit(Visit visit) {
        scenarioVisits.remove(visit.entry().sessionId());
        resumeWaiting();
    }

    private void resumeWaiting() {
        if (!waiting.isEmpty()) schedule.at(clock.instant(), ADMISSION, this::admitWaiting);
    }

    private void enter(TrafficScenario.Flow flow, Hall hall, String plate) {
        checkClosing();
        Vehicle vehicle = entryTerminal.simulateVehicleDetected(plate, "US", flow.cameraDimensions());
        verifyDevices();
        var request = new EntryRequest(UUID.randomUUID(), vehicle, null, hall, null, null,
                null, false, false, flow.tariffOptionId(), scenario.entranceGateId());
        EntryResult entry;
        try {
            checkClosing();
            entry = core.enter(request);
        } catch (ParkingException refusal) {
            if (refusal.code() != ErrorCode.NO_SPACE_AVAILABLE) throw refusal;
            log(vehicle.plateNumber() + " refused: " + refusal.code());
            return;
        }
        log(vehicle.plateNumber() + " driver directions: " + entry.directions());
        passEntrance(entry.sessionId(), vehicle);
        scenarioVisits.add(entry.sessionId());
        log(vehicle.plateNumber() + " entered for " + hall + ", assigned " + entry.spaceId());

        var visit = new Visit(flow, vehicle, entry);
        Instant firstBayAt = clock.instant().plusSeconds(flow.toBaySeconds());
        boolean wrongBay = flow.wrongBayId() != null && !flow.wrongBayId().equals(entry.spaceId());
        Instant assignedBayAt = wrongBay ? firstBayAt.plusSeconds(flow.wrongBaySeconds()) : firstBayAt;
        checkIfLate(visit, AlertView.Type.ARRIVAL_TIMEOUT, session(visit).arrivalDeadline(), assignedBayAt);
        if (wrongBay) {
            schedule.at(firstBayAt, VEHICLE, () -> {
                if (!canPark(session(visit))) {
                    finishVisit(visit);
                    return;
                }
                boolean recorded = observe(visit, flow.wrongBayId(), true);
                schedule.at(assignedBayAt, VEHICLE, () -> {
                    if (recorded) observe(visit, flow.wrongBayId(), false);
                    park(visit);
                });
            });
        } else {
            schedule.at(assignedBayAt, VEHICLE, () -> park(visit));
        }
    }

    private void park(Visit visit) {
        SessionView session = session(visit);
        if (!canPark(session)) {
            finishVisit(visit);
            return;
        }
        if (!observe(visit, visit.entry().spaceId(), true)) {
            schedule.at(session.arrivalDeadline().plusNanos(1), VEHICLE, () -> {
                logTimeout(visit, AlertView.Type.ARRIVAL_TIMEOUT);
                finishVisit(visit);
            });
            return;
        }
        Instant leavesAt = clock.instant().plusSeconds(visit.flow().parkingSeconds());
        checkIfLate(visit, AlertView.Type.PARKING_OVERTIME,
                clock.instant().plus(visit.entry().resolvedDuration()), leavesAt);
        schedule.at(leavesAt, VEHICLE, () -> leaveBay(visit));
    }

    private void leaveBay(Visit visit) {
        if (!observe(visit, visit.entry().spaceId(), false)) {
            finishVisit(visit);
            return;
        }
        Instant exitsAt = clock.instant().plusSeconds(visit.flow().toExitSeconds());
        checkIfLate(visit, AlertView.Type.EXIT_TIMEOUT, session(visit).exitDeadline(), exitsAt);
        schedule.at(exitsAt, VEHICLE, () -> {
            exit(visit);
            finishVisit(visit);
        });
    }

    private void exit(Visit visit) {
        var session = readExit(visit.vehicle(), visit.entry().sessionId());
        if (session.amountDue().signum() > 0) {
            checkClosing();
            var payment = core.payAtExit(new PaymentRequest(UUID.randomUUID(), session.sessionId(), session.amountDue(),
                    session.currency(), PaymentMethod.CARD), scenario.exitGateId());
            if (payment.status() != PaymentStatus.PAID) throw new IllegalStateException("Simulated payment failed");
        }
        try {
            passExit(session.sessionId(), visit.vehicle());
        } catch (ParkingException refusal) {
            if (refusal.code() != ErrorCode.DEADLINE_EXCEEDED && refusal.code() != ErrorCode.INVALID_STATE)
                throw refusal;
            log(visit.vehicle().plateNumber() + " exit blocked: " + refusal.getMessage());
        }
    }

    private void passEntrance(UUID sessionId, Vehicle vehicle) {
        checkClosing();
        core.requestEntrance(sessionId, scenario.entranceGateId());
        if (!entranceGate.isOpen()) throw new IllegalStateException("Entrance did not open");
        checkClosing();
        entryTerminal.simulateEntrancePassage(sessionId, vehicle);
        verifyDevices();
        if (entranceGate.isOpen()) throw new IllegalStateException("Entrance stayed open after crossing");
    }

    SessionView scanExit(String plate, String country) {
        checkClosing();
        startDevices();
        return exitSensor.readApproach(core, plate, country);
    }

    private SessionView readExit(Vehicle vehicle, UUID expectedSession) {
        checkClosing();
        var bill = exitSensor.readApproach(core, vehicle.plateNumber(), vehicle.countryCode());
        if (!bill.sessionId().equals(expectedSession))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Exit reader identified a different visit");
        return bill;
    }

    private void passExit(UUID sessionId, Vehicle vehicle) {
        checkClosing();
        core.requestExit(sessionId, scenario.exitGateId());
        if (!exitGate.isOpen()) throw new IllegalStateException("Exit did not open");
        checkClosing();
        exitSensor.simulateExit(sessionId, vehicle);
        verifyDevices();
        if (exitGate.isOpen() || session(sessionId).status() != SessionStatus.CLOSED)
            throw new IllegalStateException("Physical exit did not close the gate and visit");
        log(vehicle.plateNumber() + " closed at " + scenario.exitGateId());
    }

    SessionView continueSession(UUID sessionId, SessionStatus expected) {
        checkClosing();
        SessionView current = session(sessionId);
        if (current.status() != expected)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Parking session is now " + current.status());
        if (expected == SessionStatus.CLOSED)
            throw new ParkingException(ErrorCode.INVALID_STATE, "This parking session has ended");
        // A pending scenario arrival will recheck the reservation after a no-show.
        if (expected != SessionStatus.CANCELLED && scenarioVisits.contains(sessionId))
            throw new ParkingException(ErrorCode.INVALID_STATE, "This vehicle is already running in the traffic scenario");
        // The history projection carries the original country, vehicle kind and any recorded entrance passage.
        var details = core.getVisitHistory(current.entryTime(), current.entryTime().plusNanos(1)).stream()
                .filter(visit -> visit.session().sessionId().equals(sessionId)).findFirst().orElseThrow();
        if (expected == SessionStatus.CANCELLED && (details.entrancePassedAt() == null || details.exitGateId() != null))
            throw new ParkingException(ErrorCode.INVALID_STATE, "A cancelled visit needs a recorded entrance and no recorded exit");
        Vehicle vehicle = details.session().vehicle();
        startDevices();
        try {
            switch (expected) {
                case ASSIGNED -> {
                    if (!canPark(current))
                        throw new ParkingException(ErrorCode.DEADLINE_EXCEEDED, "The arrival window has closed");
                    requireOnlineBay(current.spaceId());
                    if (details.entrancePassedAt() == null) passEntrance(sessionId, vehicle);
                    observeAssignedBay(current, vehicle, true);
                }
                case PARKED -> {
                    requireOnlineBay(current.spaceId());
                    observeAssignedBay(current, vehicle, false);
                }
                case AWAITING_EXIT, CANCELLED -> passExit(sessionId, vehicle);
                default -> throw new ParkingException(ErrorCode.INVALID_STATE, "This parking session has ended");
            }
        } catch (IllegalStateException fault) {
            // Business rejections from the device callback belong to this request.
            if (fault.getCause() instanceof ParkingException refusal) throw refusal;
            throw fault;
        }
        return session(sessionId);
    }

    private void requireOnlineBay(String bayId) {
        if (!bays.get(bayId).isOnline())
            throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Bay devices are not online at " + bayId);
    }

    private void observeAssignedBay(SessionView current, Vehicle vehicle, boolean present) {
        UUID id = current.sessionId();
        String bayId = current.spaceId();
        checkClosing();
        bays.get(bayId).observe(id, vehicle, present);
        verifyDevices();
        SessionStatus target = present ? SessionStatus.PARKED : SessionStatus.AWAITING_EXIT;
        if (session(id).status() != target)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Observation did not move the visit to " + target);
        log(vehicle.plateNumber() + (present ? " arrived at " : " left ") + bayId);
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
        checkClosing();
        bay.observe(visit.entry().sessionId(), visit.vehicle(), present);
        try {
            verifyDevices();
        } catch (IllegalStateException rejection) {
            if (!present || !(rejection.getCause() instanceof ParkingException problem)
                    || (problem.code() != ErrorCode.DEADLINE_EXCEEDED && problem.code() != ErrorCode.INVALID_STATE)
                    || canPark(session(visit))) throw rejection;
            log(observed + " (arrival window closed before the observation was accepted)");
            return false;
        }
        log(observed);
        return true;
    }

    private void fault(TrafficScenario.BayFault fault) {
        var bay = bays.get(fault.spaceId());
        var device = fault.device() == TrafficScenario.BayDevice.CAMERA ? bay.camera() : bay.sensor();
        if (device.operationalStatus() == DeviceView.Status.OFFLINE) return;
        Instant repairAt = clock.instant().plusSeconds(fault.repairAfterSeconds());
        repairTimes.merge(device.deviceId(), repairAt, (first, second) -> first.isAfter(second) ? first : second);
        checkClosing();
        device.reportFault("Scheduled failure at " + fault.spaceId());
        verifyDevices();
        log(device.deviceId() + " FAULT. Bay disabled.");
        schedule.at(repairAt, REPAIR, () -> {
            if (!repairTimes.remove(device.deviceId(), repairAt)) return;
            checkClosing();
            device.completeSelfTest();
            verifyDevices();
            log(device.deviceId() + " passed its self-test");
            if (bay.isOnline()) {
                checkClosing();
                core.setSpaceOperation(fault.spaceId(), OperationalStatus.ENABLED);
                log(fault.spaceId() + " re-enabled by the simulated operator");
            }
        });
    }

    private void checkIfLate(Visit visit, AlertView.Type type, Instant deadline, Instant nextAction) {
        if (nextAction.isAfter(deadline)) schedule.at(deadline.plusNanos(1), VEHICLE, () -> logTimeout(visit, type));
    }

    private void logTimeout(Visit visit, AlertView.Type type) {
        if (core.getAlerts().stream().anyMatch(a -> a.type() == type && visit.entry().sessionId().equals(a.sessionId())))
            log(visit.vehicle().plateNumber() + " " + type);
    }

    void runSelfTests() {
        var sweep = beginSelfTests();
        while (!sweep.checkNextDevice()) {
            // Standalone playback holds the simulated instant for the whole sweep.
        }
    }

    SelfTestSweep beginSelfTests() {
        return new SelfTestSweep();
    }

    final class SelfTestSweep {
        private int nextDevice;
        private int checked;

        /** Checks one device so the background worker can dispatch due traffic between checks. */
        boolean checkNextDevice() {
            checkClosing();
            var device = devices.get(nextDevice++);
            if (device.operationalStatus() == DeviceView.Status.ONLINE) {
                device.completeSelfTest();
                verifyDevices();
                checked++;
            }
            if (nextDevice < devices.size()) return false;
            log("Periodic self-test passed on " + checked + " online devices");
            return true;
        }
    }

    private boolean canPark(SessionView session) {
        return session.status() == SessionStatus.ASSIGNED && !clock.instant().isAfter(session.arrivalDeadline());
    }

    private SessionView session(Visit visit) {
        return session(visit.entry().sessionId());
    }

    private SessionView session(UUID id) {
        return core.findSession(id).orElseThrow(() -> new ParkingException(ErrorCode.NOT_FOUND, "Unknown parking session"));
    }

    private void log(String message) {
        output.accept(clock.instant() + " | " + message);
    }
}
