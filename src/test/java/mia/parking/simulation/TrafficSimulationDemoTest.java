/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import mia.parking.domain.MemberCategory;
import mia.parking.domain.RegisteredUser;
import mia.parking.domain.PaymentMethod;
import mia.parking.dto.MemberUpdateRequest;
import mia.parking.dto.SubscriptionPurchaseRequest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.OccupancyStatus;
import mia.parking.domain.OperationalStatus;
import mia.parking.domain.SessionStatus;
import mia.parking.domain.VehicleKind;
import mia.parking.dto.AlertView;
import mia.parking.dto.CoreOperationsView.VisitDetails;
import mia.parking.dto.CoreRecord;
import mia.parking.dto.DeviceView;
import org.junit.jupiter.api.Test;

class TrafficSimulationDemoTest {
    private static final Path OPERATIONS = Path.of("files/config/airport-operations.json");
    private static final Path SIX_BAY = Path.of("src/test/resources/six-bay-airport.json");
    private static final Path STANDARD = Path.of("files/config/pricing-standard.json");

    @Test void fiveUserGroupsUseRealDiscountsAndMonthlyCoverage() throws Exception {
        var clock = new OperationsDemoClock();
        var core = new EntryParkingService(AirportLayout.load(OPERATIONS), clock,
                PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        for (var group : List.of(MemberCategory.SUBSCRIBER, MemberCategory.AIRPORT_EMPLOYEE,
                MemberCategory.AIRLINE_STAFF, MemberCategory.PROFESSIONAL_TRANSPORT)) {
            String number = "DEMO-" + group.name();
            core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), number,
                    new RegisteredUser(UUID.randomUUID(), group.name(), number), group,
                    clock.instant().minusSeconds(60), clock.instant().plus(Duration.ofDays(90)), true, 0));
        }
        String number = "DEMO-PROFESSIONAL_TRANSPORT";
        var plan = core.monthlyPlans().getFirst();
        core.purchaseOrRenew(new SubscriptionPurchaseRequest(UUID.randomUUID(), number, plan.id(),
                core.findMember(number).orElseThrow().version(), plan.price(), plan.currency(), PaymentMethod.CARD));
        TrafficPlayback.run(core, clock, TrafficScenario.load(Path.of("files/config/traffic-members.json")), ignored -> {});
        var visits = visits(core);
        assertEquals(5, visits.size());
        for (int i = 1; i <= 5; i++) {
            var session = byPlate(visits, "FLOW-" + i + "-1").session();
            assertEquals(SessionStatus.CLOSED, session.status());
            var charge = core.getSessionDetails(session.sessionId()).charge();
            if (i == 1) assertEquals(0, charge.discount().signum());
            else if (i == 5) assertTrue(charge.monthlyCoverage().signum() > 0);
            else assertTrue(charge.discount().signum() > 0);
        }
    }

    @Test void importedMixedFleetUsesEligibleBaysAndCompletesEveryVisit() throws Exception {
        var layout = AirportLayout.load(OPERATIONS);
        var scenario = TrafficScenario.load(Path.of("files/config/traffic-mixed.json"));
        var core = TrafficPlayback.run(layout, PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                TrafficScenario.parse(scenario.json()), ignored -> {});
        var visits = visits(core);
        assertEquals(5, visits.size());
        assertEquals(3, visits.stream().map(v -> v.session().vehicle().kind()).distinct().count());
        assertTrue(byPlate(visits, "FLOW-4-1").session().chargingRequired());
        assertTrue(byPlate(visits, "FLOW-5-1").session().accessibilityRequired());
        for (var visit : visits) {
            var session = visit.session();
            assertEquals(SessionStatus.CLOSED, session.status());
            var space = layout.bays().stream().map(b -> b.space())
                    .filter(b -> b.spaceId().equals(session.spaceId())).findFirst().orElseThrow();
            if (session.chargingRequired()) assertTrue(space.chargingAvailable());
            if (session.accessibilityRequired()) assertTrue(space.accessible());
        }
    }

    @Test void desktopShowcaseExercisesAllVehicleKindsAndZonesWithRealOccupancy() throws Exception {
        var layout = AirportLayout.load(Path.of("files/config/airport-10000.json"));
        var plan = TrafficScenario.load(Path.of("files/config/traffic-showcase.json"));
        var core = TrafficPlayback.run(layout, PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                plan, ignored -> {});
        var rows = visits(core);
        assertEquals(24, rows.size());
        for (var row : rows) {
            assertEquals(row.session().entryTime().plusSeconds(4), row.entrancePassedAt());
            if (row.session().status() == SessionStatus.CLOSED)
                assertTrue(Duration.between(row.session().leaveSpaceTime(), row.session().exitTime()).toSeconds() >= 44);
        }
        assertEquals(21, rows.stream().filter(v -> v.session().status() == SessionStatus.CLOSED).count());
        assertEquals(3, rows.stream().map(v -> v.session().vehicle().kind()).distinct().count());
        assertEquals(3, rows.stream().map(v -> core.getBayDetails(v.session().spaceId()).space().zone()).distinct().count());
        assertTrue(rows.stream().anyMatch(v -> v.session().chargingRequired()));
        assertTrue(rows.stream().anyMatch(v -> v.session().accessibilityRequired()));
        assertTrue(rows.stream().anyMatch(v -> v.session().spaceId().contains("LONG")));
        var at = rows.getFirst().session().entryTime().plusSeconds(120);
        // Four seconds of exclusive passage at the shared gate stagger the arrivals.
        assertEquals(17, rows.stream().map(VisitDetails::session)
                .filter(s -> s.parkingStartTime() != null && !s.parkingStartTime().isAfter(at)
                        && (s.leaveSpaceTime() == null || s.leaveSpaceTime().isAfter(at))).count());
        for (var type : List.of(AlertView.Type.DEVICE_FAULT, AlertView.Type.ARRIVAL_TIMEOUT,
                AlertView.Type.EXIT_TIMEOUT, AlertView.Type.PARKING_OVERTIME)) assertNotNull(alert(core, type));
        assertTrue(core.getIncidents().stream().anyMatch(i -> i.incident().type() == CoreRecord.IncidentType.WRONG_BAY));
    }

    @Test void configuredTrafficOverlapsAndKeepsOtherCarsMovingThroughAnomalies() throws Exception {
        var layout = AirportLayout.load(OPERATIONS);
        var scenario = TrafficScenario.load(Path.of("files/config/traffic-scenario.json"));
        var log = new ArrayList<String>();
        var core = TrafficPlayback.run(layout, PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                scenario, log::add);
        var visits = visits(core);
        assertEquals(8, visits.size());
        assertEquals(5, visits.stream().filter(v -> v.session().status() == SessionStatus.CLOSED).count());
        assertEquals(SessionStatus.AWAITING_EXIT, byPlate(visits, "FLOW-3-1").session().status(),
                "The accessible-bay incident requires a security decision before exit");
        var first = byPlate(visits, "FLOW-1-1");
        var commercial = byPlate(visits, "FLOW-2-1");
        assertTrue(first.session().parkingStartTime().isBefore(commercial.session().parkingStartTime()));
        assertTrue(commercial.session().exitTime().isBefore(first.session().leaveSpaceTime()));
        assertEquals("H2", commercial.originalRequest().hall().id());
        assertEquals(VehicleKind.COMMERCIAL, commercial.session().vehicle().kind());
        var measuredFlow = scenario.flows().get(1);
        assertNull(measuredFlow.vehicleKind());
        assertEquals(new VehicleDimensions(6200, 2280, 2800), measuredFlow.dimensions());
        var assignedBay = layout.bays().stream()
                .filter(bay -> bay.space().spaceId().equals(commercial.session().spaceId()))
                .findFirst().orElseThrow();
        assertTrue(layout.operations().rule(assignedBay.group().groupId()).vehicles().contains(VehicleKind.COMMERCIAL));
        assertNotEquals(first.session().spaceId(), commercial.session().spaceId());
        assertEquals(2, visits.stream().map(v -> layout.bays().stream()
                .filter(b -> b.space().spaceId().equals(v.session().spaceId())).findFirst().orElseThrow().space().zone())
                .distinct().count());

        var lateArrival = byPlate(visits, "FLOW-4-1").session();
        assertEquals(SessionStatus.CANCELLED, lateArrival.status());
        assertNull(lateArrival.parkingStartTime());
        var arrivalAlert = alert(core, AlertView.Type.ARRIVAL_TIMEOUT);
        assertEquals(lateArrival.sessionId(), arrivalAlert.sessionId());
        assertEquals(lateArrival.arrivalDeadline().plusNanos(1), arrivalAlert.raisedAt());
        var lateExit = byPlate(visits, "FLOW-5-1").session();
        assertEquals(SessionStatus.AWAITING_EXIT, lateExit.status());
        assertNull(lateExit.exitTime());
        var exitAlert = alert(core, AlertView.Type.EXIT_TIMEOUT);
        assertEquals(lateExit.sessionId(), exitAlert.sessionId());
        assertEquals(lateExit.exitDeadline().plusNanos(1), exitAlert.raisedAt());

        var wrongBay = core.getIncidents().stream().filter(i -> i.incident().type() == CoreRecord.IncidentType.WRONG_BAY)
                .findFirst().orElseThrow();
        var corrected = byPlate(visits, "FLOW-3-1").session();
        assertEquals(corrected.sessionId(), wrongBay.incident().sessionId());
        assertTrue(wrongBay.cleared());
        assertTrue(wrongBay.incident().at().isBefore(corrected.parkingStartTime()));
        assertNotEquals(wrongBay.incident().spaceId(), corrected.spaceId());

        var faults = core.getAlerts().stream().filter(a -> a.type() == AlertView.Type.DEVICE_FAULT).toList();
        assertEquals(2, faults.size());
        assertTrue(faults.stream().noneMatch(AlertView::active));
        assertTrue(faults.stream().allMatch(a -> first.session().parkingStartTime().isBefore(a.raisedAt())
                && a.resolvedAt().isBefore(first.session().leaveSpaceTime())));
        assertEquals(1, log.stream().filter(s -> s.contains("NEAR-001 re-enabled")).count());
        assertTrue(core.dashboard().spaces().stream().allMatch(s -> s.occupancy() == OccupancyStatus.FREE
                && s.operation() == OperationalStatus.ENABLED));
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
    }

    @Test void aFullAirportRefusesExtraArrivalsAndAcceptsNewTrafficAfterDeparture() throws Exception {
        var log = new ArrayList<String>();
        var scenario = new TrafficScenario(0, "EAST", "WEST", List.of(flow(7, 0), flow(1, 45)), List.of(), 0, 0);
        var layout = AirportLayout.load(SIX_BAY);
        var core = TrafficPlayback.run(layout, PricingConfig.load(STANDARD), scenario, log::add);
        var visits = visits(core);
        assertEquals(7, visits.size());
        assertTrue(visits.stream().allMatch(v -> "EAST".equals(v.entranceGateId()) && "WEST".equals(v.exitGateId())));
        assertTrue(visits.stream().allMatch(v -> v.session().status() == SessionStatus.CLOSED));
        assertEquals(2, visits.stream().map(v -> v.entrancePassedAt()).distinct().count());
        assertEquals(1, log.stream().filter(s -> s.contains("FLOW-1-7 refused: NO_SPACE_AVAILABLE")).count());
        assertTrue(byPlate(visits, "FLOW-2-1").session().parkingStartTime()
                .isAfter(byPlate(visits, "FLOW-1-1").session().exitTime()));
    }

    @Test void excessArrivalsWaitInOrderUntilAnActiveJourneyEnds() throws Exception {
        var log = new ArrayList<String>();
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(2, 0), flow(1, 1)), List.of(), 1, 0);
        var core = TrafficPlayback.run(AirportLayout.load(SIX_BAY), PricingConfig.load(STANDARD), scenario, log::add);
        var visits = visits(core);
        assertEquals(3, visits.size());
        assertTrue(visits.stream().allMatch(v -> v.session().status() == SessionStatus.CLOSED));
        assertEquals(List.of("FLOW-1-1", "FLOW-1-2", "FLOW-2-1"),
                visits.stream().map(v -> v.session().vehicle().plateNumber()).toList());
        assertEquals(visits.get(0).session().exitTime(), visits.get(1).session().entryTime());
        assertEquals(visits.get(1).session().exitTime(), visits.get(2).session().entryTime());
        assertEquals(2, log.stream().filter(line -> line.endsWith("waiting for a traffic slot")).count());
    }

    @Test void aBayFaultSuppressesAnUnobservableArrivalWithoutInventingAnOccupancy() throws Exception {
        var log = new ArrayList<String>();
        var fault = new TrafficScenario.BayFault("A-G01-001", TrafficScenario.BayDevice.CAMERA, 1, 19);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 0), flow(1, 1)), List.of(fault), 1, 0);
        var core = TrafficPlayback.run(AirportLayout.load(SIX_BAY), PricingConfig.load(STANDARD), scenario, log::add);
        var visits = visits(core);
        var missed = byPlate(visits, "FLOW-1-1").session();
        var later = byPlate(visits, "FLOW-2-1").session();
        assertNull(missed.parkingStartTime());
        assertEquals(SessionStatus.CANCELLED, missed.status());
        assertEquals(missed.spaceId(), later.spaceId());
        assertEquals(SessionStatus.CLOSED, later.status());
        assertEquals(missed.arrivalDeadline().plusNanos(1), later.entryTime());
        assertTrue(log.stream().anyMatch(s -> s.contains("FLOW-1-1 arrived at A-G01-001 (observation missed")));
    }

    @Test void aBlockedExitReleasesTheTrafficSlotWhileCoreKeepsTheUnclosedVisit() throws Exception {
        var slowExit = new TrafficScenario.Flow(1, 0, 0, "H1", VehicleKind.CAR, 5, 30, 930, null, null, 0);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(slowExit, flow(1, 1)), List.of(), 1, 0);
        var core = TrafficPlayback.run(AirportLayout.load(SIX_BAY), PricingConfig.load(STANDARD),
                scenario, ignored -> {});
        var visits = visits(core);
        var late = byPlate(visits, "FLOW-1-1").session();
        var later = byPlate(visits, "FLOW-2-1").session();
        assertEquals(SessionStatus.AWAITING_EXIT, late.status());
        assertNull(late.exitTime());
        assertEquals(late.leaveSpaceTime().plusSeconds(930), later.entryTime());
        assertEquals(SessionStatus.CLOSED, later.status());
    }

    @Test void periodicSelfTestsUseSimulatedTimeAndPreserveFaultsUntilRepair() throws Exception {
        var layout = AirportLayout.load(SIX_BAY);
        var clock = new OperationsDemoClock();
        Instant start = clock.instant();
        var core = testCore(layout, clock);
        var fault = new TrafficScenario.BayFault("A-G01-001", TrafficScenario.BayDevice.SENSOR, 11, 16);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 0)), List.of(fault), 0, 10);
        List<List<DeviceView>> ticks = new ArrayList<>();
        TrafficPlayback.run(core, clock, scenario, line -> {
            if (line.contains("Periodic self-test")) ticks.add(core.getDevices());
        });

        assertEquals(4, ticks.size());
        var faultySensor = device(ticks.get(1), "sensor-A-G01-001");
        assertEquals(DeviceView.Status.FAULT, faultySensor.operationalStatus());
        assertEquals(start.plusSeconds(10), faultySensor.lastSelfTestTime());
        var healthyCamera = device(ticks.get(1), "camera-A-G01-001");
        assertEquals(DeviceView.Status.ONLINE, healthyCamera.operationalStatus());
        assertEquals(start.plusSeconds(20), healthyCamera.lastSelfTestTime());
        assertEquals(start.plusSeconds(27), alert(core, AlertView.Type.DEVICE_FAULT).resolvedAt());
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE
                && start.plusSeconds(40).equals(d.lastSelfTestTime())));
        assertEquals(start.plusSeconds(40), clock.instant());
    }

    @Test void interruptingPlaybackCancelsFutureVehiclesRepairsAndSelfTestsAndStopsTheDevices() throws Exception {
        var layout = AirportLayout.load(SIX_BAY);
        var clock = new OperationsDemoClock();
        Instant start = clock.instant();
        var core = testCore(layout, clock);
        var longDrive = new TrafficScenario.Flow(1, 0, 0, "H1", VehicleKind.CAR, 30, 30, 5, null, null, 0);
        var fault = new TrafficScenario.BayFault("A-G02-001", TrafficScenario.BayDevice.SENSOR, 0, 50);
        var scenario = new TrafficScenario(1, "WEST", "EAST", List.of(longDrive, flow(1, 10)), List.of(fault), 1, 20);
        var firstEntered = new CountDownLatch(1);
        var outcome = new AtomicReference<Exception>();
        Thread worker = Thread.ofPlatform().daemon().start(() -> {
            try {
                TrafficPlayback.run(core, clock, scenario, line -> {
                    if (line.contains("FLOW-1-1 entered")) firstEntered.countDown();
                });
            } catch (Exception failure) {
                outcome.set(failure);
            }
        });

        try {
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS), "first vehicle did not enter");
        } finally {
            worker.interrupt();
            assertTrue(worker.join(Duration.ofSeconds(5)), "interrupted playback did not stop");
        }
        assertInstanceOf(InterruptedException.class, outcome.get());
        assertEquals(1, visits(core).size());
        var first = byPlate(visits(core), "FLOW-1-1").session();
        assertEquals(SessionStatus.ASSIGNED, first.status());
        assertNull(first.parkingStartTime());
        assertTrue(alert(core, AlertView.Type.DEVICE_FAULT).active());
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE
                && start.equals(d.lastSelfTestTime())));
        assertEquals(start, clock.instant());
    }

    @Test void pacedPlaybackWaitsAndKeepsTheLogicalTimeAndOrderOfTiedActions() throws Exception {
        var clock = new OperationsDemoClock();
        var schedule = new TrafficSchedule();
        var timeline = new TrafficTimeline(clock, 20, schedule);
        Instant tiedTime = clock.instant().plusSeconds(1);
        var order = new ArrayList<Integer>();
        schedule.at(tiedTime, TrafficSchedule.Type.VEHICLE, () -> order.add(1));
        schedule.at(tiedTime, TrafficSchedule.Type.VEHICLE, () -> order.add(2));

        long startNanos = System.nanoTime();
        timeline.play(() -> assertEquals(tiedTime, clock.instant()), Duration.ZERO, () -> fail("unexpected self-test"));
        assertTrue(System.nanoTime() - startNanos >= Duration.ofMillis(50).toNanos());
        assertEquals(List.of(1, 2), order);
    }

    @Test void theTimelineDiscardsPendingActionsIfInterruptedBeforeAnAction() throws Exception {
        var clock = new OperationsDemoClock();
        var schedule = new TrafficSchedule();
        var timeline = new TrafficTimeline(clock, 0, schedule);
        schedule.at(clock.instant(), TrafficSchedule.Type.VEHICLE, () -> fail("cancelled action ran"));
        schedule.at(clock.instant().plusSeconds(1), TrafficSchedule.Type.VEHICLE, () -> fail("future action ran"));
        assertThrows(InterruptedException.class,
                () -> timeline.play(() -> Thread.currentThread().interrupt(), Duration.ZERO, () -> {}));
        timeline.play(() -> fail("pending work survived interruption"), Duration.ZERO, () -> fail("unexpected self-test"));
    }

    private static TrafficScenario.Flow flow(int count, long startSeconds) {
        return new TrafficScenario.Flow(count, startSeconds, 0, "H1", VehicleKind.CAR, 5, 30, 5, null, null, 0);
    }

    private static EntryParkingService testCore(AirportLayout layout, OperationsDemoClock clock) throws Exception {
        return new EntryParkingService(layout, clock, PricingConfig.load(STANDARD), Duration.ofMinutes(10),
                Duration.ofMinutes(15), Optional.empty());
    }

    private static DeviceView device(List<DeviceView> devices, String deviceId) {
        return devices.stream().filter(d -> deviceId.equals(d.deviceId())).findFirst().orElseThrow();
    }

    private static List<VisitDetails> visits(EntryParkingService core) {
        return core.getVisitHistory(Instant.EPOCH, Instant.parse("2027-02-01T00:00:00Z"));
    }

    private static VisitDetails byPlate(List<VisitDetails> visits, String plate) {
        return visits.stream().filter(v -> v.session().vehicle().plateNumber().equals(plate)).findFirst().orElseThrow();
    }

    private static AlertView alert(EntryParkingService core, AlertView.Type type) {
        return core.getAlerts().stream().filter(a -> a.type() == type).findFirst().orElseThrow();
    }
}
