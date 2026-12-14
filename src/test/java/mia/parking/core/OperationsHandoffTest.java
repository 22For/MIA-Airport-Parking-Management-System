/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class OperationsHandoffTest extends OperationsFixture {
    @BeforeEach void before() throws Exception {
        core = new EntryParkingService(AirportLayout.load(Path.of("files/config/airport-operations.json")), clock,
                PricingConfig.load(Path.of("files/config/pricing-operations.json")), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }
    @Override EntryRequest request(String member) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("PATROL-" + UUID.randomUUID(), "US"),
                null, new Hall("H1"), null, null, member, false, false, "H2");
    }
    SecurityReportRequest report(UUID visit, String bay, SecurityReportRequest.Type type) {
        return new SecurityReportRequest(UUID.randomUUID(), time.get(), "PATROL-7", visit, bay, type, "Checked on patrol");
    }
    CoreOperationsView.IncidentStatus incident(UUID id) {
        return core.getIncidents().stream().filter(i -> i.incident().id().equals(id)).findFirst().orElseThrow();
    }
    IncidentResolutionRequest fine(UUID incident) {
        return new IncidentResolutionRequest(UUID.randomUUID(), incident, incident(incident).version(),
                CoreRecord.Action.CONFIRM_FINE, "CONTROL-1", "Officer evidence verified", null);
    }
    FlightScheduleUpdateRequest schedule(long version, Hall hall) {
        return new FlightScheduleUpdateRequest(UUID.randomUUID(), version,
                List.of(new FlightView("NEW-101", "Demo Air", hall, time.get().plusSeconds(3600), true)), "OPS-1", "Updated timetable");
    }
    @Test void patrolReportIsDurableEvidenceButDoesNotInventSensorOccupancyOrAFine() {
        var entry = core.enter(request(null)); var before = core.dashboard();
        var input = report(entry.sessionId(), "FAR-001", SecurityReportRequest.Type.WRONG_BAY);
        var saved = core.reportSecurityObservation(input);
        assertEquals(before, core.dashboard());
        assertEquals(List.of(saved), core.getSecurityReports());
        assertEquals(input, saved.request());
        assertEquals(CoreRecord.IncidentType.SECURITY_REPORT, incident(saved.incidentId()).incident().type());
        assertEquals(0, incident(saved.incidentId()).fine().signum());
        assertEquals(saved, core.reportSecurityObservation(input));
        assertEquals(1, core.getIncidents().size());
        var charged = core.resolveIncident(fine(saved.incidentId()));
        assertEquals(0, new java.math.BigDecimal("30").compareTo(charged.fine()));
        assertEquals(before.spaces(), core.dashboard().spaces());
        assertEquals(SessionStatus.ASSIGNED, visit(entry).status());
    }
    @Test void observationsBeforeAndAfterClearShareOnePenaltyAndRequireAnExitDecision() {
        var entry = core.enter(request(null));
        String bay = "ACCESS-001";
        String device = "patrol-test-sensor";
        core.reportDeviceStatus(new DeviceView(device, DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, time.get(), null));
        var seen = time.get();
        core.onDeviceEvent(new mia.parking.device.DeviceEvent(UUID.randomUUID(), device, DeviceEventType.SPACE_ARRIVED,
                seen, entry.sessionId(), bay, null, null));
        var first = core.reportSecurityObservation(report(entry.sessionId(), bay, SecurityReportRequest.Type.ACCESSIBILITY_MISUSE));
        time.set(seen.plusSeconds(1));
        core.onDeviceEvent(new mia.parking.device.DeviceEvent(UUID.randomUUID(), device, DeviceEventType.SPACE_LEFT,
                time.get(), entry.sessionId(), bay, null, null));
        var later = new SecurityReportRequest(UUID.randomUUID(), seen, "Second officer", entry.sessionId(), bay,
                SecurityReportRequest.Type.ACCESSIBILITY_MISUSE, "Independent observation");
        assertEquals(first.incidentId(), core.reportSecurityObservation(later).incidentId());
        assertEquals(2, core.getSecurityReports().size());
        register(entry); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var gate = new mia.parking.simulation.SimulatedGateDevice("gate", "OUT", clock, core);
        var reader = new mia.parking.simulation.SimulatedExitSensor("exit", "OUT", clock, core);
        core.bindExitGate("OUT", gate, reader); gate.start(); reader.start();
        var bill = core.readExitPlate("OUT", visit(entry).plateNumber(), "US");
        core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), bill.amountDue(), bill.currency(), PaymentMethod.CARD));
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(entry.sessionId(), "OUT"));
        core.resolveIncident(fine(first.incidentId()));
        rejects(ErrorCode.INVALID_STATE, () -> core.resolveIncident(fine(first.incidentId())));
        assertEquals(0, visit(entry).amountDue().compareTo(new java.math.BigDecimal("100")));
        rejects(ErrorCode.PAYMENT_REQUIRED, () -> core.requestExit(entry.sessionId(), "OUT"));
        core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit(entry).amountDue(), bill.currency(), PaymentMethod.CARD));
        core.requestExit(entry.sessionId(), "OUT"); assertTrue(gate.isOpen());
    }

    @Test void patrolFirstAndSensorFirstProduceIndependentCasesOnlyForSeparateOccurrences() {
        var entry = core.enter(request(null));
        String bay = "ACCESS-001", device = "access-sensor";
        var first = core.reportSecurityObservation(report(entry.sessionId(), bay, SecurityReportRequest.Type.ACCESSIBILITY_MISUSE));
        core.reportDeviceStatus(new DeviceView(device, DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, time.get(), null));
        time.set(time.get().plusSeconds(1));
        core.onDeviceEvent(new mia.parking.device.DeviceEvent(UUID.randomUUID(), device, DeviceEventType.SPACE_ARRIVED,
                time.get(), entry.sessionId(), bay, null, null));
        var sensorCase = core.getIncidents().stream().filter(i -> first.incidentId().equals(i.incident().reviewId())).findFirst().orElseThrow();
        rejects(ErrorCode.INVALID_STATE, () -> core.resolveIncident(fine(sensorCase.incident().id())));
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), first.incidentId(), 0, CoreRecord.Action.WAIVE_FINE,
                "CONTROL", "Corrected on site", null));
        rejects(ErrorCode.INVALID_STATE, () -> core.resolveIncident(fine(first.incidentId())));
        core.onDeviceEvent(new mia.parking.device.DeviceEvent(UUID.randomUUID(), device, DeviceEventType.SPACE_LEFT,
                time.get(), entry.sessionId(), bay, null, null));
        time.set(time.get().plusSeconds(1));
        core.onDeviceEvent(new mia.parking.device.DeviceEvent(UUID.randomUUID(), device, DeviceEventType.SPACE_ARRIVED,
                time.get(), entry.sessionId(), bay, null, null));
        var second = core.reportSecurityObservation(report(entry.sessionId(), bay, SecurityReportRequest.Type.ACCESSIBILITY_MISUSE));
        assertNotEquals(first.incidentId(), second.incidentId());
        assertEquals(0, core.resolveIncident(fine(second.incidentId())).fine().compareTo(new java.math.BigDecimal("100")));
    }

    @Test void officerCanReportFalseAccessibilityClaimInTheAssignedAccessibleBay() {
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("ACCESS-CLAIM", "US"),
                null, new Hall("H1"), null, null, null, false, true, "H2"));
        var saved = core.reportSecurityObservation(report(entry.sessionId(), entry.spaceId(), SecurityReportRequest.Type.ACCESSIBILITY_MISUSE));
        assertEquals(OccupancyStatus.RESERVED, bay(entry).occupancy());
        assertEquals(0, new java.math.BigDecimal("100").compareTo(core.resolveIncident(fine(saved.incidentId())).fine()));
        assertEquals(OccupancyStatus.RESERVED, bay(entry).occupancy());
    }
    @Test void invalidPatrolReportsAreRejectedBeforeAnyJournalOrOccupancyChange() {
        var entry = core.enter(request(null)); var before = core.getOperationalRecords(); var spaces = core.dashboard().spaces();
        rejects(ErrorCode.INVALID_REQUEST, () -> core.reportSecurityObservation(new SecurityReportRequest(UUID.randomUUID(), time.get().plusSeconds(1),
                "P", entry.sessionId(), "FAR-001", SecurityReportRequest.Type.WRONG_BAY, "Future")));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.reportSecurityObservation(new SecurityReportRequest(UUID.randomUUID(), time.get().minusSeconds(1),
                "P", entry.sessionId(), "FAR-001", SecurityReportRequest.Type.WRONG_BAY, "Before entry")));
        rejects(ErrorCode.NOT_FOUND, () -> core.reportSecurityObservation(report(UUID.randomUUID(), "FAR-001", SecurityReportRequest.Type.WRONG_BAY)));
        rejects(ErrorCode.NOT_FOUND, () -> core.reportSecurityObservation(report(entry.sessionId(), "UNKNOWN", SecurityReportRequest.Type.GENERAL)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.reportSecurityObservation(report(entry.sessionId(), entry.spaceId(), SecurityReportRequest.Type.WRONG_BAY)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.reportSecurityObservation(report(entry.sessionId(), "FAR-001", SecurityReportRequest.Type.ACCESSIBILITY_MISUSE)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.reportSecurityObservation(report(null, "FAR-001", SecurityReportRequest.Type.WRONG_BAY)));
        assertEquals(before, core.getOperationalRecords()); assertEquals(spaces, core.dashboard().spaces());
    }
    @Test void generalNotesHaveNoFineAndRequestIdsCannotChangeMeaning() {
        var entry = core.enter(request(null));
        var input = report(entry.sessionId(), entry.spaceId(), SecurityReportRequest.Type.GENERAL);
        var saved = core.reportSecurityObservation(input);
        rejects(ErrorCode.INVALID_REQUEST, () -> core.resolveIncident(fine(saved.incidentId())));
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.reportSecurityObservation(new SecurityReportRequest(input.requestId(), input.observedAt(),
                input.operator(), input.sessionId(), input.spaceId(), input.type(), "Changed note")));
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.updateFlightSchedule(new FlightScheduleUpdateRequest(input.requestId(), 0, List.of(), "P", "Reused ID")));
        assertEquals(0, incident(saved.incidentId()).fine().signum());
    }
    @Test void timetableCanMovePastAnExpiredDemoDateWithoutRewritingAnExistingVisit() {
        var previous = core.enter(request(null)); var previousView = visit(previous);
        EntryRequest airline = new EntryRequest(UUID.randomUUID(), new Vehicle("AIRLINE-ONLY", "US"), null, null, "Demo Air", null, null, false, false, "H2");
        rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(airline));
        var input = schedule(0, new Hall("H2")); var updated = core.updateFlightSchedule(input);
        assertEquals(1, updated.version()); assertEquals(input.flights(), core.getFlights());
        assertEquals(updated, core.updateFlightSchedule(input));
        var accepted = core.enter(airline);
        assertEquals(new Hall("H2"), core.getSessionDetails(accepted.sessionId()).visit().session().hall());
        assertEquals(previousView, visit(previous));
    }
    @Test void timetableUpdatesRejectStaleEditsAndUnknownHallsAndKeepReplayReceipts() {
        var first = schedule(0, new Hall("H1")); var receipt = core.updateFlightSchedule(first);
        rejects(ErrorCode.INVALID_STATE, () -> core.updateFlightSchedule(schedule(0, new Hall("H2"))));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.updateFlightSchedule(schedule(1, new Hall("UNKNOWN"))));
        assertThrows(IllegalArgumentException.class, () -> new FlightScheduleUpdateRequest(UUID.randomUUID(), 1,
                List.of(first.flights().getFirst(), first.flights().getFirst()), "P", "Duplicate flights"));
        assertEquals(2, core.updateFlightSchedule(schedule(1, new Hall("H2"))).version());
        assertEquals(receipt, core.updateFlightSchedule(first));
        assertEquals(2, core.getFlightSchedule().version());
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.updateFlightSchedule(new FlightScheduleUpdateRequest(first.requestId(), 0, List.of(), "P", "Changed")));
    }
    @Test void clearingTheManagedTimetableDoesNotTurnUnknownFlightsIntoValidDestinations() {
        core.updateFlightSchedule(new FlightScheduleUpdateRequest(UUID.randomUUID(), 0, List.of(), "OPS", "No current scheduled flights"));
        assertNotNull(core.enter(request(null)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("UNKNOWN", "US"),
                "OLD-101", new Hall("H1"), null, null, null, false, false, "H2")));
    }
    @Test void reportsNotifyTheExistingDashboardSubscriptionAfterCommit() {
        var entry = core.enter(request(null)); var observed = new java.util.concurrent.atomic.AtomicReference<CoreRecord.SecurityReport>();
        var subscription = core.subscribe(new mia.parking.gui.ParkingViewListener() {
            @Override public void onDashboardChanged(DashboardView view) { observed.set(core.getSecurityReports().getFirst()); }
            @Override public void onError(ErrorCode code, String message) { fail(message); }
        });
        try {
            var report = core.reportSecurityObservation(report(entry.sessionId(), null, SecurityReportRequest.Type.GENERAL));
            assertEquals(report, observed.get());
        } finally { subscription.close(); }
    }
    @Test void concurrentTimetableEditorsCannotOverwriteOneAnother() throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var result = workers.invokeAll(List.of(new Hall("H1"), new Hall("H2")).stream().<Callable<Boolean>>map(h -> () -> {
                var input = schedule(0, h); barrier.await();
                try { core.updateFlightSchedule(input); return true; }
                catch (ParkingException ex) { assertEquals(ErrorCode.INVALID_STATE, ex.code()); return false; }
            }).toList());
            int won = 0; for (var future : result) if (future.get()) won++;
            assertEquals(1, won); assertEquals(1, core.getFlightSchedule().version());
        }
    }
}
