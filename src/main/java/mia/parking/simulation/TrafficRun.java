/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import static mia.parking.simulation.TrafficSchedule.Type.*;
import mia.parking.simulation.JourneyTrace.Stage;
import mia.parking.simulation.JourneyTrace.Step;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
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
    private record Arrival(TrafficScenario.Flow flow, Hall hall, String plate, int flowIndex) {}
    private record Visit(Vehicle vehicle, EntryResult entry, Long parkingSeconds, long toExitSeconds, String destination) {
        boolean guided() { return parkingSeconds == null; }
    }
    private final Map<UUID, Long> exitDrives = new HashMap<>();

    private final Clock clock;
    private java.nio.file.Path pendingFile;
    private Instant startedAt;
    private int[] attempted;
    private final Set<TrafficScenario.BayFault> fired = new java.util.HashSet<>();

    private Arrival claiming;
    private record Pending(TrafficScenario scenario, String plate, int flow) {
        TrafficScenario reconcile(List<mia.parking.domain.ParkingSession> sessions) {
            if (plate == null || sessions.stream().noneMatch(s -> s.vehicle().plateNumber().equals(plate)
                    && s.vehicle().countryCode().equals("US"))) return scenario;
            var flows = new ArrayList<>(scenario.flows());
            var claimed = flows.get(flow);
            if (claimed.count() == 1) flows.remove(flow);
            else flows.set(flow, claimed.remaining(1, 0));
            if (flows.isEmpty()) return null;
            return new TrafficScenario(scenario.speed(), scenario.entranceGateId(), scenario.exitGateId(),
                    flows, scenario.faults(), scenario.maxConcurrentVehicles(), scenario.selfTestIntervalSeconds(),
                    scenario.guidedToBaySeconds(), scenario.guidedToExitSeconds(), scenario.gatePassageSeconds(), 0, scenario.simulatePatrol(), scenario.entranceGateIds(), scenario.exitGateIds());
        }
    }

    void checkpointAt(java.nio.file.Path file, List<mia.parking.domain.ParkingSession> sessions) {
        pendingFile = file;
        if (!java.nio.file.Files.isRegularFile(file)) return;
        try {
            var saved = new com.fasterxml.jackson.databind.ObjectMapper().readValue(file.toFile(), Pending.class);
            var remaining = saved.reconcile(sessions);
            if (remaining == null) java.nio.file.Files.deleteIfExists(file);
            else recovered = remaining;
        } catch (java.io.IOException | RuntimeException ex) {
            log("Pending arrivals unavailable: " + ex.getMessage());
        }
    }

    private volatile TrafficScenario recovered;
    TrafficScenario recovered() { return recovered; }

    // This file is a scenario for outstanding admissions only. Existing visits belong to Core.
    private void savePending() {
        if (pendingFile == null || attempted == null) return;
        long elapsed = java.time.Duration.between(startedAt, clock.instant()).toSeconds();
        var flows = new ArrayList<TrafficScenario.Flow>();
        int claimIndex = -1;
        for (int i = 0; i < attempted.length; i++) {
            var flow = scenario.flows().get(i);
            if (claiming != null && claiming.flowIndex() == i) claimIndex = flows.size();
            if (attempted[i] < flow.count()) flows.add(flow.remaining(attempted[i], elapsed));
        }
        try {
            if (flows.isEmpty()) {
                java.nio.file.Files.deleteIfExists(pendingFile);
                attempted = null;
                return;
            }
            var faults = scenario.faults().stream().filter(f -> !fired.contains(f))
                    .map(f -> new TrafficScenario.BayFault(f.spaceId(), f.device(),
                            Math.max(0, f.atSeconds() - elapsed), f.repairAfterSeconds())).toList();
            var pending = new TrafficScenario(scenario.speed(), scenario.entranceGateId(),
                    scenario.exitGateId(), flows, faults, scenario.maxConcurrentVehicles(),
                    scenario.selfTestIntervalSeconds(), scenario.guidedToBaySeconds(), scenario.guidedToExitSeconds(), scenario.gatePassageSeconds(), 0, scenario.simulatePatrol(), scenario.entranceGateIds(), scenario.exitGateIds());
            JourneyTrace.write(pendingFile, new Pending(pending, claiming == null ? null : claiming.plate(), claimIndex));
        } catch (java.io.IOException ex) {
            log("Pending arrivals checkpoint failed: " + ex.getMessage());
        }
    }
    final JourneyTrace journey = new JourneyTrace();
    private final Map<String, BayDevices> bays = new HashMap<>();
    private final Map<String, Instant> repairTimes = new HashMap<>();
    private final Deque<Arrival> waiting = new ArrayDeque<>();
    private final Map<UUID, Vehicle> scenarioVisits = new java.util.concurrent.ConcurrentHashMap<>();

    private final Map<UUID, Runnable> approachingExit = new java.util.concurrent.ConcurrentHashMap<>();

    boolean driving(UUID id) { return scenarioVisits.containsKey(id) || approachingExit.containsKey(id); }
    boolean entranceOpen() { return entrances.get(scenario.entranceGateId()).gate().isOpen(); }
    boolean exitOpen() { return exits.get(scenario.exitGateId()).gate().isOpen(); }
    boolean entranceOpen(UUID id) { return entrances.get(entranceFor(id)).gate().isOpen(); }
    boolean exitOpen(UUID id) { return exits.get(exitFor(id)).gate().isOpen(); }
    String exitFor(UUID id) { return exitRoutes.getOrDefault(id, scenario.exitGateId()); }
    private String entranceFor(UUID id) { return entranceRoutes.getOrDefault(id, scenario.entranceGateId()); }
    List<String> entranceGateIds() { return List.copyOf(entrances.keySet()); }
    List<String> exitGateIds() { return List.copyOf(exits.keySet()); }
    private String entranceFor(TrafficScenario.Flow flow) {
        return flow.entranceGateId() == null ? scenario.entranceGateId() : flow.entranceGateId();
    }
    private String exitFor(TrafficScenario.Flow flow) {
        return flow.exitGateId() == null ? scenario.exitGateId() : flow.exitGateId();
    }
    private final EntryParkingService core;
    private final TrafficSchedule schedule = new TrafficSchedule();
    private volatile TrafficScenario scenario;
    TrafficScenario scenario() { return scenario; }

    void checkScenario(TrafficScenario next) {
        if (!Set.copyOf(next.entranceGateIds()).equals(entrances.keySet())
                || !Set.copyOf(next.exitGateIds()).equals(exits.keySet()))
            throw new IllegalArgumentException("Gate roles changed. Restart with this scenario to reconnect devices.");
        validate(bays.keySet(), next);
    }

    void configure(TrafficScenario next) {
        scenario = next;
    }

    boolean matched(String gate, UUID id) { return core.hasExitPlateMatch(gate, id); }

    List<String> membershipWarnings() {
        var now = clock.instant();
        var warnings = new java.util.LinkedHashSet<String>();
        for (var flow : scenario.flows()) {
            String number = flow.membershipNumber();
            if (number == null) continue;
            mia.parking.dto.MemberAccountView member;
            try {
                member = core.findMember(number).orElse(null);
            } catch (ParkingException ex) {
                if (ex.code() != ErrorCode.INVALID_STATE) throw ex;
                warnings.add(number + " · unable to check membership · " + ex.getMessage());
                continue;
            }
            Instant first = now.plusSeconds(flow.startSeconds());
            Instant last = first.plusSeconds(flow.arrivalIntervalSeconds() * (flow.count() - 1L));
            if (member == null) warnings.add(number + " · account missing");
            else if (!member.enabled()) warnings.add(number + " · account disabled");
            else if (first.isBefore(member.validFrom()) || !last.isBefore(member.validUntil()))
                warnings.add(number + " · validity does not cover all scheduled arrivals");
            else if (member.category() == mia.parking.domain.MemberCategory.PROFESSIONAL_TRANSPORT
                    && (member.monthlyStart() == null || first.isBefore(member.monthlyStart()) || !last.isBefore(member.monthlyEnd())))
                warnings.add(number + " · check the paid monthly plan");
        }
        return List.copyOf(warnings);
    }

    private final List<String> issues = new java.util.ArrayList<>();
    synchronized List<String> issues() { return List.copyOf(issues); }
    private int planned, admitted, refused, closed, unresolved;
    private String lastRefusal = "";
    synchronized TrafficSimulationRuntime.Results results() {
        return new TrafficSimulationRuntime.Results(planned, admitted, refused, closed, unresolved, lastRefusal);
    }
    private final java.util.List<TrafficSimulationRuntime.RunVisit> runVisits = new java.util.ArrayList<>();
    synchronized java.util.List<TrafficSimulationRuntime.RunVisit> runVisits() { return List.copyOf(runVisits); }

    private final List<TrafficSimulationRuntime.Attempt> attempts = new ArrayList<>();
    private final List<String> deviceEvents = new ArrayList<>();
    private long after = Long.MAX_VALUE, through = Long.MAX_VALUE;

    synchronized TrafficSimulationRuntime.RunEvidence evidence() {
        return new TrafficSimulationRuntime.RunEvidence(List.copyOf(attempts), List.copyOf(deviceEvents), after, through);
    }

    private long cursor() {
        var records = core.getOperationalRecords();
        return records.isEmpty() ? 0 : records.getLast().sequence();
    }

    synchronized void finishEvidence() {
        if (after != Long.MAX_VALUE && through == Long.MAX_VALUE) through = cursor();
    }

    private synchronized void deviceEvent(String message) {
        deviceEvents.add(clock.instant() + "   " + message);
        log(message);
    }

    synchronized void resetResults() {
        attempts.clear();
        deviceEvents.clear();
        after = through = Long.MAX_VALUE;
        runVisits.clear();
        issues.clear();
        planned = scenario.planned();
        admitted = refused = closed = unresolved = 0;
        lastRefusal = "";
    }
    private final Consumer<String> output;
    private final BooleanSupplier closing;
    private record EntranceLane(SimulatedGateDevice gate, SimulatedEntryTerminal terminal) {}
    private record ExitLane(SimulatedGateDevice gate, SimulatedExitSensor sensor) {}
    private final Map<String, EntranceLane> entrances = new java.util.LinkedHashMap<>();
    private final Map<String, ExitLane> exits = new java.util.LinkedHashMap<>();
    private final Map<UUID, String> entranceRoutes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, String> exitRoutes = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile List<TrafficSimulationRuntime.AdmissionQueue> admissionQueues = List.of();
    List<TrafficSimulationRuntime.AdmissionQueue> admissionQueues() { return admissionQueues; }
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
        validate(bayIds, scenario);
        DeviceStatusReporter reporter = status -> {
            try {
                core.reportDeviceStatus(status);
            } catch (RuntimeException failure) {
                recordFailure("Core rejected the status of " + status.deviceId(), failure);
            }
        };
        var registered = new ArrayList<SimulatedDevice>();
        boolean legacyPair = scenario.entranceGateIds().size() == 1 && scenario.exitGateIds().size() == 1;
        for (String id : scenario.entranceGateIds()) {
            String suffix = legacyPair ? "" : "@" + id;
            var gate = new SimulatedGateDevice("traffic-in-gate" + suffix, id, clock, reporter);
            var terminal = new SimulatedEntryTerminal("traffic-in-terminal" + suffix, id, clock, reporter);
            core.bindEntranceGate(id, gate, terminal.deviceId());
            entrances.put(id, new EntranceLane(gate, terminal));
            registered.add(gate); registered.add(terminal);
        }
        for (String id : scenario.exitGateIds()) {
            String suffix = legacyPair ? "" : "@" + id;
            var gate = new SimulatedGateDevice("traffic-out-gate" + suffix, id, clock, reporter);
            var sensor = new SimulatedExitSensor("traffic-out-sensor" + suffix, id, clock, reporter);
            core.bindExitGate(id, gate, sensor);
            exits.put(id, new ExitLane(gate, sensor));
            exitQueues.put(id, new ArrayDeque<>());
            registered.add(gate); registered.add(sensor);
        }
        updateAdmissionQueues();
        simulation = new DeviceSimulation(event -> {
            try {
                core.onDeviceEvent(event);
            } catch (RuntimeException failure) {
                recordFailure("Core rejected " + event.type() + " from " + event.deviceId()
                        + " at " + event.occurredAt(), failure);
            }
        });
        registered.forEach(simulation::register);
        for (String id : bayIds) {
            var bay = BayDevices.register(simulation, reporter, clock, id);
            bays.put(id, bay);
            registered.add(bay.camera());
            registered.add(bay.sensor());
        }
        devices = List.copyOf(registered);
    }

    private void validate(java.util.Collection<String> bayIds, TrafficScenario scenario) {
        var gates = core.getGateIds();
        var routed = new java.util.HashSet<>(scenario.entranceGateIds());
        routed.addAll(scenario.exitGateIds());
        if (!routed.equals(Set.copyOf(gates)))
            throw new IllegalArgumentException("Assign every airport Gate ID once in entranceGateIds or exitGateIds; "
                    + "the configured airport gates are " + gates);
        for (var fault : scenario.faults()) {
            if (!bayIds.contains(fault.spaceId()))
                throw new IllegalArgumentException("Unknown fault bay: " + fault.spaceId());
        }
        for (var flow : scenario.flows()) {
            if (flow.hallId() != null && !core.halls().contains(new Hall(flow.hallId())))
                throw new IllegalArgumentException("Unknown hall: " + flow.hallId());
            if (flow.wrongBayId() != null && !bayIds.contains(flow.wrongBayId()))
                throw new IllegalArgumentException("Unknown wrong bay: " + flow.wrongBayId());
        }
    }

    Instant start(String prefix) {
        synchronized (this) { after = cursor(); }
        startDevices();
        Instant start = clock.instant();
        recovered = null;
        startedAt = start;
        fired.clear();
        attempted = new int[scenario.flows().size()];
        savePending();
        plan(start, prefix);
        if (scenario.initialDepartures() > 0) scheduleDepartures(start);
        log("Traffic started at " + scenario.entranceGateId() + " / " + scenario.exitGateId());
        return start;
    }

    // Continue only the imported, explicitly marked visits. Ordinary operator-created visits stay manual.
    private void scheduleDepartures(Instant start) {
        int n = 0;
        for (var row : core.getVisitHistory(Instant.EPOCH, start.plusNanos(1))) {
            var s = row.session();
            if (s.status() != SessionStatus.PARKED || !InitialOperations.imported(s.sessionId(), row.originalRequest())
                    || s.plannedDuration().compareTo(java.time.Duration.ofDays(3)) > 0) continue;
            var entry = new EntryResult(s.sessionId(), s.spaceId(), "Zone parking", s.arrivalDeadline(), s.plannedDuration());
            var visit = new Visit(s.vehicle(), entry, null, 40, s.hall().id());
            scenarioVisits.put(s.sessionId(), s.vehicle());
            schedule.at(start.plusSeconds(90L * ++n), VEHICLE, () -> leaveBay(visit));
            if (n == scenario.initialDepartures()) break;
        }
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

    private void updateAdmissionQueues() {
        admissionQueues = entrances.keySet().stream().map(id -> new TrafficSimulationRuntime.AdmissionQueue(id,
                (int) waiting.stream().filter(a -> entranceFor(a.flow()).equals(id)).count())).toList();
    }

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
        updateAdmissionQueues();
        schedule.stopAdmissions();
        if (attempted != null) {
            for (int i = 0; i < attempted.length; i++) attempted[i] = scenario.flows().get(i).count();
            savePending();
        }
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
        savePending();
        schedule.clear();
        waiting.clear();
        updateAdmissionQueues();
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
            var hall = flow.hallId() == null ? null : new Hall(flow.hallId());
            Instant arrival = start.plusSeconds(flow.startSeconds());
            int flowIndex = flowNumber;
            String flowPrefix = prefix + "FLOW-" + ++flowNumber + "-";
            for (int car = 0; car < flow.count(); car++) {
                checkClosing();
                String plate = flowPrefix + (car + 1);
                schedule.at(arrival, ADMISSION, () -> offer(new Arrival(flow, hall, plate, flowIndex)));
                if (car + 1 < flow.count()) arrival = arrival.plusSeconds(flow.arrivalIntervalSeconds());
            }
        }
    }

    private void offer(Arrival arrival) {
        waiting.addLast(arrival);
        updateAdmissionQueues();
        if (!canAdmit(entranceFor(arrival.flow())))
            log(arrival.plate() + " at " + entranceFor(arrival.flow()) + " waiting for a traffic slot");
        admitWaiting();
    }

    private final Set<String> entering = new java.util.HashSet<>();
    private final Map<String, Deque<Visit>> exitQueues = new HashMap<>();
    private final Set<String> exiting = new java.util.HashSet<>();

    private boolean canAdmit(String gateId) {
        if (entering.contains(gateId)) return false;
        return scenario.maxConcurrentVehicles() == 0 || scenarioVisits.size() < scenario.maxConcurrentVehicles();
    }

    private void admitWaiting() {
        var arrival = waiting.stream().filter(a -> canAdmit(entranceFor(a.flow()))).findFirst().orElse(null);
        if (arrival == null) return;
        waiting.remove(arrival);
        updateAdmissionQueues();
        // A crash can fall on either side of the Core commit. Keep the plate in the
        // checkpoint until the admission returns and reconcile it against MySQL on startup.
        claiming = arrival;
        savePending();
        enter(arrival.flow(), arrival.hall(), arrival.plate());
        attempted[arrival.flowIndex()]++;
        claiming = null;
        savePending();
        resumeWaiting();
    }

    private void finishVisit(Visit visit) {
        scenarioVisits.remove(visit.entry().sessionId());
        if (visit.guided()) {
            resumeWaiting();
            return;
        }
        var status = session(visit).status();
        var trace = journey.snapshot(visit.entry().sessionId());
        synchronized (this) {
            if (status == SessionStatus.CLOSED) closed++;
            else {
                unresolved++;
                String reason = status == SessionStatus.CANCELLED ? "Arrival expired"
                        : trace.isEmpty() ? "Check visit details" : trace.getLast().message();
                issues.add(visit.vehicle().plateNumber() + " · " + status + " · " + reason);
            }
        }
        resumeWaiting();
    }

    private void resumeWaiting() {
        if (waiting.stream().anyMatch(a -> canAdmit(entranceFor(a.flow()))))
            schedule.at(clock.instant(), ADMISSION, this::admitWaiting);
    }

    /** Run one guided entrance on the device worker. The driver chooses when to leave. */
    EntryResult guide(EntryRequest form, TrafficSimulationRuntime.DriveOptions options) {
        return guide(form, options, scenario.exitGateId());
    }

    EntryResult guide(EntryRequest form, TrafficSimulationRuntime.DriveOptions options, String exitId) {
        String entranceId = form.entranceGateId() == null ? scenario.entranceGateId() : form.entranceGateId();
        requireLane(entrances, entranceId, "entrance");
        requireLane(exits, exitId, "exit");
        if (options.wrongBayId() != null && !bays.containsKey(options.wrongBayId()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown bay: " + options.wrongBayId());
        if (!canAdmit(entranceId) || waiting.stream().anyMatch(a -> entranceFor(a.flow()).equals(entranceId)))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Traffic slots are full. Wait for the next available slot.");
        startDevices();
        Vehicle source = form.vehicle();
        var dimensions = options.dimensions() == null ? VehicleDimensions.sample(source.kind()) : options.dimensions();
        var visit = admit(entranceId, exitId, source.plateNumber(), source.countryCode(), dimensions, vehicle ->
                new EntryRequest(form.requestId(), vehicle, form.flightNumber(), form.hall(), form.airline(),
                        form.requestedDuration(), form.membershipNumber(), form.chargingRequired(), form.accessibilityRequired(),
                        form.selectedTariffOptionId(), entranceId), null, options.toExitSeconds(), "Guided visit");
        approachBay(visit, options.toBaySeconds(), options.wrongBayId(), options.wrongBaySeconds(), false);
        return visit.entry();
    }

    private Visit admit(String entranceId, String exitId, String plate, String country, VehicleDimensions dimensions,
                        java.util.function.Function<Vehicle, EntryRequest> registration, Long parkingSeconds, long toExitSeconds, String scenarioName) {
        checkClosing();
        var detection = clock.instant();
        var vehicle = entrances.get(entranceId).terminal().simulateVehicleDetected(plate, country, dimensions);
        verifyDevices();
        var request = registration.apply(vehicle);
        checkClosing();
        var entry = core.enter(request);
        entranceRoutes.put(entry.sessionId(), entranceId);
        exitRoutes.put(entry.sessionId(), exitId);
        recordDetection(detection, request, dimensions, entry, scenarioName);
        log(plate + " driver directions: " + entry.directions());
        return new Visit(vehicle, entry, parkingSeconds, toExitSeconds, request.hall() != null ? request.hall().id()
                : request.flightNumber() != null ? request.flightNumber() : request.airline());
    }

    SessionView driveToExit(UUID id) {
        return continueSession(id, SessionStatus.PARKED, true);
    }

    private Instant approachExit(UUID id, long seconds, Runnable arrived) {
        var now = clock.instant();
        var due = now.plusSeconds(seconds);
        journey.add(id, new Step(now, Stage.TO_EXIT, "Driving to " + exitFor(id), due));
        Runnable arrival = () -> {
            if (approachingExit.remove(id) != null)
                journey.add(id, new Step(clock.instant(), Stage.EXIT, "At exit · ready for plate scan"));
            arrived.run();
        };
        approachingExit.put(id, arrival);
        schedule.at(due, VEHICLE, arrival);
        return due;
    }

    private void recordDetection(Instant detection, EntryRequest request, VehicleDimensions size, EntryResult entry, String scenarioName) {
        UUID id = entry.sessionId();
        var car = request.vehicle();
        journey.add(id, new Step(detection, Stage.DETECTION, "Entrance camera · scan at " + request.entranceGateId()));
        journey.add(id, new Step(detection, Stage.DETECTION, "Plate captured · " + car.plateNumber() + " / " + car.countryCode()));
        journey.add(id, new Step(detection, Stage.DETECTION, "Dimensions · " + size.lengthMm() + " × "
                + size.widthMm() + " × " + size.heightMm() + " mm"));

        String destination = request.flightNumber() != null ? "Flight " + request.flightNumber()
                : request.hall() != null ? "Hall " + request.hall().id() : "Airline " + request.airline();
        var identity = request.membershipNumber() == null ? null : core.getSessionDetails(id).membershipAtEntry();
        String user = request.membershipNumber() == null ? "Visitor" : identity == null ? "Member"
                : identity.category().name().charAt(0) + identity.category().name().substring(1).toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
        String label = scenarioName == null ? user : scenarioName.startsWith(user) ? scenarioName : user + " · " + scenarioName;
        journey.add(id, new Step(detection, Stage.DETECTION, "Classified · " + car.kind()
                + (request.membershipNumber() == null ? " · Visitor (no badge)" : " · Badge / barcode · " + user), null,
                label + " · " + car.kind().name().toLowerCase(java.util.Locale.ROOT) + " · " + destination));
        journey.add(id, new Step(detection, Stage.DETECTION, destination + (request.chargingRequired() ? " · charging" : "")
                + (request.accessibilityRequired() ? " · accessible" : "") + " · checking eligible bays"));
        journey.add(id, new Step(clock.instant(), Stage.ENTRANCE, "Directions · " + entry.directions()));
    }

    private void enter(TrafficScenario.Flow flow, Hall hall, String plate) {
        Visit visit;
        try {
            visit = admit(entranceFor(flow), exitFor(flow), plate, "US", flow.cameraDimensions(), vehicle ->
                    new EntryRequest(UUID.randomUUID(), vehicle, flow.flightNumber(), hall, flow.airline(), null,
                            flow.membershipNumber(), flow.chargingRequired(), flow.accessibilityRequired(),
                            flow.tariffOptionId(), entranceFor(flow)), flow.parkingSeconds(), flow.toExitSeconds(), flow.scenarioName());
        } catch (ParkingException refusal) {
            if (refusal.code() == ErrorCode.DEVICE_FAILURE) throw refusal;
            synchronized (this) {
                refused++;
                lastRefusal = plate + (flow.membershipNumber() == null ? "" : " / " + flow.membershipNumber())
                        + " · " + refusal.code() + " · " + refusal.getMessage();
                issues.add(lastRefusal);
                attempts.add(new TrafficSimulationRuntime.Attempt(null, plate, flow.scenarioName(), lastRefusal));
            }
            log(plate + " refused: " + refusal.code());
            return;
        }
        synchronized (this) {
            admitted++;
            attempts.add(new TrafficSimulationRuntime.Attempt(visit.entry().sessionId(), plate, flow.scenarioName(), null));
            runVisits.add(new TrafficSimulationRuntime.RunVisit(visit.entry().sessionId(), plate, flow.scenarioName()));
        }
        approachBay(visit, flow.toBaySeconds(), flow.wrongBayId(), flow.wrongBaySeconds(), scenario.simulatePatrol());
    }

    private void approachBay(Visit visit, long seconds, String detour, long dwell, boolean patrol) {
        var entry = visit.entry();
        long delay = scenario.gatePassageSeconds();
        Instant due = openEntrance(entry.sessionId(), delay);
        scenarioVisits.put(entry.sessionId(), visit.vehicle());
        String gateId = entranceFor(entry.sessionId());
        entering.add(gateId);
        Runnable cross = () -> {
            entering.remove(gateId);
            confirmEntrance(entry.sessionId(), visit.vehicle());
            driveToBay(visit, seconds, detour, dwell, patrol);
            resumeWaiting();
        };
        if (delay == 0) cross.run();
        else schedule.at(due, VEHICLE, cross);
    }

    private void driveToBay(Visit visit, long seconds, String detour, long dwell, boolean patrol) {
        var entry = visit.entry();
        log(visit.vehicle().plateNumber() + " entered for " + visit.destination() + ", assigned " + entry.spaceId());
        Instant firstBayAt = clock.instant().plusSeconds(seconds);
        boolean wrongBay = detour != null && !detour.equals(entry.spaceId());
        Instant assignedBayAt = wrongBay ? firstBayAt.plusSeconds(dwell) : firstBayAt;
        journey.add(entry.sessionId(), new Step(clock.instant(), Stage.TO_BAY,
                "Driving to " + (wrongBay ? detour : entry.spaceId()), firstBayAt));
        checkIfLate(visit, AlertView.Type.ARRIVAL_TIMEOUT, session(visit).arrivalDeadline(), assignedBayAt);
        if (wrongBay) {
            schedule.at(firstBayAt, VEHICLE, () -> {
                if (!canPark(session(visit))) {
                    finishVisit(visit);
                    return;
                }
                boolean recorded = observe(visit, detour, true);
                if (patrol && recorded) {
                    // The simulated officer corroborates the observation while the vehicle is present.
                    // Core links the report to the sensor incident and retains the exit review.
                    var report = new mia.parking.dto.SecurityReportRequest(UUID.randomUUID(), clock.instant(),
                            "SIM-PATROL-01", entry.sessionId(), detour, mia.parking.dto.SecurityReportRequest.Type.WRONG_BAY,
                            visit.vehicle().plateNumber() + " observed in " + detour + " instead of " + entry.spaceId());
                    core.reportSecurityObservation(report);
                    journey.add(entry.sessionId(), new Step(report.observedAt(), Stage.BAY,
                            "Patrol report · " + report.note()));
                    log("SIM-PATROL-01 · " + report.note());
                }
                schedule.at(assignedBayAt, VEHICLE, () -> {
                    if (recorded) observe(visit, detour, false);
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
        if (visit.guided()) {
            exitDrives.put(session.sessionId(), visit.toExitSeconds());
            finishVisit(visit);
            return;
        }
        Instant leavesAt = clock.instant().plusSeconds(visit.parkingSeconds());
        checkIfLate(visit, AlertView.Type.PARKING_OVERTIME,
                clock.instant().plus(visit.entry().resolvedDuration()), leavesAt);
        schedule.at(leavesAt, VEHICLE, () -> leaveBay(visit));
    }

    private void leaveBay(Visit visit) {
        if (!observe(visit, visit.entry().spaceId(), false)) {
            finishVisit(visit);
            return;
        }
        var due = approachExit(visit.entry().sessionId(), visit.toExitSeconds(), () -> {
            String gateId = exitFor(visit.entry().sessionId());
            exitQueues.get(gateId).addLast(visit);
            startNextExit(gateId);
        });
        checkIfLate(visit, AlertView.Type.EXIT_TIMEOUT, session(visit).exitDeadline(), due);
    }

    // Serialize each lane independently; one busy or blocked exit must not hold up another.
    private void startNextExit(String gateId) {
        var queue = exitQueues.get(gateId);
        if (exiting.contains(gateId) || queue.isEmpty()) return;
        var visit = queue.removeFirst();
        try {
            var session = readExit(visit.vehicle(), visit.entry().sessionId());
            if (session.amountDue().signum() > 0) {
                checkClosing();
                var payment = core.payAtExit(new PaymentRequest(UUID.randomUUID(), session.sessionId(), session.amountDue(),
                        session.currency(), PaymentMethod.CARD), gateId);
                if (payment.status() != PaymentStatus.PAID)
                    throw new ParkingException(ErrorCode.PAYMENT_REQUIRED, "Simulated payment declined");
            }
            long delay = scenario.gatePassageSeconds();
            Instant due = openExit(session.sessionId(), delay);
            exiting.add(gateId);
            Runnable cross = () -> {
                try {
                    confirmExit(session.sessionId(), visit.vehicle());
                } catch (ParkingException refusal) {
                    recordBlockedExit(visit, refusal);
                }
                // A revoked passage is an unresolved visit, not a failed traffic worker.
                exiting.remove(gateId);
                finishExit(visit);
            };
            if (delay == 0) cross.run();
            else schedule.at(due, VEHICLE, cross);
        } catch (ParkingException refusal) {
            recordBlockedExit(visit, refusal);
            finishExit(visit);
        }
    }

    private void recordBlockedExit(Visit visit, ParkingException refusal) {
        journey.add(visit.entry().sessionId(), new Step(clock.instant(), Stage.EXIT, "Exit blocked · " + refusal.getMessage()));
        log(visit.vehicle().plateNumber() + " exit blocked: " + refusal.getMessage());
    }

    private void finishExit(Visit visit) {
        finishVisit(visit);
        String gateId = exitFor(visit.entry().sessionId());
        if (!exitQueues.get(gateId).isEmpty()) schedule.at(clock.instant(), VEHICLE, () -> startNextExit(gateId));
    }

    private Instant openEntrance(UUID sessionId, long delay) {
        checkClosing();
        journey.add(sessionId, new Step(clock.instant(), Stage.ENTRANCE, "Requesting entrance gate opening"));
        String gateId = entranceFor(sessionId);
        core.requestEntrance(sessionId, gateId);
        if (!entrances.get(gateId).gate().isOpen()) throw new IllegalStateException("Entrance did not open");
        var now = clock.instant();
        var due = now.plusSeconds(delay);
        journey.add(sessionId, new Step(now, Stage.OPEN, "Entrance gate opened · " + gateId, due));
        return due;
    }

    private void confirmEntrance(UUID sessionId, Vehicle vehicle) {
        checkClosing();
        var lane = entrances.get(entranceFor(sessionId));
        lane.terminal().simulateEntrancePassage(sessionId, vehicle);
        verifyDevices();
        journey.add(sessionId, new Step(clock.instant(), Stage.CROSSING, "Vehicle crossed entrance"));
        if (lane.gate().isOpen()) throw new IllegalStateException("Entrance stayed open after crossing");
        journey.add(sessionId, new Step(clock.instant(), Stage.TO_BAY, "Entrance gate closed after crossing"));
    }

    SessionView scanExit(String plate, String country) { return scanExit(scenario.exitGateId(), plate, country); }

    SessionView scanExit(String gateId, String plate, String country) {
        checkClosing();
        requireLane(exits, gateId, "exit");
        startDevices();
        if (exiting.contains(gateId)) throw new ParkingException(ErrorCode.INVALID_STATE, "Exit gate occupied by a crossing vehicle");
        for (var visit : scenarioVisits.entrySet()) {
            if (visit.getValue().plateNumber().equalsIgnoreCase(plate) && visit.getValue().countryCode().equalsIgnoreCase(country)
                    && !exitFor(visit.getKey()).equals(gateId)) {
                var status = session(visit.getKey()).status();
                // An obsolete arrival cannot dictate the route of a no-show or a later visit by the same car.
                if (status != SessionStatus.CANCELLED && status != SessionStatus.CLOSED)
                    throw new ParkingException(ErrorCode.INVALID_STATE, "Automatic visit is travelling to " + exitFor(visit.getKey()));
            }
        }
        var match = matchExit(gateId, plate, country);
        exitRoutes.put(match.sessionId(), gateId);
        // An observed plate supersedes estimated travel. Automatic trips still need their exit task.
        var arrival = approachingExit.remove(match.sessionId());
        if (arrival != null && !scenarioVisits.containsKey(match.sessionId())) schedule.cancelVehicle(arrival);
        return match;
    }

    private SessionView matchExit(String gateId, String plate, String country) {
        var scan = clock.instant();
        var match = exits.get(gateId).sensor().readApproach(core, plate, country);
        journey.add(match.sessionId(), new Step(scan, Stage.EXIT, "Exit reader · " + gateId + " · scanning plate"));
        journey.add(match.sessionId(), new Step(clock.instant(), Stage.EXIT, "Exit plate matched · " + plate));
        return match;
    }

    private SessionView readExit(Vehicle vehicle, UUID expectedSession) {
        checkClosing();
        var bill = matchExit(exitFor(expectedSession), vehicle.plateNumber(), vehicle.countryCode());
        if (!bill.sessionId().equals(expectedSession))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Exit reader identified a different visit");
        return bill;
    }

    private Instant openExit(UUID sessionId, long delay) {
        checkClosing();
        journey.add(sessionId, new Step(clock.instant(), Stage.EXIT, "Checking payment, security and exit deadline"));
        String gateId = exitFor(sessionId);
        core.requestExit(sessionId, gateId);
        if (!exits.get(gateId).gate().isOpen()) throw new IllegalStateException("Exit did not open");
        var now = clock.instant();
        var due = now.plusSeconds(delay);
        journey.add(sessionId, new Step(now, Stage.EXIT_OPEN, "Exit gate open · " + gateId + " · passage authorized", due));
        return due;
    }

    private void confirmExit(UUID sessionId, Vehicle vehicle) {
        checkClosing();
        // Core uses this monitor for authorization withdrawal too. Keep the driver's
        // final check and observation together so a concurrent patrol decision cannot
        // close the barrier between them. Real sensor events still go directly to Core.
        String gateId = exitFor(sessionId);
        var lane = exits.get(gateId);
        synchronized (core) {
            requireOpenExit(sessionId);
            try {
                // A previously opened gate may now have an expired deadline or new debt.
                core.requestExit(sessionId, gateId);
            } catch (ParkingException refusal) {
                if (lane.gate().operationalStatus() == DeviceView.Status.ONLINE)
                    lane.gate().command(mia.parking.domain.GateCommand.CLOSE);
                throw refusal;
            }
            requireOpenExit(sessionId);
            lane.sensor().simulateExit(sessionId, vehicle);
            verifyDevices();
            if (lane.gate().isOpen() || session(sessionId).status() != SessionStatus.CLOSED)
                throw new IllegalStateException("Physical exit did not close the gate and visit");
        }
        journey.add(sessionId, new Step(clock.instant(), Stage.PASSED, "Exit sensor confirmed passage · gate closed"));
        log(vehicle.plateNumber() + " closed at " + gateId);
    }

    private void requireOpenExit(UUID sessionId) {
        if (!exits.get(exitFor(sessionId)).gate().isOpen() || !matched(exitFor(sessionId), sessionId))
            throw new ParkingException(ErrorCode.INVALID_STATE,
                    "Exit authorization changed; read the plate and request release again after review");
    }

    SessionView continueSession(UUID sessionId, SessionStatus expected) {
        return continueSession(sessionId, expected, false);
    }

    SessionView passExit(UUID sessionId, SessionStatus expected, String gateId) {
        requireLane(exits, gateId, "exit");
        if (expected != SessionStatus.AWAITING_EXIT && expected != SessionStatus.CANCELLED)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Select a departing visit");
        if (!matched(gateId, sessionId))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Read this vehicle's plate at the selected exit first");
        // A no-show may still have an obsolete arrival task queued. Core must approve
        // its departure below; that task must not prevent an observed exit meanwhile.
        if (expected != SessionStatus.CANCELLED && driving(sessionId))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Wait for this vehicle's scheduled journey to finish");
        exitRoutes.put(sessionId, gateId);
        return continueSession(sessionId, expected, false);
    }

    private static void requireLane(Map<String, ?> lanes, String id, String role) {
        if (!lanes.containsKey(id)) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown simulated " + role + ": " + id);
    }

    private SessionView continueSession(UUID sessionId, SessionStatus expected, boolean drive) {
        checkClosing();
        SessionView current = session(sessionId);
        if (current.status() != expected)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Parking session is now " + current.status());
        if (expected == SessionStatus.CLOSED)
            throw new ParkingException(ErrorCode.INVALID_STATE, "This parking session has ended");
        // A pending scenario arrival will recheck the reservation after a no-show.
        if (expected != SessionStatus.CANCELLED && driving(sessionId))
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
                    if (details.entrancePassedAt() == null) {
                        String gateId = details.originalRequest().entranceGateId();
                        if (gateId != null) {
                            requireLane(entrances, gateId, "entrance");
                            entranceRoutes.put(sessionId, gateId);
                        }
                        openEntrance(sessionId, 0);
                        confirmEntrance(sessionId, vehicle);
                    }
                    observeAssignedBay(current, vehicle, true);
                }
                case PARKED -> {
                    requireOnlineBay(current.spaceId());
                    observeAssignedBay(current, vehicle, false);
                    Long seconds = exitDrives.remove(sessionId);
                    if (drive) approachExit(sessionId, seconds == null ? scenario.guidedToExitSeconds() : seconds, () -> {});
                }
                case AWAITING_EXIT, CANCELLED -> {
                    openExit(sessionId, 0);
                    confirmExit(sessionId, vehicle);
                }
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
        if (!observe(id, vehicle, bayId, bayId, present))
            throw new ParkingException(ErrorCode.INVALID_STATE, "The bay observation was not accepted at " + bayId);
        SessionStatus target = present ? SessionStatus.PARKED : SessionStatus.AWAITING_EXIT;
        if (session(id).status() != target)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Observation did not move the visit to " + target);
    }

    private void recordObservation(BayDevices bay, UUID id, Vehicle vehicle, String bayId, boolean present) {
        Instant at = clock.instant();
        bay.observe(id, vehicle, present);
        journey.add(id, new Step(at, Stage.BAY, "Bay camera · " + vehicle.plateNumber() + " at " + bayId));
        journey.add(id, new Step(at, Stage.BAY, "Sensor · " + (present ? "arrival" : "departure") + " at " + bayId));
    }

    private boolean observe(Visit visit, String bayId, boolean present) {
        return observe(visit.entry().sessionId(), visit.vehicle(), visit.entry().spaceId(), bayId, present);
    }

    private boolean observe(UUID id, Vehicle vehicle, String assigned, String bayId, boolean present) {
        var bay = bays.get(bayId);
        String observed = vehicle.plateNumber() + (present ? " arrived at " : " left ") + bayId;
        if (present && core.dashboard().spaces().stream()
                .anyMatch(s -> s.spaceId().equals(bayId) && s.occupancy() == OccupancyStatus.OCCUPIED)) {
            journey.add(id, new Step(clock.instant(), Stage.BAY, "Already occupied · " + bayId));
            log(vehicle.plateNumber() + " could not park at occupied bay " + bayId);
            return false;
        }
        if (!bay.isOnline()) {
            journey.add(id, new Step(clock.instant(), Stage.BAY, "Observation missed · device fault at " + bayId));
            log(observed + " (observation missed during device fault)");
            return false;
        }
        checkClosing();
        recordObservation(bay, id, vehicle, bayId, present);
        try {
            verifyDevices();
        } catch (IllegalStateException rejection) {
            if (!present || !(rejection.getCause() instanceof ParkingException problem)
                    || (problem.code() != ErrorCode.DEADLINE_EXCEEDED && problem.code() != ErrorCode.INVALID_STATE)
                    || canPark(session(id))) throw rejection;
            log(observed + " (arrival window closed before the observation was accepted)");
            return false;
        }
        if (present) {
            boolean correct = bayId.equals(assigned);
            journey.add(id, new Step(clock.instant(), Stage.BAY, correct
                    ? "Confirmed · vehicle matches reserved bay" : "Wrong bay · " + bayId + " instead of " + assigned));
        }
        log(observed);
        return true;
    }

    private void fault(TrafficScenario.BayFault fault) {
        fired.add(fault);
        savePending();
        var bay = bays.get(fault.spaceId());
        var device = fault.device() == TrafficScenario.BayDevice.CAMERA ? bay.camera() : bay.sensor();
        if (device.operationalStatus() == DeviceView.Status.OFFLINE) return;
        Instant repairAt = clock.instant().plusSeconds(fault.repairAfterSeconds());
        repairTimes.merge(device.deviceId(), repairAt, (first, second) -> first.isAfter(second) ? first : second);
        checkClosing();
        device.reportFault("Scheduled failure at " + fault.spaceId());
        verifyDevices();
        deviceEvent(device.deviceId() + " FAULT. Bay disabled.");
        schedule.at(repairAt, REPAIR, () -> {
            if (!repairTimes.remove(device.deviceId(), repairAt)) return;
            checkClosing();
            device.completeSelfTest();
            verifyDevices();
            deviceEvent(device.deviceId() + " passed its self-test");
            if (bay.isOnline()) {
                checkClosing();
                core.setSpaceOperation(fault.spaceId(), OperationalStatus.ENABLED);
                deviceEvent(fault.spaceId() + " re-enabled by the simulated operator");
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
