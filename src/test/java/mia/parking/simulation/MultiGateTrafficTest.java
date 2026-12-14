/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MultiGateTrafficTest {
    @TempDir Path dir;

    @Test void independentLanesQueueAndRecordTheirOwnPassages() throws Exception {
        var clock = new TestClock();
        var core = core(clock);
        var config = config(2);
        try (var run = new TrafficRun(core, clock, config, ignored -> {}, () -> false)) {
            run.resetResults(); run.start("MULTI-");
            advanceUntil(run, clock, () -> run.schedule().nextTime().isAfter(clock.instant()));
            assertEquals(2, core.dashboard().activeSessions().size(), "Both entrances can open at the same instant");
            assertEquals(Set.of("WEST", "NORTH"), run.admissionQueues().stream()
                    .filter(q -> q.waitingVehicles() == 1).map(TrafficSimulationRuntime.AdmissionQueue::entranceGateId)
                    .collect(java.util.stream.Collectors.toSet()));
            assertTrue(core.dashboard().activeSessions().stream().allMatch(s -> run.entranceOpen(s.sessionId())));
            assertEquals(20, core.getDevices().size(), "6 bays × 2 devices + 4 gates × 2 devices");
            advanceUntil(run, clock, () -> run.schedule().nextTime() == null);
            assertEquals(4, run.results().closed());
            assertEquals(0, run.results().unresolved());
            for (var visit : core.getVisitHistory(Instant.EPOCH, clock.instant().plusNanos(1))) {
                boolean north = visit.session().vehicle().plateNumber().contains("FLOW-2");
                assertEquals(north ? "NORTH" : "WEST", visit.entranceGateId());
                assertEquals(north ? "SOUTH" : "EAST", visit.exitGateId());
                assertEquals(1, core.getPayments(visit.session().sessionId()).size());
            }
        }
    }

    @Test void revokedAuthorizationAtOneExitDoesNotReleaseItOrBlockTheOtherExit() throws Exception {
        var clock = new TestClock(); var core = core(clock);
        try (var run = new TrafficRun(core, clock, config(1), ignored -> {}, () -> false)) {
            run.resetResults(); run.start("REVOKE-");
            advanceUntil(run, clock, () -> core.dashboard().activeSessions().size() == 2
                    && core.dashboard().activeSessions().stream().allMatch(s -> run.exitOpen(s.sessionId())));
            var west = core.dashboard().activeSessions().stream().filter(s -> s.plateNumber().contains("FLOW-1")).findFirst().orElseThrow();
            var north = core.dashboard().activeSessions().stream().filter(s -> s.plateNumber().contains("FLOW-2")).findFirst().orElseThrow();
            String other = core.dashboard().spaces().stream().map(SpaceView::spaceId).filter(b -> !b.equals(west.spaceId())).findFirst().orElseThrow();
            core.reportSecurityObservation(new SecurityReportRequest(UUID.randomUUID(), west.parkingStartTime(),
                    "PATROL", west.sessionId(), other, SecurityReportRequest.Type.WRONG_BAY, "Review at EAST"));
            assertFalse(run.exitOpen(west.sessionId()));
            assertTrue(run.exitOpen(north.sessionId()));
            advanceUntil(run, clock, () -> run.schedule().nextTime() == null);
            assertEquals(SessionStatus.AWAITING_EXIT, core.findSession(west.sessionId()).orElseThrow().status());
            assertTrue(core.exitObservation(west.sessionId()).isEmpty());
            assertEquals(SessionStatus.CLOSED, core.findSession(north.sessionId()).orElseThrow().status());
            assertEquals("SOUTH", core.getSessionDetails(north.sessionId()).visit().exitGateId());
            assertEquals(1, run.results().closed()); assertEquals(1, run.results().unresolved());
        }
    }

    @Test void existingReservationUsesItsRecordedEntranceAndSelectedExit() throws Exception {
        var clock = new TestClock(); var core = core(clock);
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("MANUAL", "US"), null,
                new Hall("H1"), null, null, null, false, false, null, "NORTH"));
        try (var run = new TrafficRun(core, clock, config(1), ignored -> {}, () -> false)) {
            run.continueSession(entry.sessionId(), SessionStatus.ASSIGNED);
            assertEquals("NORTH", core.getSessionDetails(entry.sessionId()).visit().entranceGateId());
            clock.now = clock.now.plusSeconds(30);
            run.continueSession(entry.sessionId(), SessionStatus.PARKED);
            var bill = run.scanExit("SOUTH", "MANUAL", "US");
            core.payAtExit(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), bill.amountDue(), bill.currency(), PaymentMethod.CARD), "SOUTH");
            assertThrows(ParkingException.class, () -> run.passExit(entry.sessionId(), SessionStatus.AWAITING_EXIT, "EAST"));
            assertEquals(SessionStatus.CLOSED, run.passExit(entry.sessionId(), SessionStatus.AWAITING_EXIT, "SOUTH").status());
            assertEquals("SOUTH", core.getSessionDetails(entry.sessionId()).visit().exitGateId());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"EAST", "SOUTH"})
    void approvedNoShowCanUseTheSelectedExitBeforeItsOldArrivalTaskRuns(String exitGate) throws Exception {
        var clock = new TestClock(); var core = core(clock);
        var json = (ObjectNode) new ObjectMapper().readTree(config(1).json());
        json.put("gatePassageSeconds", 0);
        json.putArray("flows").addObject().put("count", 1).put("hallId", "H1").put("vehicleKind", "CAR")
                .put("toBaySeconds", 3600).put("parkingSeconds", 30).put("toExitSeconds", 5);
        try (var run = new TrafficRun(core, clock, TrafficScenario.parse(json.toString()), ignored -> {}, () -> false)) {
            run.start("NO-SHOW-");
            advanceUntil(run, clock, () -> run.schedule().nextTime().isAfter(clock.instant()));
            var admitted = core.dashboard().activeSessions().getFirst();
            var id = admitted.sessionId();
            assertNotNull(core.getSessionDetails(id).visit().entrancePassedAt());
            assertEquals(ErrorCode.INVALID_STATE,
                    assertThrows(ParkingException.class, () -> run.scanExit("SOUTH", admitted.plateNumber(), "US")).code(),
                    "A live automatic journey must still follow its configured exit");
            clock.now = admitted.arrivalDeadline().plusSeconds(1);
            core.checkTimeouts();
            assertEquals(SessionStatus.CANCELLED, core.findSession(id).orElseThrow().status());
            assertTrue(run.driving(id), "The obsolete arrival action remains queued");
            assertEquals(ErrorCode.INVALID_STATE,
                    assertThrows(ParkingException.class, () -> run.passExit(id, SessionStatus.CANCELLED, exitGate)).code(),
                    "An approved departure still requires the selected exit's plate reading");
            run.scanExit(exitGate, admitted.plateNumber(), "US");
            assertEquals(ErrorCode.DEADLINE_EXCEEDED,
                    assertThrows(ParkingException.class, () -> run.passExit(id, SessionStatus.CANCELLED, exitGate)).code(),
                    "Cancelling a reservation does not itself authorize exit");
            assertTrue(core.exitObservation(id).isEmpty());

            var incident = core.getIncidents().stream().filter(i -> i.incident().type() == CoreRecord.IncidentType.NO_SHOW
                    && id.equals(i.incident().sessionId())).findFirst().orElseThrow();
            core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(),
                    incident.version(), CoreRecord.Action.EXTEND_EXIT, "SECURITY", "Vehicle located at exit",
                    clock.instant().plusSeconds(120)));
            core.requestExit(id, exitGate);
            assertEquals(SessionStatus.CLOSED, run.passExit(id, SessionStatus.CANCELLED, exitGate).status());
            assertEquals(exitGate, core.exitObservation(id).orElseThrow().gateId());
            var departed = core.findSession(id).orElseThrow();
            assertNull(departed.parkingStartTime()); assertNull(departed.leaveSpaceTime());
            assertTrue(core.getPayments(id).isEmpty());

            var next = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle(admitted.plateNumber(), "US"), null,
                    new Hall("H1"), null, null, null, false, false, null, "WEST"));
            run.continueSession(next.sessionId(), SessionStatus.ASSIGNED);
            clock.now = clock.now.plusSeconds(30);
            run.continueSession(next.sessionId(), SessionStatus.PARKED);
            String nextExit = exitGate.equals("EAST") ? "SOUTH" : "EAST";
            var bill = run.scanExit(nextExit, admitted.plateNumber(), "US");
            assertEquals(next.sessionId(), bill.sessionId(), "An old task must not bind the car's next visit to the old exit");
            core.payAtExit(new PaymentRequest(UUID.randomUUID(), next.sessionId(), bill.amountDue(), bill.currency(), PaymentMethod.CARD), nextExit);
            assertEquals(SessionStatus.CLOSED, run.passExit(next.sessionId(), SessionStatus.AWAITING_EXIT, nextExit).status());

            advanceUntil(run, clock, () -> run.schedule().nextTime() == null);
            assertEquals(departed, core.findSession(id).orElseThrow(), "The delayed arrival must not revive a closed visit");
            assertEquals(2L, core.getGateTraffic().stream().mapToLong(CoreOperationsView.GateTraffic::exited).sum());
        }
    }

    @Test void pendingArrivalsKeepLaneRolesAndPerFlowRoutes() throws Exception {
        var clock = new TestClock(); var core = core(clock); var config = config(2);
        Path file = dir.resolve("pending.json");
        try (var run = new TrafficRun(core, clock, config, ignored -> {}, () -> false)) {
            run.checkpointAt(file, List.of()); run.start("SAVE-");
            advanceUntil(run, clock, () -> run.schedule().nextTime().isAfter(clock.instant()));
        }
        var saved = TrafficScenario.parse(new ObjectMapper().readTree(file.toFile()).get("scenario").toString());
        assertEquals(List.of("WEST", "NORTH"), saved.entranceGateIds());
        assertEquals(List.of("EAST", "SOUTH"), saved.exitGateIds());
        assertEquals(2, saved.planned());
        assertEquals("NORTH", saved.flows().get(1).entranceGateId());
        assertEquals("SOUTH", saved.flows().get(1).exitGateId());
    }

    @Test void defaultsCanSwitchBetweenConnectedLanesButRolesCannotChangeLive() throws Exception {
        var clock = new TestClock(); var core = core(clock);
        var config = config(1);
        try (var runtime = new TrafficSimulationRuntime(core, clock, config, Optional::empty, ignored -> {})) {
            var json = (ObjectNode) new ObjectMapper().readTree(config.json());
            json.put("entranceGateId", "NORTH").put("exitGateId", "SOUTH");
            runtime.configure(json.toString());
            assertEquals("NORTH", runtime.entranceGateId());
            assertEquals("SOUTH", runtime.exitGateId());
            json.putArray("exitGateIds").add("SOUTH");
            assertThrows(IllegalArgumentException.class, () -> runtime.validateScenario(json.toString()));
        }
    }

    @Test void deviceIdentityStaysWithItsLaneWhenDefaultsChangeOnRestart() throws Exception {
        var clock = new TestClock(); var first = core(clock); var second = core(clock);
        var config = config(1);
        var json = (ObjectNode) new ObjectMapper().readTree(config.json());
        json.put("entranceGateId", "NORTH").put("exitGateId", "SOUTH");
        try (var run = new TrafficRun(first, clock, config, ignored -> {}, () -> false)) { run.start("FIRST-"); }
        try (var run = new TrafficRun(second, clock, TrafficScenario.parse(json.toString()), ignored -> {}, () -> false)) { run.start("SECOND-"); }
        var before = first.getDevices().stream().collect(java.util.stream.Collectors.toMap(DeviceView::deviceId, DeviceView::locationId));
        var after = second.getDevices().stream().collect(java.util.stream.Collectors.toMap(DeviceView::deviceId, DeviceView::locationId));
        assertEquals(before, after, "Changing a default route must not move an existing device ID to another gate");
    }

    @Test void missingUnknownDuplicateAndConflictingRolesAreRejected() throws Exception {
        var mapper = new ObjectMapper();
        var base = config(1).json();
        for (String role : List.of("entranceGateIds", "exitGateIds")) {
            ObjectNode duplicate = (ObjectNode) mapper.readTree(base);
            ((ArrayNode) duplicate.get(role)).add(duplicate.get(role).get(0).asText());
            assertThrows(Exception.class, () -> TrafficScenario.parse(duplicate.toString()));
        }
        ObjectNode conflict = (ObjectNode) mapper.readTree(base);
        ((ArrayNode) conflict.get("exitGateIds")).add("NORTH");
        assertThrows(Exception.class, () -> TrafficScenario.parse(conflict.toString()));
        ObjectNode route = (ObjectNode) mapper.readTree(base);
        ((ObjectNode) route.get("flows").get(0)).put("exitGateId", "NORTH");
        assertThrows(Exception.class, () -> TrafficScenario.parse(route.toString()));
        for (String gate : List.of("EAST", "UNKNOWN")) {
            ObjectNode missing = (ObjectNode) mapper.readTree(base);
            missing.putArray("exitGateIds").add("EAST").add(gate.equals("EAST") ? "SOUTH" : gate);
            if (gate.equals("EAST")) missing.putArray("entranceGateIds").add("WEST");
            ((ObjectNode) missing.get("flows").get(1)).remove(List.of("entranceGateId", "exitGateId"));
            var bad = TrafficScenario.parse(missing.toString());
            var clock = new TestClock(); var core = core(clock);
            assertThrows(IllegalArgumentException.class, () -> new TrafficRun(core, clock, bad, ignored -> {}, () -> false));
            assertTrue(core.getDevices().isEmpty());
        }
    }

    private EntryParkingService core(Clock clock) throws Exception {
        ObjectNode airport = (ObjectNode) new ObjectMapper().readTree(Path.of("src/test/resources/six-bay-airport.json").toFile());
        ((ArrayNode) airport.get("gates")).add("NORTH").add("SOUTH");
        for (var zone : airport.get("zones")) for (var group : zone.get("groups"))
            ((ObjectNode) group.get("distancesToGates")).put("NORTH", 40).put("SOUTH", 100);
        return new EntryParkingService(AirportLayout.fromJson(airport.toString()), clock,
                PricingConfig.load(Path.of("files/config/pricing-operations.json")), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }

    private static TrafficScenario config(int count) throws Exception {
        return TrafficScenario.parse("""
            {"speed":0,"entranceGateId":"WEST","exitGateId":"EAST",
             "entranceGateIds":["WEST","NORTH"],"exitGateIds":["EAST","SOUTH"],
             "gatePassageSeconds":4,"flows":[
               {"count":%d,"hallId":"H1","vehicleKind":"CAR","toBaySeconds":5,"parkingSeconds":30,"toExitSeconds":5},
               {"count":%d,"hallId":"H1","vehicleKind":"CAR","toBaySeconds":5,"parkingSeconds":30,"toExitSeconds":5,
                "entranceGateId":"NORTH","exitGateId":"SOUTH"}]}
            """.formatted(count, count));
    }

    private static void advanceUntil(TrafficRun run, TestClock clock, BooleanSupplier done) {
        for (int n = 0; n < 200 && !done.getAsBoolean(); n++) {
            assertNotNull(run.schedule().nextTime());
            clock.now = run.schedule().nextTime(); run.schedule().take().run();
        }
        assertTrue(done.getAsBoolean(), "Expected scheduled traffic state");
    }
    private static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-14T08:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }
}
