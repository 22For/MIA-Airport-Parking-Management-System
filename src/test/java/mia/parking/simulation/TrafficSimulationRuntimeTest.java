/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.persistence.CoreStore;
import mia.parking.core.persistence.ParkingSnapshot;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.ErrorCode;
import mia.parking.domain.Hall;
import mia.parking.domain.OperationalStatus;
import mia.parking.domain.PaymentMethod;
import mia.parking.domain.SessionStatus;
import mia.parking.domain.Vehicle;
import mia.parking.domain.VehicleKind;
import mia.parking.dto.CoreRecord;
import mia.parking.dto.DashboardView;
import mia.parking.dto.DeviceView;
import mia.parking.dto.EntryRequest;
import mia.parking.dto.IncidentResolutionRequest;
import mia.parking.dto.PaymentRequest;
import mia.parking.gui.ParkingViewListener;
import mia.parking.service.ParkingException;
import mia.parking.simulation.TrafficSimulationRuntime.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TrafficSimulationRuntimeTest {
    private static final Instant START = Instant.parse("2027-01-31T08:30:00Z");
    private static final Path AIRPORT = Path.of("src/test/resources/six-bay-airport.json");
    private static final Path PRICE = Path.of("files/config/pricing-standard.json");

    @Test void editScenarioPauseAndResumeWithoutAdvancingDeadlines() throws Exception {
        var source = new TestClock();
        var clock = new mia.parking.core.SimulationClock(source, START, 1);
        var core = core(AirportLayout.load(AIRPORT), clock);
        var initial = scenario(List.of(flow(1, 0, 5, 5)));
        try (var runtime = new TrafficSimulationRuntime(core, clock, initial, Optional::empty, ignored -> {})) {
            String json = runtime.scenarioJson();
            assertEquals(initial, TrafficScenario.parse(json));
            assertThrows(IllegalArgumentException.class, () -> runtime.configure(json.replace("WEST", "OTHER")));
            assertThrows(IllegalArgumentException.class, () -> runtime.configure(json.replace("H1", "H9")));
            assertEquals(json, runtime.scenarioJson());
            runtime.configure(scenario(List.of(flow(2, 0, 5, 5))).json());
            assertEquals(2, runtime.plannedVehicles());
            runtime.start();
            await(() -> runtime.results().admitted() == 1);
            runtime.setPaused(true);
            assertTrue(runtime.paused());
            source.advance(Duration.ofDays(1));
            assertEquals(START, clock.instant());
            assertThrows(IllegalStateException.class, () -> runtime.configure(json));
            runtime.setPaused(false);
            advanceUntil(source, () -> runtime.status().state() == State.IDLE);
            assertEquals(2, runtime.results().closed());
            assertEquals(2, history(core, clock).size());
        }
    }

    @Test void unknownMemberDoesNotPreventLaterAdmissions() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var initial = scenario(List.of(flow(1, 0, 5, 5), flow(1, 10, 5, 5)));
        try (var runtime = new TrafficSimulationRuntime(core, clock, initial, Optional::empty, ignored -> {})) {
            var json = runtime.scenarioJson().replaceFirst("\"hallId\"", "\"membershipNumber\":\"NO-SUCH-MEMBER\", \"hallId\"");
            runtime.configure(runtime.validateScenario(json));
            assertTrue(runtime.membershipWarnings().stream().anyMatch(line -> line.contains("NO-SUCH-MEMBER")));
            runtime.start();
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
            assertEquals(1, runtime.results().refused());
            assertEquals(1, runtime.results().closed());
            assertFalse(runtime.results().lastRefusal().isBlank());
            assertEquals(1, runtime.runIssues().size());
            assertTrue(runtime.runIssues().getFirst().contains("NO-SUCH-MEMBER"));
        }
    }

    @Test void guidedAndAutomaticUseSameDevicesFeesAndJourney() throws Exception {
        var paths = new java.util.ArrayList<List<JourneyTrace.Stage>>();
        var charges = new java.util.ArrayList<java.math.BigDecimal>();
        for (boolean guided : List.of(true, false)) {
            var clock = new TestClock();
            var service = core(AirportLayout.load(AIRPORT), clock);
            try (var runtime = new TrafficSimulationRuntime(service, clock, scenario(List.of(flow(1, 0, 5, 5))),
                    Optional::empty, ignored -> {})) {
                if (guided) awaitResult(runtime.guide(manualEntry("DRIVER"),
                        new TrafficSimulationRuntime.DriveOptions(null, 5, null, 0, 5)));
                else runtime.start();
                advanceUntil(clock, () -> service.dashboard().activeSessions().stream().anyMatch(v -> v.status() == SessionStatus.PARKED));
                var parked = service.dashboard().activeSessions().getFirst();
                var id = parked.sessionId();
                if (guided) {
                    await(() -> runtime.status().state() == State.IDLE);
                    clock.advance(Duration.ofSeconds(30));
                    awaitResult(runtime.driveToExit(id));
                    advanceUntil(clock, () -> !runtime.ownsJourney(id));
                    var bill = awaitResult(runtime.scanExit("DRIVER", "GB"));
                    if (bill.amountDue().signum() > 0) service.payAtExit(new PaymentRequest(UUID.randomUUID(), id,
                            bill.amountDue(), bill.currency(), PaymentMethod.CARD), "EAST");
                    awaitResult(runtime.continueSession(id, SessionStatus.AWAITING_EXIT));
                } else advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
                assertEquals(SessionStatus.CLOSED, service.findSession(id).orElseThrow().status());
                paths.add(runtime.journeySteps(id).stream().map(JourneyTrace.Step::stage).toList());
                charges.add(service.getSessionDetails(id).charge().parkingTotal());
            }
        }
        assertEquals(paths.getFirst(), paths.getLast());
        assertEquals(charges.getFirst(), charges.getLast());
    }

    @Test void manualTrafficCanJoinARunWithoutInflatingAutomaticResults() throws Exception {
        var clock = new TestClock();
        var service = core(AirportLayout.load(AIRPORT), clock);
        var config = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 0, 5, 5)), List.of(), 2, 0);
        try (var runtime = new TrafficSimulationRuntime(service, clock, config, Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> runtime.results().admitted() == 1);
            var invalid = new TrafficSimulationRuntime.DriveOptions(null, 5, "MISSING", 10, 5);
            assertEquals(ErrorCode.INVALID_REQUEST, rejection(runtime.guide(manualEntry("BAD"), invalid)).code());
            var entry = awaitResult(runtime.guide(manualEntry("JOIN")));
            assertEquals(2, service.dashboard().activeSessions().size());
            assertEquals(ErrorCode.INVALID_STATE, rejection(runtime.guide(manualEntry("FULL"))).code());
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
            assertEquals(1, runtime.results().closed());
            assertEquals(SessionStatus.PARKED, service.findSession(entry.sessionId()).orElseThrow().status());
        }
    }

    @Test void readerObservationReplacesThePendingDriveWithoutPassingTheGate() throws Exception {
        var clock = new TestClock();
        var service = core(AirportLayout.load(AIRPORT), clock);
        try (var runtime = new TrafficSimulationRuntime(service, clock, scenario(List.of(flow(1, 0, 5, 5))),
                Optional::empty, ignored -> {})) {
            var id = awaitResult(runtime.guide(manualEntry("READER"))).sessionId();
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
            awaitResult(runtime.advanceVisit(id, SessionStatus.PARKED));
            assertTrue(runtime.ownsJourney(id));
            assertEquals(ErrorCode.INVALID_REQUEST, rejection(runtime.scanExit("OTHER", "GB")).code());
            assertTrue(runtime.ownsJourney(id));
            var scanned = awaitResult(runtime.scanExit("READER", "GB"));
            assertEquals(id, scanned.sessionId());
            assertEquals(SessionStatus.AWAITING_EXIT, scanned.status());
            await(() -> runtime.status().state() == State.IDLE);
            assertFalse(runtime.ownsJourney(id));
            assertTrue(runtime.journeySteps(id).getLast().message().startsWith("Exit plate matched"));
            assertTrue(service.exitObservation(id).isEmpty());
            assertFalse(runtime.exitOpen());
        }
    }

    @Test void guidedWrongBayMeasurementsAndLateArrivalReachCore() throws Exception {
        var clock = new TestClock();
        var service = core(AirportLayout.load(Path.of("files/config/airport-operations.json")), clock);
        try (var runtime = new TrafficSimulationRuntime(service, clock, Path.of("files/config/traffic-mixed.json"),
                Optional::empty, ignored -> {})) {
            var drive = new TrafficSimulationRuntime.DriveOptions(new VehicleDimensions(6200, 2280, 2800), 5, "ACCESS-001", 20, 5);
            var entry = awaitResult(runtime.guide(manualEntry("DETOUR"), drive));
            var id = entry.sessionId();
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
            assertEquals(VehicleKind.COMMERCIAL, service.getSessionDetails(id).visit().session().vehicle().kind());
            assertTrue(runtime.journeySteps(id).stream().anyMatch(s -> s.message().startsWith("Wrong bay")));
            assertTrue(service.getIncidents().stream().anyMatch(i -> id.equals(i.incident().sessionId())));
            assertEquals(SessionStatus.PARKED, service.findSession(id).orElseThrow().status());
            var late = awaitResult(runtime.guide(manualEntry("NO-SHOW"),
                    new TrafficSimulationRuntime.DriveOptions(null, 650, null, 0, 5)));
            clock.advance(Duration.ofSeconds(4));
            await(() -> service.getSessionDetails(late.sessionId()).visit().entrancePassedAt() != null);
            clock.advance(Duration.ofSeconds(660));
            service.checkTimeouts();
            await(() -> runtime.status().state() == State.IDLE);
            assertEquals(SessionStatus.CANCELLED, service.findSession(late.sessionId()).orElseThrow().status());
        }
    }

    @Test void individualBayDeviceCommandsReportStatusAndKeepAllocationSafe() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 600, 0, 5)), List.of(), 1, 0);
        String bay = "A-G01-001";
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario, Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> core.getDevices().stream().anyMatch(d -> d.deviceId().equals("camera-" + bay)));
            var rejection = assertThrows(ExecutionException.class, () -> runtime
                    .setBayDeviceActive(bay, DeviceView.DeviceType.CAMERA, false).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(ErrorCode.INVALID_STATE, assertInstanceOf(ParkingException.class, rejection.getCause()).code());
            core.setSpaceOperation(bay, OperationalStatus.DISABLED);
            assertEquals(DeviceView.Status.OFFLINE, runtime.setBayDeviceActive(bay, DeviceView.DeviceType.CAMERA, false)
                    .toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertTrue(core.getDevices().stream().anyMatch(d -> d.deviceId().equals("camera-" + bay)
                    && d.operationalStatus() == DeviceView.Status.OFFLINE));
            assertTrue(core.getDevices().stream().anyMatch(d -> d.deviceId().equals("sensor-" + bay)
                    && d.operationalStatus() == DeviceView.Status.ONLINE));
            var offline = assertThrows(ParkingException.class, () -> core.setSpaceOperation(bay, OperationalStatus.ENABLED));
            assertEquals(ErrorCode.DEVICE_FAILURE, offline.code());
            assertEquals(DeviceView.Status.ONLINE, runtime.setBayDeviceActive(bay, DeviceView.DeviceType.CAMERA, true)
                    .toCompletableFuture().get(5, TimeUnit.SECONDS));
            core.setSpaceOperation(bay, OperationalStatus.ENABLED);
        }
    }

    @Test void arrivalOffsetsStartAfterDeviceRegistration() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var slowStartup = Duration.ofMinutes(3);
        var scenario = new TrafficScenario(0, "WEST", "EAST",
                List.of(flow(1, 0, 0, 5), flow(1, 20, 0, 5)), List.of(), 0, 0);
        try (var subscription = onDeviceStatus(core, device -> {
            if (device.deviceId().equals("traffic-in-gate") && device.operationalStatus() == DeviceView.Status.ONLINE)
                clock.advance(slowStartup);
        }); var runtime = new TrafficSimulationRuntime(core, clock, scenario, Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> core.dashboard().activeSessions().stream().anyMatch(visit -> visit.status() == SessionStatus.PARKED));
            var afterStartup = history(core, clock);
            assertEquals(1, afterStartup.size());
            assertEquals(START.plus(slowStartup), afterStartup.getFirst().session().entryTime());

            clock.advance(Duration.ofSeconds(20));
            await(() -> history(core, clock).size() == 2);
            assertEquals(START.plus(slowStartup).plusSeconds(20), history(core, clock).getLast().session().entryTime());
        }
    }

    @Test void dueBayArrivalRunsBetweenDeviceChecksDuringASlowSweep() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var finishedFirstDevice = new AtomicBoolean();
        var checkedSecondDevice = new CountDownLatch(1);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 0, 20, 5)), List.of(), 1, 10);
        try (var subscription = onDeviceStatus(core, device -> {
            if (device.operationalStatus() != DeviceView.Status.ONLINE || clock.instant().isBefore(START.plusSeconds(10))) return;
            if (device.deviceId().equals("traffic-in-gate") && finishedFirstDevice.compareAndSet(false, true))
                clock.advance(Duration.ofSeconds(10));
            if (device.deviceId().equals("traffic-in-terminal")) {
                var visit = core.dashboard().activeSessions().getFirst();
                if (visit.status() == SessionStatus.ASSIGNED)
                    clock.advance(Duration.between(clock.instant(), visit.arrivalDeadline().plusSeconds(1)));
                checkedSecondDevice.countDown();
            }
        }); var runtime = new TrafficSimulationRuntime(core, clock, scenario, Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> runtime.status().remainingVehicleTasks() > 0);
            clock.advance(Duration.ofSeconds(10));
            assertTrue(checkedSecondDevice.await(5, TimeUnit.SECONDS));
            var visit = history(core, clock).getFirst().session();
            assertEquals(SessionStatus.PARKED, visit.status());
            assertEquals(START.plusSeconds(20), visit.parkingStartTime());
        }
    }

    @Test void duplicateStartAndStopDrainAdmittedCarsAndDropWaitingAndFutureArrivals() throws Exception {
        var clock = new TestClock();
        var layout = AirportLayout.load(AIRPORT);
        var core = core(layout, clock);
        var output = new ConcurrentLinkedQueue<String>();
        var scenario = scenario(List.of(flow(3, 0, 5, 5), flow(1, 15, 5, 5)));
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario, Optional::empty, output::add)) {
            runtime.start();
            runtime.start();
            await(() -> output.stream().filter(s -> s.contains("waiting for a traffic slot")).count() == 2);
            assertEquals(START, clock.instant());
            assertEquals(1, core.dashboard().activeSessions().size());
            assertEquals(1, output.stream().filter(s -> s.contains("Traffic started")).count());
            assertTrue(runtime.status().remainingVehicleTasks() > 0);

            runtime.stop();
            runtime.start();
            assertEquals(State.DRAINING, runtime.status().state());
            UUID parkedVisit = core.dashboard().activeSessions().getFirst().sessionId();
            var draining = assertThrows(IllegalStateException.class,
                    () -> runtime.continueSession(parkedVisit, SessionStatus.ASSIGNED));
            assertTrue(draining.getMessage().contains("Wait for IDLE"));
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);

            var visits = history(core, clock);
            assertEquals(1, visits.size());
            var first = visits.getFirst().session();
            assertEquals(SessionStatus.CLOSED, first.status());
            assertEquals(0, runtime.status().remainingVehicleTasks());
            assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.ONLINE));

            Instant restartedAt = clock.instant();
            runtime.start();
            await(() -> output.stream().anyMatch(s -> s.contains("RUN-2-FLOW-1-1 entered")));
            assertEquals(restartedAt, clock.instant());
            assertEquals(2, history(core, clock).size());
        }
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
    }

    @Test void drainingEndsWithAnUnclosedVisitAfterAnExitTimeout() throws Exception {
        var clock = new TestClock();
        var layout = AirportLayout.load(AIRPORT);
        var core = core(layout, clock);
        try (var runtime = new TrafficSimulationRuntime(core, clock,
                scenario(List.of(flow(1, 0, 0, 930))), Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> core.dashboard().activeSessions().stream().anyMatch(v -> v.status() == SessionStatus.PARKED));
            runtime.stop();
            advanceUntil(clock, () -> core.dashboard().activeSessions().stream()
                    .anyMatch(v -> v.status() == SessionStatus.AWAITING_EXIT));
            clock.advance(Duration.ofMinutes(30));
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
            var visit = history(core, clock).getFirst().session();
            assertEquals(SessionStatus.AWAITING_EXIT, visit.status());
            assertNull(visit.exitTime());
            assertEquals(0, runtime.status().remainingVehicleTasks());
        }
    }

    @Test void integratedTrafficLeavesTimeoutChecksToTheApplicationMonitor() throws Exception {
        var clock = new TestClock();
        var layout = AirportLayout.load(AIRPORT);
        var core = core(layout, clock);
        try (var runtime = new TrafficSimulationRuntime(core, clock,
                scenario(List.of(flow(1, 0, 180, 5))), Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> runtime.status().remainingVehicleTasks() > 0);
            clock.advance(Duration.ofMinutes(10));
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
            var visit = core.dashboard().activeSessions().getFirst();
            assertEquals(SessionStatus.ASSIGNED, visit.status());
            core.checkTimeouts();
            assertEquals(SessionStatus.CANCELLED, core.findSession(visit.sessionId()).orElseThrow().status());
        }
    }

    @Test void closeCancelsPendingWorkAndWaitsForAnInFlightCoreCommitWithoutInterruptingIt() throws Exception {
        var clock = new TestClock();
        var layout = AirportLayout.load(AIRPORT);
        var store = new BlockingEntryStore();
        var core = EntryParkingService.initialize(store, layout, clock, PricingConfig.load(PRICE),
                Duration.ofMinutes(10), Duration.ofMinutes(15));
        var runtime = new TrafficSimulationRuntime(core, clock, scenario(List.of(flow(2, 0, 5, 5))),
                Optional::empty, ignored -> {});
        Thread closer = null;
        try {
            runtime.start();
            assertTrue(store.inCommit.await(5, TimeUnit.SECONDS));
            closer = Thread.ofPlatform().daemon().start(runtime::close);
            await(() -> {
                try {
                    runtime.start();
                    return false;
                } catch (IllegalStateException expected) {
                    return true;
                }
            });
            assertTrue(closer.isAlive());
            assertFalse(store.wasInterrupted.get());
        } finally {
            store.finishCommit.countDown();
            runtime.close();
            if (closer != null) assertTrue(closer.join(Duration.ofSeconds(5)));
        }
        assertFalse(store.wasInterrupted.get());
        assertEquals(State.CLOSED, runtime.status().state());
        assertEquals(0, runtime.status().remainingVehicleTasks());
        var visits = history(core, clock);
        assertEquals(1, visits.size());
        assertNull(visits.getFirst().entrancePassedAt());
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
    }

    @Test void aCoreMonitorFailureStopsTrafficAndSurfacesItsReason() throws Exception {
        var clock = new TestClock();
        var layout = AirportLayout.load(AIRPORT);
        var core = core(layout, clock);
        var failure = new AtomicReference<RuntimeException>();
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario(List.of(flow(1, 0, 5, 5))),
                () -> Optional.ofNullable(failure.get()), ignored -> {})) {
            runtime.start();
            await(() -> runtime.status().remainingVehicleTasks() > 0);
            failure.set(new IllegalStateException("Storage unavailable"));
            await(() -> runtime.status().state() == State.FAILED);
            assertTrue(runtime.status().failureMessage().contains("Storage unavailable"));
            assertEquals(0, runtime.status().remainingVehicleTasks());
            assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
            assertThrows(IllegalStateException.class, runtime::start);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void idleRuntimeDetectsCoreMonitorFailureAfterFinishingOrDraining(boolean stop) throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var failure = new AtomicReference<RuntimeException>();
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario(List.of(flow(1, 0, 5, 5))),
                () -> Optional.ofNullable(failure.get()), ignored -> {})) {
            runtime.start();
            await(() -> runtime.status().remainingVehicleTasks() > 0);
            if (stop) {
                runtime.stop();
                assertEquals(State.DRAINING, runtime.status().state());
            }
            advanceUntil(clock, () -> runtime.status().state() == State.IDLE);
            assertEquals(SessionStatus.CLOSED, history(core, clock).getFirst().session().status());
            assertEquals(0, runtime.status().remainingVehicleTasks());
            assertFalse(core.getDevices().isEmpty());
            assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.ONLINE));

            failure.set(new IllegalStateException("Storage unavailable while idle"));
            await(() -> runtime.status().state() == State.FAILED);
            assertTrue(runtime.status().failureMessage().contains("Storage unavailable while idle"));
            assertEquals(0, runtime.status().remainingVehicleTasks());
            assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
        }
    }

    @Test void stopDropsFutureFaultsAndAnExistingRepairCanFinishAfterTheRunIsIdle() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var existing = new TrafficScenario.BayFault("A-G01-001", TrafficScenario.BayDevice.SENSOR, 0, 30);
        var pending = new TrafficScenario.BayFault("A-G02-001", TrafficScenario.BayDevice.SENSOR, 5, 30);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 60, 5, 5)),
                List.of(existing, pending), 1, 0);
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario, Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> core.getDevices().stream().anyMatch(d -> d.deviceId().equals("sensor-A-G01-001")
                    && d.operationalStatus() == DeviceView.Status.FAULT));
            runtime.stop();
            await(() -> runtime.status().state() == State.IDLE);
            clock.advance(Duration.ofSeconds(35));
            await(() -> core.dashboard().spaces().stream().anyMatch(s -> s.spaceId().equals("A-G01-001")
                    && s.operation() == OperationalStatus.ENABLED));
            assertEquals(1, core.getAlerts().size());
            assertFalse(core.getAlerts().getFirst().active());
            assertTrue(history(core, clock).isEmpty());
            assertEquals(State.IDLE, runtime.status().state());
        }
    }

    @Test void operatorContinuesTheOriginalVisitOneObservationAtATime() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var entry = core.enter(manualEntry("MANUAL-1"));
        var id = entry.sessionId();
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario(List.of(flow(1, 0, 5, 5))),
                Optional::empty, ignored -> {})) {
            clock.advance(Duration.ofMinutes(1));
            var parked = awaitResult(runtime.continueSession(id, SessionStatus.ASSIGNED));
            assertEquals(SessionStatus.PARKED, parked.status());
            assertEquals(START, parked.entryTime());
            assertEquals(clock.instant(), parked.parkingStartTime());
            var saved = history(core, clock).getFirst();
            assertEquals("GB", saved.session().vehicle().countryCode());
            assertEquals("WEST", saved.entranceGateId());
            assertNotNull(saved.entrancePassedAt());
            assertEquals(ErrorCode.INVALID_STATE, rejection(runtime.continueSession(id, SessionStatus.ASSIGNED)).code());
            assertEquals(parked, core.findSession(id).orElseThrow());

            clock.advance(Duration.ofMinutes(30));
            var departed = awaitResult(runtime.continueSession(id, SessionStatus.PARKED));
            assertEquals(SessionStatus.AWAITING_EXIT, departed.status());
            assertEquals(clock.instant(), departed.leaveSpaceTime());
            assertTrue(departed.amountDue().signum() > 0);
            assertEquals(ErrorCode.PAYMENT_REQUIRED, rejection(runtime.continueSession(id, SessionStatus.AWAITING_EXIT)).code());
            assertTrue(core.exitObservation(id).isEmpty());
            assertTrue(core.getPayments(id).isEmpty());
            core.pay(new PaymentRequest(UUID.randomUUID(), id, departed.amountDue(), departed.currency(), PaymentMethod.CARD));

            clock.advance(Duration.ofMinutes(1));
            assertEquals(ErrorCode.INVALID_STATE, rejection(runtime.continueSession(id, SessionStatus.AWAITING_EXIT)).code());
            awaitResult(runtime.scanExit("MANUAL-1", "GB"));
            var closed = awaitResult(runtime.continueSession(id, SessionStatus.AWAITING_EXIT));
            assertEquals(SessionStatus.CLOSED, closed.status());
            assertEquals(clock.instant(), closed.exitTime());
            assertEquals("EAST", core.exitObservation(id).orElseThrow().gateId());
            assertEquals(ErrorCode.INVALID_STATE, rejection(runtime.continueSession(id, SessionStatus.CLOSED)).code());
            assertEquals(1, core.getPayments(id).size());
            assertEquals(1, history(core, clock).size());
            assertEquals(closed, core.findSession(id).orElseThrow());
            await(() -> runtime.status().state() == State.IDLE);
        }
    }

    @Test void aCancelledScenarioVisitCanExitWithSecurityApprovalWhileArrivalIsStillQueued() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario(List.of(flow(1, 0, 3600, 5))),
                Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> runtime.status().remainingVehicleTasks() > 0);
            var admitted = history(core, clock).getFirst();
            var id = admitted.session().sessionId();
            assertNotNull(admitted.entrancePassedAt());
            clock.advance(Duration.between(clock.instant(), admitted.session().arrivalDeadline().plusSeconds(1)));
            core.checkTimeouts();
            assertEquals(SessionStatus.CANCELLED, core.findSession(id).orElseThrow().status());
            assertEquals(ErrorCode.DEADLINE_EXCEEDED,
                    rejection(runtime.continueSession(id, SessionStatus.CANCELLED)).code());
            assertTrue(core.exitObservation(id).isEmpty());

            extendNoShow(core, id, clock.instant().plusSeconds(60));
            var next = core.enter(manualEntry("NEXT"));
            assertEquals(admitted.session().spaceId(), next.spaceId());
            awaitResult(runtime.scanExit(admitted.session().vehicle().plateNumber(), "US"));
            var closed = awaitResult(runtime.continueSession(id, SessionStatus.CANCELLED));
            assertEquals(SessionStatus.CLOSED, closed.status());
            assertEquals(clock.instant(), closed.exitTime());
            assertNull(closed.parkingStartTime());
            assertNull(closed.leaveSpaceTime());
            assertEquals(SessionStatus.ASSIGNED, core.findSession(next.sessionId()).orElseThrow().status());
            assertEquals(ErrorCode.INVALID_STATE, rejection(runtime.continueSession(id, SessionStatus.CANCELLED)).code());
            assertEquals(closed, core.findSession(id).orElseThrow());
            assertTrue(core.getPayments(id).isEmpty());
        }
    }

    @Test void aCancelledReservationWithoutAnObservedEntranceCannotReportAnExit() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var entry = core.enter(manualEntry("NOT-ADMITTED"));
        var id = entry.sessionId();
        clock.advance(Duration.between(clock.instant(), entry.arrivalDeadline().plusSeconds(1)));
        core.checkTimeouts();
        extendNoShow(core, id, clock.instant().plusSeconds(60));
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario(List.of(flow(1, 0, 5, 5))),
                Optional::empty, ignored -> {})) {
            assertEquals(ErrorCode.INVALID_STATE, rejection(runtime.continueSession(id, SessionStatus.CANCELLED)).code());
            assertEquals(SessionStatus.CANCELLED, core.findSession(id).orElseThrow().status());
            assertTrue(core.exitObservation(id).isEmpty());
            assertTrue(core.getDevices().isEmpty());
        }
    }

    @Test void aBayFaultBlocksContinuationUntilTheSameDevicesAreRepaired() throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var entry = core.enter(manualEntry("FAULT-1"));
        var fault = new TrafficScenario.BayFault(entry.spaceId(), TrafficScenario.BayDevice.SENSOR, 0, 30);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 60, 5, 5)), List.of(fault), 1, 0);
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario, Optional::empty, ignored -> {})) {
            runtime.start();
            await(() -> core.getDevices().stream().anyMatch(d -> d.locationId().equals(entry.spaceId())
                    && d.operationalStatus() == DeviceView.Status.FAULT));
            assertEquals(ErrorCode.DEVICE_FAILURE,
                    rejection(runtime.continueSession(entry.sessionId(), SessionStatus.ASSIGNED)).code());
            assertNull(history(core, clock).getFirst().entrancePassedAt());
            assertEquals(SessionStatus.ASSIGNED, core.findSession(entry.sessionId()).orElseThrow().status());

            runtime.stop();
            clock.advance(Duration.ofSeconds(35));
            await(() -> runtime.status().state() == State.IDLE && core.getDevices().stream()
                    .allMatch(d -> d.operationalStatus() == DeviceView.Status.ONLINE));
            assertEquals(SessionStatus.PARKED,
                    awaitResult(runtime.continueSession(entry.sessionId(), SessionStatus.ASSIGNED)).status());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void stopDrainsAcceptedObservationsAndCloseCancelsPendingOnes(boolean close) throws Exception {
        var clock = new TestClock();
        var core = core(AirportLayout.load(AIRPORT), clock);
        var first = core.enter(manualEntry("FIRST"));
        var second = core.enter(manualEntry("SECOND"));
        var reachedFirst = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        try (var runtime = new TrafficSimulationRuntime(core, clock, scenario(List.of(flow(1, 0, 5, 5))),
                Optional::empty, line -> {
                    if (!line.contains("FIRST arrived at")) return;
                    reachedFirst.countDown();
                    try {
                        if (!releaseFirst.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test did not release the worker");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                })) {
            var firstResult = runtime.continueSession(first.sessionId(), SessionStatus.ASSIGNED);
            Thread closer = null;
            try {
                assertTrue(reachedFirst.await(5, TimeUnit.SECONDS));
                var duplicate = runtime.continueSession(first.sessionId(), SessionStatus.ASSIGNED);
                var secondResult = runtime.continueSession(second.sessionId(), SessionStatus.ASSIGNED);
                assertEquals(2, runtime.status().remainingVehicleTasks());
                if (close) {
                    closer = Thread.ofPlatform().daemon().start(runtime::close);
                    await(() -> rejectsNewObservation(runtime, second.sessionId()));
                    assertTrue(closer.isAlive());
                } else {
                    runtime.stop();
                    assertEquals(State.DRAINING, runtime.status().state());
                    assertTrue(rejectsNewObservation(runtime, second.sessionId()));
                }
                releaseFirst.countDown();
                assertEquals(SessionStatus.PARKED, awaitResult(firstResult).status());
                assertEquals(awaitResult(firstResult), awaitResult(duplicate));
                if (close) {
                    var rejected = assertThrows(ExecutionException.class, () -> awaitResult(secondResult));
                    assertInstanceOf(java.util.concurrent.CancellationException.class, rejected.getCause());
                    assertEquals(SessionStatus.ASSIGNED, core.findSession(second.sessionId()).orElseThrow().status());
                    assertTrue(closer.join(Duration.ofSeconds(5)));
                    assertEquals(State.CLOSED, runtime.status().state());
                } else {
                    assertEquals(SessionStatus.PARKED, awaitResult(secondResult).status());
                    await(() -> runtime.status().state() == State.IDLE);
                }
                assertEquals(0, runtime.status().remainingVehicleTasks());
            } finally {
                releaseFirst.countDown();
                if (closer != null) assertTrue(closer.join(Duration.ofSeconds(5)));
            }
        }
    }

    private static boolean rejectsNewObservation(TrafficSimulationRuntime runtime, UUID sessionId) {
        try {
            runtime.continueSession(sessionId, SessionStatus.ASSIGNED);
            return false;
        } catch (IllegalStateException unavailable) {
            return true;
        }
    }

    private static EntryRequest manualEntry(String plate) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle(plate, "GB"), null, new Hall("H1"),
                null, null, null, false, false);
    }

    private static void extendNoShow(EntryParkingService core, UUID sessionId, Instant until) {
        var noShow = core.getIncidents().stream().filter(incident -> incident.incident().type() == CoreRecord.IncidentType.NO_SHOW
                && sessionId.equals(incident.incident().sessionId())).findFirst().orElseThrow();
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), noShow.incident().id(), noShow.version(),
                CoreRecord.Action.EXTEND_EXIT, "SECURITY", "Vehicle cleared to leave", until));
    }

    private static <T> T awaitResult(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static ParkingException rejection(CompletionStage<?> stage) {
        return assertInstanceOf(ParkingException.class,
                assertThrows(ExecutionException.class, () -> awaitResult(stage)).getCause());
    }

    private static TrafficScenario scenario(List<TrafficScenario.Flow> flows) {
        return new TrafficScenario(0, "WEST", "EAST", flows, List.of(), 1, 0);
    }

    private static AutoCloseable onDeviceStatus(EntryParkingService core, Consumer<DeviceView> observation) {
        return core.subscribe(new ParkingViewListener() {
            @Override public void onDashboardChanged(DashboardView snapshot) {}
            @Override public void onError(ErrorCode code, String message) {}
            @Override public void onDeviceStatusChanged(DeviceView device) { observation.accept(device); }
        })::close;
    }

    private static TrafficScenario.Flow flow(int count, long start, long toBay, long toExit) {
        return new TrafficScenario.Flow(count, start, 0, "H1", VehicleKind.CAR, toBay, 30, toExit, null, null, 0);
    }

    private static EntryParkingService core(AirportLayout layout, Clock clock) throws Exception {
        return new EntryParkingService(layout, clock, PricingConfig.load(PRICE), Duration.ofMinutes(10),
                Duration.ofMinutes(15), Optional.empty());
    }

    private static List<mia.parking.dto.CoreOperationsView.VisitDetails> history(EntryParkingService core, Clock clock) {
        return core.getVisitHistory(START, clock.instant().plusNanos(1));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long started = System.nanoTime();
        while (!condition.getAsBoolean() && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5))
            Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "Condition did not become true");
    }

    private static void advanceUntil(TestClock clock, BooleanSupplier condition) throws InterruptedException {
        for (int attempt = 0; attempt < 100 && !condition.getAsBoolean(); attempt++) {
            clock.advance(Duration.ofSeconds(5));
            Thread.sleep(35);
        }
        assertTrue(condition.getAsBoolean(), "Condition did not become true as the shared clock advanced");
    }

    private static final class TestClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(START);
        void advance(Duration elapsed) { now.updateAndGet(value -> value.plus(elapsed)); }
        @Override public Instant instant() { return now.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    }

    private static final class BlockingEntryStore implements CoreStore {
        final CountDownLatch inCommit = new CountDownLatch(1);
        final CountDownLatch finishCommit = new CountDownLatch(1);
        final AtomicBoolean wasInterrupted = new AtomicBoolean();

        @Override public Optional<Stored> load() { return Optional.empty(); }
        @Override public long initialize(ParkingSnapshot initial) { return 0; }
        @Override public long commit(long expectedRevision, Change change) {
            if (change.entry() != null) {
                inCommit.countDown();
                try {
                    if (!finishCommit.await(10, TimeUnit.SECONDS))
                        throw new IllegalStateException("Test did not release the commit");
                } catch (InterruptedException ex) {
                    wasInterrupted.set(true);
                    throw new IllegalStateException(ex);
                }
            }
            return expectedRevision + 1;
        }
    }
}
