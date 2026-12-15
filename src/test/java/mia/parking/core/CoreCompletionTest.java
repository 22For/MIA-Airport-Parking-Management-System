/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import mia.parking.simulation.*;
import static org.junit.jupiter.api.Assertions.*;

class CoreCompletionTest extends OperationsFixture {
    static final Instant NOW = Instant.parse("2026-12-02T09:00:00Z");
    static final Path AIRPORT = Path.of("files/config/airport-operations.json");
    @BeforeEach void before() throws Exception { time.set(NOW); install(AirportLayout.load(AIRPORT)); }
    void install(AirportLayout layout) throws Exception {
        core = new EntryParkingService(layout, clock, PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }
    @Override EntryRequest request(String member) { return request(null, new Hall("H1"), null, member, VehicleKind.CAR, false, false, "H2", null); }
    EntryRequest request(String flight, Hall hall, String airline, String member, VehicleKind kind, boolean accessible, boolean charging, String tariff, String gate) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("V-" + UUID.randomUUID(), "US", kind), flight, hall, airline, null, member, charging, accessible, tariff, gate);
    }
    EntryResult flight(String flight) { return core.enter(request(flight, null, null, null, VehicleKind.CAR, false, false, "H2", null)); }
    DeviceEvent observe(EntryResult entry, String bay, DeviceEventType type) {
        String sensor = "s-" + bay;
        core.reportDeviceStatus(new DeviceView(sensor, DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, time.get(), null));
        return new DeviceEvent(UUID.randomUUID(), sensor, type, time.get(), entry.sessionId(), bay, null, null);
    }
    CoreOperationsView.IncidentStatus incident(CoreRecord.IncidentType type) {
        return core.getIncidents().stream().filter(i -> i.incident().type() == type).findFirst().orElseThrow();
    }

    private DeviceEvent identified(EntryResult entry, String bay, DeviceEventType type, Vehicle vehicle) {
        var e = observe(entry, bay, type);
        return new DeviceEvent(e.eventId(), e.deviceId(), e.type(), e.occurredAt(), e.sessionId(), bay, vehicle, null);
    }

    @Test void movingFromWrongBayToAssignedBayExcludesTravelAndCountsEachReadingOnce() {
        var request = request(null);
        var entry = core.enter(request);
        core.onDeviceEvent(identified(entry, "FAR-001", DeviceEventType.SPACE_ARRIVED, request.vehicle()));
        time.set(NOW.plusSeconds(30));
        var departure = observe(entry, "FAR-001", DeviceEventType.SPACE_LEFT);
        core.onDeviceEvent(departure);
        core.onDeviceEvent(departure);
        time.set(NOW.plusSeconds(60));
        core.onDeviceEvent(observe(entry, entry.spaceId(), DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(3570));
        core.onDeviceEvent(observe(entry, entry.spaceId(), DeviceEventType.SPACE_LEFT));
        assertEquals(new BigDecimal("4.00"), visit(entry).amountDue());
        assertTrue(core.chargeDetails(entry.sessionId()).notices().contains("OBSERVED_WRONG_BAY_TIME_INCLUDED"));
    }

    @Test void overlappingAssignedAndWrongBayReadingsCountOnePhysicalHour() {
        var request = request(null);
        var entry = core.enter(request);
        core.onDeviceEvent(observe(entry, entry.spaceId(), DeviceEventType.SPACE_ARRIVED));
        time.set(NOW.plusSeconds(60));
        core.onDeviceEvent(identified(entry, "FAR-001", DeviceEventType.SPACE_ARRIVED, request.vehicle()));
        time.set(NOW.plusSeconds(3540));
        core.onDeviceEvent(observe(entry, "FAR-001", DeviceEventType.SPACE_LEFT));
        time.set(NOW.plusSeconds(3600));
        core.onDeviceEvent(observe(entry, entry.spaceId(), DeviceEventType.SPACE_LEFT));
        assertEquals(new BigDecimal("4.00"), visit(entry).amountDue());
    }

    @Test void wrongBayWithoutVehicleIdentificationKeepsSecurityEvidenceAndNoParkingCharge() {
        var entry = core.enter(request(null));
        core.onDeviceEvent(observe(entry, "FAR-001", DeviceEventType.SPACE_ARRIVED));
        time.set(NOW.plusSeconds(3600));
        core.checkTimeouts();
        core.onDeviceEvent(observe(entry, "FAR-001", DeviceEventType.SPACE_LEFT));
        assertTrue(incident(CoreRecord.IncidentType.WRONG_BAY).cleared());
        assertEquals(0, visit(entry).amountDue().signum());
    }
    IncidentResolutionRequest resolution(CoreOperationsView.IncidentStatus incident, CoreRecord.Action action) {
        return new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(), incident.version(), action, "SECURITY-1", "Checked in the control centre", null);
    }
    @Test void acceptsOneDestinationAndRejectsConflictingOrUnknownValuesBeforeReserving() {
        assertTrue(flight("URGENT").spaceId().startsWith("NEAR-"));
        var airline = core.enter(request(null, null, "Arrival Air", null, VehicleKind.CAR, false, false, "H2", null));
        assertNotNull(airline);
        assertNotNull(core.enter(request(null)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.enter(request("URGENT", new Hall("H2"), null, null, VehicleKind.CAR, false, false, "H2", null)));
        rejects(ErrorCode.INVALID_REQUEST, () -> flight("UNKNOWN"));
        assertThrows(IllegalArgumentException.class, () -> request(null, null, null, null, VehicleKind.CAR, false, false, "H2", null));
        assertEquals(3, core.dashboard().activeSessions().size());
    }
    @Test void urgentDeparturesGetNearBaysAndEarlyOrArrivingFlightsGetFarBays() throws Exception {
        assertTrue(flight("URGENT").spaceId().startsWith("NEAR-"));
        install(AirportLayout.load(AIRPORT)); assertTrue(flight("EARLY").spaceId().startsWith("FAR-"));
        install(AirportLayout.load(AIRPORT)); assertTrue(flight("ARRIVAL").spaceId().startsWith("FAR-"));
    }
    @Test void concurrentDestinationRequestsDisperseAcrossGroupsWithoutDoubleAllocation() throws Exception {
        var requests = List.of(request(null), request(null), request(null));
        try (var executor = Executors.newFixedThreadPool(3)) {
            var futures = executor.invokeAll(requests.stream().<Callable<EntryResult>>map(r -> () -> core.enter(r)).toList());
            Set<String> groups = new HashSet<>(); for (var future : futures) groups.add(future.get().spaceId().split("-")[0]);
            assertEquals(Set.of("NEAR", "MID", "FAR"), groups);
        }
    }
    @Test void categoryAccessChargingAndLongStayRulesUseConfiguredGroups() {
        core.updateMember(create("EMP", MemberCategory.AIRPORT_EMPLOYEE)); core.updateMember(create("AIR", MemberCategory.AIRLINE_STAFF));
        assertTrue(core.enter(request("EMP")).spaceId().startsWith("EMP-"));
        assertTrue(core.enter(request("AIR")).spaceId().startsWith("AIR-"));
        assertTrue(core.enter(request(null, new Hall("H1"), null, null, VehicleKind.COMMERCIAL, false, true, "H2", null)).spaceId().startsWith("COMM-"));
        assertTrue(core.enter(request(null, new Hall("H1"), null, null, VehicleKind.MOTORCYCLE, true, true, "H2", null)).spaceId().startsWith("ACCESS-"));
        assertTrue(core.enter(request(null, new Hall("H1"), null, null, VehicleKind.CAR, false, false, "WEEK_1", null)).spaceId().startsWith("LONG-"));
        assertFalse(core.enter(request(null, new Hall("H1"), null, null, VehicleKind.CAR, false, false, "DAY_3", null)).spaceId().startsWith("LONG-"));
    }
    static AirportLayout twoZones() throws Exception {
        ObjectNode json = (ObjectNode) new ObjectMapper().readTree(Files.readString(AIRPORT));
        var near = json.path("zones").get(0).deepCopy(); ((ArrayNode) near.path("groups")).removeAll().add(json.path("zones").get(0).path("groups").get(0));
        var far = json.path("zones").get(3).deepCopy(); ((ArrayNode) far.path("groups")).removeAll().add(json.path("zones").get(3).path("groups").get(0));
        ((ArrayNode) json.path("zones")).removeAll().add(near).add(far);
        ObjectNode policies = (ObjectNode) json.path("operations").path("groups");
        JsonNode nearPolicy = policies.get("NEAR"), farPolicy = policies.get("LONG");
        policies.removeAll(); policies.set("NEAR", nearPolicy); policies.set("LONG", farPolicy); ((ObjectNode)farPolicy).put("use", "GENERAL");
        return AirportLayout.fromJson(json.toString());
    }
    @Test void eightyPercentWarnsNinetyPercentStopsAndRedirectsWithoutOverbooking() throws Exception {
        install(twoZones());
        List<EntryResult> reservations = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            var entry = flight("URGENT");
            assertTrue(entry.spaceId().startsWith("NEAR-"));
            reservations.add(entry);
        }
        assertEquals(CoreRecord.Capacity.NORMAL, core.getZoneCapacity().getFirst().capacity());
        for (var entry : reservations.subList(0, 8))
            core.onDeviceEvent(observe(entry, entry.spaceId(), DeviceEventType.SPACE_ARRIVED));
        assertEquals(CoreRecord.Capacity.WARNING, core.getZoneCapacity().getFirst().capacity());
        var ninth = reservations.getLast();
        core.onDeviceEvent(observe(ninth, ninth.spaceId(), DeviceEventType.SPACE_ARRIVED));
        assertEquals(CoreRecord.Capacity.SUSPENDED, core.getZoneCapacity().getFirst().capacity());
        assertTrue(flight("URGENT").spaceId().startsWith("LONG-"));
        assertEquals(9, core.getZoneCapacity().getFirst().committed());
        time.set(NOW.plusSeconds(60));
        for (var entry : reservations.subList(0, 2))
            core.onDeviceEvent(observe(entry, entry.spaceId(), DeviceEventType.SPACE_LEFT));
        assertEquals(CoreRecord.Capacity.NORMAL, core.getZoneCapacity().getFirst().capacity());
        assertEquals(List.of(CoreRecord.Capacity.WARNING, CoreRecord.Capacity.SUSPENDED, CoreRecord.Capacity.WARNING, CoreRecord.Capacity.NORMAL),
                core.getOperationalRecords().stream().filter(CoreRecord.ZoneChange.class::isInstance).map(CoreRecord.ZoneChange.class::cast)
                        .filter(z -> z.zoneId().equals("PUBLIC")).map(CoreRecord.ZoneChange::capacity).toList());
    }

    @Test void patrolReceivesCommittedWrongBayNoticeOnce() {
        var radio = new SimulatedPatrolRadio();
        var subscription = core.subscribe(radio);
        try {
            var intruder = core.enter(request(null));
            var owner = core.enter(request(null));
            var wrongBay = observe(intruder, owner.spaceId(), DeviceEventType.SPACE_ARRIVED);
            core.onDeviceEvent(wrongBay);
            core.onDeviceEvent(wrongBay);
            var incident = incident(CoreRecord.IncidentType.WRONG_BAY).incident();
            var recovered = new SimulatedPatrolRadio();
            recovered.restore(core.patrolHistory());
            assertEquals(radio.inbox(), recovered.inbox());
            radio.restore(core.patrolHistory());
            assertEquals(1, radio.inbox().size());
            assertEquals(incident.id(), radio.inbox().getFirst().sourceId());
            assertTrue(radio.inbox().getFirst().subject().contains(owner.spaceId()));
        } finally { subscription.close(); }
    }
    @Test void invalidGroupPolicyAndThresholdConfigurationFailFast() throws Exception {
        String json = Files.readString(AIRPORT);
        assertThrows(Exception.class, () -> AirportLayout.fromJson(json.replace("\"stopPercent\": 90", "\"stopPercent\": 70")));
        assertThrows(Exception.class, () -> AirportLayout.fromJson(json.replace("\"GENERAL\"", "\"UNKNOWN\"")));
        assertThrows(Exception.class, () -> AirportLayout.fromJson(json.replace("\"warningPercent\": 80", "\"warningPercent\": 80, \"typo\": 1")));
        assertEquals(62, AirportLayout.fromJson(AirportLayout.load(AIRPORT).toJson()).bays().size());
    }
    SimulatedGateDevice bindEntrance() {
        var gate = new SimulatedGateDevice("g-in", "IN", clock, core); gate.start();
        core.reportDeviceStatus(new DeviceView("camera-in", DeviceView.DeviceType.CAMERA, "IN", DeviceView.Status.ONLINE, time.get(), null));
        core.bindEntranceGate("IN", gate, "camera-in"); return gate;
    }
    DeviceEvent crossing(EntryRequest request, EntryResult entry, DeviceEventType type) {
        return new DeviceEvent(UUID.randomUUID(), "camera-in", type, time.get(), type == DeviceEventType.ENTRY_DETECTED ? null : entry.sessionId(), null, request.vehicle(), null);
    }
    @Test void actualEntranceIsSeparateFromDetectionAndStatisticsExcludeUnknownTravel() {
        var gate = bindEntrance(); var request = request("URGENT", null, null, null, VehicleKind.CAR, false, false, "H2", "IN");
        core.onDeviceEvent(crossing(request, null, DeviceEventType.ENTRY_DETECTED));
        var entry = core.enter(request);
        assertEquals(NOW.plusSeconds(146), entry.arrivalDeadline());
        assertFalse(gate.isOpen()); core.requestEntrance(entry.sessionId(), "IN"); assertTrue(gate.isOpen());
        time.set(NOW.plusSeconds(10)); var passed = crossing(request, entry, DeviceEventType.ENTRY_PASSED); core.onDeviceEvent(passed); core.onDeviceEvent(passed);
        assertEquals(NOW.plusSeconds(156), visit(entry).arrivalDeadline());
        assertEquals(entry, core.enter(request)); // Request replay retains the original provisional result.
        assertFalse(gate.isOpen()); register(entry); time.set(NOW.plusSeconds(70)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        var other = parked(null); // No actual crossing was observed for this visit.
        var stats = core.statistics(NOW, time.get().plusNanos(1), Duration.ofSeconds(10));
        assertEquals(1, stats.entranceTravelSamples()); assertEquals(Duration.ofMinutes(1), stats.averageEntranceToBay());
        assertEquals(1, stats.dailyHallTraffic().getFirst().entries());
        assertEquals(2, stats.occupancy().getLast().occupied());
        rejects(ErrorCode.INVALID_STATE, () -> core.requestEntrance(entry.sessionId(), "IN")); gate.stop();
    }
    @Test void unexpectedEntranceIsAuditedWithoutErasingAnotherVehiclesPermission() {
        var gate = bindEntrance(); var first = request(null); var second = request(null);
        var a = core.enter(first); var b = core.enter(second); core.requestEntrance(a.sessionId(), "IN");
        core.onDeviceEvent(crossing(second, b, DeviceEventType.ENTRY_PASSED));
        assertEquals(1, core.getIncidents().size()); assertFalse(gate.isOpen());
        core.requestEntrance(a.sessionId(), "IN"); assertTrue(gate.isOpen());
        core.onDeviceEvent(crossing(first, a, DeviceEventType.ENTRY_PASSED));
        assertEquals(2, core.getOperationalRecords().stream().filter(CoreRecord.Traffic.class::isInstance).count()); gate.stop();
    }
    @Test void wrongBayKeepsOwnersReservationBlocksAllocationAndPhysicalDepartureClearsIntrusion() {
        var a = core.enter(request(null)); var b = core.enter(request(null));
        var wrong = observe(a, b.spaceId(), DeviceEventType.SPACE_ARRIVED); core.onDeviceEvent(wrong); core.onDeviceEvent(wrong);
        assertEquals(SessionStatus.ASSIGNED, visit(a).status()); assertEquals(SessionStatus.ASSIGNED, visit(b).status());
        assertEquals(OccupancyStatus.OCCUPIED, bay(b).occupancy()); assertEquals(1, core.getIncidents().size());
        register(b); rejects(ErrorCode.INVALID_STATE, () -> core.onDeviceEvent(event(b, DeviceEventType.SPACE_ARRIVED)));
        core.onDeviceEvent(observe(a, b.spaceId(), DeviceEventType.SPACE_LEFT));
        assertEquals(OccupancyStatus.RESERVED, bay(b).occupancy()); assertTrue(core.getIncidents().getFirst().cleared());
        core.onDeviceEvent(event(b, DeviceEventType.SPACE_ARRIVED)); assertEquals(SessionStatus.PARKED, visit(b).status());
    }
    @Test void staleWrongBayArrivalPreservesTheIntrusionAndBothReservations() {
        var intruder = core.enter(request(null)); var owner = core.enter(request(null));
        time.set(NOW.plusSeconds(20)); var first = observe(intruder, owner.spaceId(), DeviceEventType.SPACE_ARRIVED);
        time.set(NOW.plusSeconds(10)); var stale = observe(intruder, owner.spaceId(), DeviceEventType.SPACE_ARRIVED);
        time.set(NOW.plusSeconds(30)); core.onDeviceEvent(first);
        var records = core.getOperationalRecords();
        rejects(ErrorCode.INVALID_REQUEST, () -> core.onDeviceEvent(stale));
        assertEquals(records, core.getOperationalRecords());
        assertEquals(SessionStatus.ASSIGNED, visit(intruder).status());
        assertEquals(SessionStatus.ASSIGNED, visit(owner).status());
        assertEquals(OccupancyStatus.RESERVED, bay(intruder).occupancy());
        assertEquals(OccupancyStatus.OCCUPIED, bay(owner).occupancy());
        core.onDeviceEvent(first);
        assertEquals(records, core.getOperationalRecords());
        core.onDeviceEvent(observe(intruder, owner.spaceId(), DeviceEventType.SPACE_LEFT));
        assertEquals(OccupancyStatus.RESERVED, bay(owner).occupancy());
        assertTrue(core.getIncidents().getFirst().cleared());
    }
    @Test void clearedWrongBayCanBeFinedWithoutReoccupyingItsOwnersBay() {
        var intruder = core.enter(request(null)); var owner = core.enter(request(null));
        core.onDeviceEvent(observe(intruder, owner.spaceId(), DeviceEventType.SPACE_ARRIVED));
        var stale = incident(CoreRecord.IncidentType.WRONG_BAY);
        core.onDeviceEvent(observe(intruder, owner.spaceId(), DeviceEventType.SPACE_LEFT));
        var cleared = incident(CoreRecord.IncidentType.WRONG_BAY);
        assertTrue(cleared.cleared()); assertFalse(cleared.fineConfirmed());
        rejects(ErrorCode.INVALID_STATE, () -> core.resolveIncident(resolution(stale, CoreRecord.Action.CONFIRM_FINE)));
        var decisionRequest = resolution(cleared, CoreRecord.Action.CONFIRM_FINE);
        var decision = core.resolveIncident(decisionRequest);
        assertEquals(new BigDecimal("30"), decision.fine());
        assertEquals(decision, core.resolveIncident(decisionRequest));
        rejects(ErrorCode.INVALID_STATE, () -> core.resolveIncident(resolution(incident(CoreRecord.IncidentType.WRONG_BAY), CoreRecord.Action.CONFIRM_FINE)));
        assertEquals(OccupancyStatus.RESERVED, bay(owner).occupancy());
        register(owner); core.onDeviceEvent(event(owner, DeviceEventType.SPACE_ARRIVED));
        assertEquals(OccupancyStatus.OCCUPIED, bay(owner).occupancy());
        register(intruder); core.onDeviceEvent(event(intruder, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(60)); core.onDeviceEvent(event(intruder, DeviceEventType.SPACE_LEFT));
        assertEquals(0, core.chargeDetails(intruder.sessionId()).total().add(new BigDecimal("30")).compareTo(visit(intruder).amountDue()));
    }

    @Test void accessibleMisuseNeedsVerifiedFineAndStaleOrReplayedCommandsCannotDoubleCharge() {
        var entry = core.enter(request(null)); core.onDeviceEvent(observe(entry, "ACCESS-001", DeviceEventType.SPACE_ARRIVED));
        var status = incident(CoreRecord.IncidentType.ACCESSIBILITY_MISUSE);
        assertEquals(BigDecimal.ZERO, status.fine());
        var request = resolution(status, CoreRecord.Action.CONFIRM_FINE); var fine = core.resolveIncident(request);
        assertEquals(new BigDecimal("100"), fine.fine()); assertEquals(fine, core.resolveIncident(request));
        rejects(ErrorCode.INVALID_STATE, () -> core.resolveIncident(resolution(status, CoreRecord.Action.CLEAR)));
        core.onDeviceEvent(observe(entry, "ACCESS-001", DeviceEventType.SPACE_LEFT));
        register(entry); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(60)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        BigDecimal fee = core.chargeDetails(entry.sessionId()).total(); assertEquals(0, fee.add(new BigDecimal("100")).compareTo(visit(entry).amountDue()));
        core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit(entry).amountDue(), Currency.getInstance("EUR"), PaymentMethod.CARD));
        assertEquals(0, visit(entry).amountDue().signum());
    }
    @Test void confirmedLateExitFineAndNewPermissionAreIndependentOfFrozenParkingCharge() {
        var entry = parked(null); time.set(time.get().plusSeconds(60)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        BigDecimal parking = visit(entry).amountDue(); time.set(time.get().plusSeconds(901)); core.checkTimeouts();
        var status = incident(CoreRecord.IncidentType.LATE_EXIT); core.resolveIncident(resolution(status, CoreRecord.Action.CONFIRM_FINE));
        status = incident(CoreRecord.IncidentType.LATE_EXIT);
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), status.incident().id(), status.version(), CoreRecord.Action.EXTEND_EXIT,
                "SECURITY", "Vehicle found; allow five minutes", time.get().plusSeconds(300)));
        assertEquals(0, parking.add(BigDecimal.TEN).compareTo(visit(entry).amountDue()));
        core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit(entry).amountDue(), Currency.getInstance("EUR"), PaymentMethod.CARD));
        var gate = new SimulatedGateDevice("g-out", "OUT", clock, core); var sensor = new SimulatedExitSensor("s-out", "OUT", clock, core);
        core.bindExitGate("OUT", gate, sensor); gate.start(); sensor.start();
        core.readExitPlate("OUT", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(entry.sessionId(), "OUT"); assertTrue(gate.isOpen()); gate.stop(); sensor.stop();
    }
    @Test void subscriberAutoDebitDeclineAndRetryAreAuditedAndIdempotent() {
        core.updateMember(create("SUB", MemberCategory.SUBSCRIBER)); core.setMemberSettlementSimulator(invoice -> false);
        var entry = parked("SUB"); time.set(time.get().plusSeconds(3600)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var invoice = core.getInvoices("SUB").getFirst(); assertFalse(invoice.paid()); assertTrue(visit(entry).amountDue().signum() > 0);
        rejects(ErrorCode.PAYMENT_REQUIRED, () -> core.enter(request("SUB")));
        rejects(ErrorCode.PAYMENT_REQUIRED, () -> core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit(entry).amountDue(), Currency.getInstance("EUR"), PaymentMethod.CARD)));
        core.setMemberSettlementSimulator(i -> true); UUID retry = UUID.randomUUID(); var paid = core.settleInvoice(retry, invoice.invoice().id());
        assertEquals(paid, core.settleInvoice(retry, invoice.invoice().id())); assertEquals(0, visit(entry).amountDue().signum());
        assertEquals(2, core.getInvoices("SUB").getFirst().attempts()); assertTrue(core.getPayments(entry.sessionId()).isEmpty());
        rejects(ErrorCode.INVALID_STATE, () -> core.settleInvoice(UUID.randomUUID(), invoice.invoice().id()));
    }
    @Test void employeeAndAirlineVisitsAccrueUntilNextUtcMonthThenProduceOneInvoicePerMember() {
        for (var category : List.of(MemberCategory.AIRPORT_EMPLOYEE, MemberCategory.AIRLINE_STAFF)) {
            String member = category.name(); core.updateMember(create(member, category));
            for (int i = 0; i < 2; i++) { var entry = parked(member); time.set(time.get().plusSeconds(60)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT)); assertEquals(0, visit(entry).amountDue().signum()); }
            assertTrue(core.getInvoices(member).isEmpty());
        }
        time.set(Instant.parse("2027-01-01T00:00:00Z")); core.checkTimeouts();
        for (String member : List.of("AIRPORT_EMPLOYEE", "AIRLINE_STAFF")) {
            var invoice = core.getInvoices(member).getFirst(); assertTrue(invoice.paid()); assertEquals(2, invoice.invoice().accrualIds().size());
        }
        int count = core.getOperationalRecords().size(); core.checkTimeouts(); assertEquals(count, core.getOperationalRecords().size());
    }
    @Test void oneThousandConcurrentRequestsRespectEachZonesCapacityAndUniqueReservations() throws Exception {
        install(AirportLayout.load(Path.of("files/config/airport-multi-zone.json")));
        try (var workers = Executors.newFixedThreadPool(12)) {
            List<Callable<String>> jobs = new ArrayList<>();
            for (int i = 0; i < 1000; i++) jobs.add(() -> {
                try { return core.enter(request(null, new Hall("NORTH_TERMINAL"), null, null, VehicleKind.CAR, false, false, "H2", null)).spaceId(); }
                catch (ParkingException ex) { assertEquals(ErrorCode.NO_SPACE_AVAILABLE, ex.code()); return null; }
            });
            Set<String> assigned = new HashSet<>(); int refused = 0;
            for (var result : workers.invokeAll(jobs)) { String id = result.get(); if (id == null) refused++; else assertTrue(assigned.add(id)); }
            assertEquals(1000, assigned.size()); assertEquals(0, refused);
            assertEquals(List.of(500, 300, 200, 0), core.getZoneCapacity().stream().map(CoreOperationsView.ZoneCapacity::committed).toList());
        }
    }
    @Test void restartingEntranceGateDiscardsItsOldOpeningPermission() {
        var gate = bindEntrance(); var a = core.enter(request(null)); core.requestEntrance(a.sessionId(), "IN");
        gate.stop(); gate.start(); assertFalse(gate.isOpen());
        var b = core.enter(request(null)); core.requestEntrance(b.sessionId(), "IN"); assertTrue(gate.isOpen());
        gate.stop();
    }
    @Test void entryAndExitRolesCannotReuseADeviceIdEvenAtDifferentGates() {
        var gate = bindEntrance(); var reusedGate = new SimulatedGateDevice("g-in", "OUT", clock, core);
        var sensor = new SimulatedExitSensor("s-out", "OUT", clock, core);
        rejects(ErrorCode.INVALID_REQUEST, () -> core.bindExitGate("OUT", reusedGate, sensor));
        var another = new SimulatedGateDevice("g-out", "OUT", clock, core); core.bindExitGate("OUT", another, sensor);
        rejects(ErrorCode.INVALID_REQUEST, () -> core.bindEntranceGate("OUT", another, "s-out")); gate.stop();
    }
    @Test void noShowCanLeaveAfterSecurityAuthorizationWithoutInventingParkingTime() {
        var entry = core.enter(request(null)); time.set(entry.arrivalDeadline().plusSeconds(1)); core.checkTimeouts();
        var status = incident(CoreRecord.IncidentType.NO_SHOW);
        var gate = new SimulatedGateDevice("g-out", "OUT", clock, core); var sensor = new SimulatedExitSensor("s-out", "OUT", clock, core);
        core.bindExitGate("OUT", gate, sensor); gate.start(); sensor.start();
        rejects(ErrorCode.DEADLINE_EXCEEDED, () -> core.requestExit(entry.sessionId(), "OUT"));
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), status.incident().id(), status.version(), CoreRecord.Action.EXTEND_EXIT,
                "SECURITY", "Vehicle found before bay arrival", time.get().plusSeconds(60)));
        core.readExitPlate("OUT", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(entry.sessionId(), "OUT"); assertTrue(gate.isOpen());
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "s-out", DeviceEventType.EXIT_DETECTED, time.get(), entry.sessionId(), null, null, null));
        assertEquals(SessionStatus.CLOSED, visit(entry).status()); assertNull(visit(entry).parkingStartTime()); assertEquals(0, visit(entry).amountDue().signum());
        assertFalse(core.getAlerts().getFirst().active()); gate.stop(); sensor.stop();
    }
    @Test void ordinaryPaymentCanBeFollowedByASeparateLateExitFinePayment() {
        var entry = parked(null); time.set(time.get().plusSeconds(60)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var originalPayment = new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit(entry).amountDue(), Currency.getInstance("EUR"), PaymentMethod.CARD);
        var paid = core.pay(originalPayment); time.set(time.get().plusSeconds(901)); core.checkTimeouts();
        core.resolveIncident(resolution(incident(CoreRecord.IncidentType.LATE_EXIT), CoreRecord.Action.CONFIRM_FINE));
        assertEquals(paid, core.pay(originalPayment)); assertEquals(0, BigDecimal.TEN.compareTo(visit(entry).amountDue()));
        core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), BigDecimal.TEN, Currency.getInstance("EUR"), PaymentMethod.CARD));
        assertEquals(2, core.getPayments(entry.sessionId()).size()); assertEquals(0, visit(entry).amountDue().signum());
    }
}
