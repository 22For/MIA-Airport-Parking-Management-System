/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import mia.parking.core.EntryParkingService;
import mia.parking.domain.*;
import mia.parking.dto.CoreRecord;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InitialOperationsTest {
    private static final Path CONFIG = Path.of("files/config");

    @Test void shortZonePlansUsePhysicalCountsAndDivertTheSecondVehicle() throws Exception {
        for (String profile : List.of("warning", "suspension")) {
            boolean warning = profile.equals("warning");
            var clock = new OperationsDemoClock();
            var start = clock.instant();
            var data = InitialOperations.load(CONFIG, start, profile);
            var core = EntryParkingService.fromSnapshot(data.snapshot(), clock);
            var b = core.getZoneCapacity().stream().filter(z -> z.zoneId().equals("B")).findFirst().orElseThrow();
            assertEquals(3000, b.total());
            assertEquals(warning ? 2399 : 2699, b.occupied());
            assertEquals(b.occupied() + 84, core.dashboard().activeSessions().size());
            int prior = core.getOperationalRecords().size();
            TrafficPlayback.run(core, clock, TrafficScenario.load(CONFIG.resolve("traffic-" + profile + ".json")), ignored -> {});
            var changes = core.getOperationalRecords().stream().skip(prior).filter(CoreRecord.ZoneChange.class::isInstance)
                    .map(CoreRecord.ZoneChange.class::cast).filter(z -> z.zoneId().equals("B")).toList();
            assertEquals(warning ? List.of(2400,2399) : List.of(2699,2700,2699),
                    changes.stream().map(CoreRecord.ZoneChange::occupied).toList());
            assertEquals(warning ? List.of("WARNING","NORMAL") : List.of("WARNING","SUSPENDED","WARNING"),
                    changes.stream().map(z -> z.capacity().name()).toList());
            var visits = core.getVisitHistory(start, clock.instant().plusNanos(1));
            assertEquals(warning ? 1 : 2, visits.size());
            for (var visit : visits) {
                assertEquals(SessionStatus.CLOSED, visit.session().status());
                assertEquals(visit.session().vehicle().plateNumber().equals("FLOW-1-1"),
                        core.getBayDetails(visit.session().spaceId()).space().zone().equals("B"));
            }
        }
    }

    @Test void emptyLotKeepsTheDirectoryAndHistoryAndCanAcceptTraffic() throws Exception {
        var clock = new OperationsDemoClock();
        var start = clock.instant();
        var data = InitialOperations.load(CONFIG, start, "empty");
        var core = EntryParkingService.fromSnapshot(data.snapshot(), clock);
        assertEquals(100, core.getMembers().size());
        assertEquals(60, core.getFlights().size());
        assertEquals(1000, data.snapshot().payments().size());
        assertTrue(core.dashboard().activeSessions().isEmpty());
        assertTrue(core.getZoneCapacity().stream().allMatch(zone -> zone.occupied() == 0 && zone.committed() == 0));
        TrafficPlayback.run(core, clock, TrafficScenario.load(CONFIG.resolve("traffic-operations.json")), ignored -> {});
        assertEquals(24, core.getVisitHistory(start, clock.instant().plusNanos(1)).size());
    }

    @Test void focusedRunsLinkOneReportOnlyToTheWrongBay() throws Exception {
        var clock = new OperationsDemoClock();
        for (String plan : List.of("single", "patrol", "members")) {
            var core = EntryParkingService.fromSnapshot(InitialOperations.load(CONFIG, clock.instant(), "empty").snapshot(), clock);
            var before = clock.instant();
            TrafficPlayback.run(core, clock, TrafficScenario.load(CONFIG.resolve("traffic-" + plan + ".json")), ignored -> {});
            var visits = core.getVisitHistory(before, clock.instant().plusNanos(1));
            assertEquals(plan.equals("members") ? 5 : 1, visits.size());
            if (plan.equals("patrol")) {
                assertEquals(SessionStatus.AWAITING_EXIT, visits.getFirst().session().status());
                assertEquals(visits.getFirst().session().sessionId(), core.getSecurityReports().getFirst().request().sessionId());
            } else assertTrue(visits.stream().allMatch(v -> v.session().status() == SessionStatus.CLOSED));
            assertEquals(plan.equals("patrol") ? 1 : 0, core.getSecurityReports().size());
            clock.advance(java.time.Duration.ofMinutes(1));
        }
    }

    @Test void firstLaunchAndRealTrafficShareTheSameRecords() throws Exception {
        var clock = new OperationsDemoClock();
        var start = clock.instant();
        var data = InitialOperations.load(CONFIG, start, null);
        assertEquals("normal", data.profile());
        var core = EntryParkingService.fromSnapshot(data.snapshot(), clock);
        assertEquals(100, core.getMembers().size());
        assertEquals(60, core.getFlights().size());
        assertTrue(core.getFlights().stream().allMatch(f -> f.scheduledAt().isAfter(start)));
        assertEquals(120, core.dashboard().activeSessions().size());
        assertEquals(1000, data.snapshot().payments().size());
        TrafficPlayback.run(core, clock, TrafficScenario.load(CONFIG.resolve("traffic-operations.json")), ignored -> {});
        var visits = core.getVisitHistory(start, clock.instant().plusNanos(1));
        assertEquals(24, visits.size());
        var reports = core.getSecurityReports();
        assertEquals(1, reports.size());
        assertEquals("SIM-PATROL-01", reports.getFirst().request().operator());
        assertEquals("ACCESS-001", reports.getFirst().request().spaceId());
        assertTrue(core.getIncidents().stream().anyMatch(i -> i.incident().id().equals(reports.getFirst().incidentId())
                && i.exitReviewPending()));
        assertEquals(21, visits.stream().filter(v -> v.session().status() == SessionStatus.CLOSED).count());
        var categories = EnumSet.noneOf(MemberCategory.class);
        var vehicles = EnumSet.noneOf(VehicleKind.class);
        for (var v : visits) {
            vehicles.add(v.session().vehicle().kind());
            var membership = core.getSessionDetails(v.session().sessionId()).membershipAtEntry();
            if (membership != null) categories.add(membership.category());
        }
        assertEquals(EnumSet.allOf(MemberCategory.class), categories);
        assertTrue(visits.stream().anyMatch(v -> v.session().membershipNumber() == null));
        assertEquals(EnumSet.allOf(VehicleKind.class), vehicles);
        assertEquals(8, core.getVisitHistory(Instant.EPOCH, start).stream()
                .filter(v -> v.session().vehicle().plateNumber().startsWith("LOT-") && v.session().status() == SessionStatus.CLOSED).count());
    }

    @Test void eachIdentityAndVehiclePairIsPricedOrExplicitlyRefused() throws Exception {
        var clock = new OperationsDemoClock();
        var start = clock.instant();
        var core = EntryParkingService.fromSnapshot(InitialOperations.load(CONFIG, start, null).snapshot(), clock);
        var messages = new ArrayList<String>();
        TrafficPlayback.run(core, clock, TrafficScenario.load(CONFIG.resolve("traffic-eligibility.json")), messages::add);
        var visits = core.getVisitHistory(start, clock.instant().plusNanos(1));
        var combinations = new HashSet<String>();
        for (var v : visits) {
            var s = v.session();
            assertEquals(SessionStatus.CLOSED, s.status());
            var d = core.getSessionDetails(s.sessionId());
            var user = d.membershipAtEntry() == null ? null : d.membershipAtEntry().category();
            assertTrue(combinations.add(user + "/" + s.vehicle().kind()));
            if (user == MemberCategory.PROFESSIONAL_TRANSPORT) assertTrue(d.charge().monthlyCoverage().signum() > 0);
            else if (user != null) assertTrue(d.charge().discount().signum() > 0);
        }
        assertEquals(13, combinations.size());
        for (int i : List.of(13, 14)) assertTrue(messages.stream()
                .anyMatch(line -> line.contains("FLOW-" + i + "-1 refused: NO_SPACE_AVAILABLE")));
    }

    @Test void highLoadAndDiversionAreRealBayAssignments() throws Exception {
        for (String profile : List.of("busy","peak","congestion")) {
            var clock = new OperationsDemoClock();
            var start = clock.instant();
            var data = InitialOperations.load(CONFIG, start, profile);
            var core = EntryParkingService.fromSnapshot(data.snapshot(), clock);
            assertEquals(switch(profile) { case "busy" -> 1200; case "peak" -> 5000; default -> 2483; },
                    core.dashboard().activeSessions().size());
            if (!profile.equals("congestion")) continue;
            TrafficPlayback.run(core, clock, TrafficScenario.load(CONFIG.resolve("traffic-congestion.json")), ignored -> {});
            var changes = core.getOperationalRecords().stream().filter(CoreRecord.ZoneChange.class::isInstance)
                    .map(CoreRecord.ZoneChange.class::cast).filter(c -> c.zoneId().equals("B")).toList();
            assertEquals(List.of(2400,2700,2699,2399), changes.stream().map(CoreRecord.ZoneChange::occupied).toList());
            assertEquals(List.of("WARNING","SUSPENDED","WARNING","NORMAL"), changes.stream().map(c -> c.capacity().name()).toList());
            var visits = core.getVisitHistory(start, clock.instant().plusNanos(1));
            assertEquals(302, visits.size());
            assertTrue(visits.stream().allMatch(v -> v.session().status() == SessionStatus.CLOSED));
            var diverted = visits.stream().filter(v -> v.session().vehicle().plateNumber().equals("FLOW-5-1")).findFirst().orElseThrow();
            assertNotEquals("B", core.getBayDetails(diverted.session().spaceId()).space().zone());
        }
    }
}
