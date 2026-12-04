/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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

    @Test void configuredTrafficOverlapsAndKeepsOtherCarsMovingThroughAnomalies() throws Exception {
        var layout = AirportLayout.load(OPERATIONS);
        var scenario = TrafficScenario.load(Path.of("files/config/traffic-scenario.json"));
        var log = new ArrayList<String>();
        var core = TrafficSimulationDemo.run(layout, PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                scenario, log::add);
        var visits = visits(core);
        assertEquals(8, visits.size());
        assertEquals(6, visits.stream().filter(v -> v.session().status() == SessionStatus.CLOSED).count());
        var first = byPlate(visits, "FLOW-1-1");
        var commercial = byPlate(visits, "FLOW-2-1");
        assertTrue(first.session().parkingStartTime().isBefore(commercial.session().parkingStartTime()));
        assertTrue(commercial.session().exitTime().isBefore(first.session().leaveSpaceTime()));
        assertEquals("H2", commercial.originalRequest().hall().id());
        assertEquals(VehicleKind.COMMERCIAL, commercial.session().vehicle().kind());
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
        var scenario = new TrafficScenario(0, "EAST", "WEST", List.of(flow(7, 0), flow(1, 45)), List.of());
        var layout = AirportLayout.load(SIX_BAY);
        var core = TrafficSimulationDemo.run(layout, PricingConfig.load(STANDARD), scenario, log::add);
        var visits = visits(core);
        assertEquals(7, visits.size());
        assertTrue(visits.stream().allMatch(v -> "EAST".equals(v.entranceGateId()) && "WEST".equals(v.exitGateId())));
        assertTrue(visits.stream().allMatch(v -> v.session().status() == SessionStatus.CLOSED));
        assertEquals(2, visits.stream().map(v -> v.entrancePassedAt()).distinct().count());
        assertEquals(1, log.stream().filter(s -> s.contains("FLOW-1-7 refused: NO_SPACE_AVAILABLE")).count());
        assertTrue(byPlate(visits, "FLOW-2-1").session().parkingStartTime()
                .isAfter(byPlate(visits, "FLOW-1-1").session().exitTime()));
    }

    @Test void aBayFaultSuppressesAnUnobservableArrivalWithoutInventingAnOccupancy() throws Exception {
        var log = new ArrayList<String>();
        var fault = new TrafficScenario.BayFault("A-G01-001", TrafficScenario.BayDevice.CAMERA, 1, 19);
        var scenario = new TrafficScenario(0, "WEST", "EAST", List.of(flow(1, 0), flow(1, 180)), List.of(fault));
        var core = TrafficSimulationDemo.run(AirportLayout.load(SIX_BAY), PricingConfig.load(STANDARD), scenario, log::add);
        var visits = visits(core);
        var missed = byPlate(visits, "FLOW-1-1").session();
        var later = byPlate(visits, "FLOW-2-1").session();
        assertNull(missed.parkingStartTime());
        assertEquals(SessionStatus.CANCELLED, missed.status());
        assertEquals(missed.spaceId(), later.spaceId());
        assertEquals(SessionStatus.CLOSED, later.status());
        assertTrue(log.stream().anyMatch(s -> s.contains("FLOW-1-1 arrived at A-G01-001 (observation missed")));
    }

    @Test void pacedPlaybackWaitsAndKeepsTheLogicalTimeAndOrderOfTiedActions() throws Exception {
        var clock = new OperationsDemoClock();
        var timeline = new TrafficTimeline(clock, 20);
        Instant tiedTime = clock.instant().plusSeconds(1);
        var order = new ArrayList<Integer>();
        timeline.at(tiedTime, () -> order.add(1));
        timeline.at(tiedTime, () -> order.add(2));

        long startNanos = System.nanoTime();
        timeline.play(() -> assertEquals(tiedTime, clock.instant()));
        assertTrue(System.nanoTime() - startNanos >= Duration.ofMillis(50).toNanos());
        assertEquals(List.of(1, 2), order);
    }

    private static TrafficScenario.Flow flow(int count, long startSeconds) {
        return new TrafficScenario.Flow(count, startSeconds, 0, "H1", VehicleKind.CAR, 5, 30, 5, null, null, 0);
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
