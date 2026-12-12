/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import mia.parking.simulation.*;
import static org.junit.jupiter.api.Assertions.*;

class OperationsReadModelTest extends OperationsFixture {
    static final Instant NOW = Instant.parse("2026-12-02T09:00:00Z");
    static final String AIRPORT = """
            {"halls":["H1","H2"],"gates":["IN","OUT"],"zones":[
              {"zoneId":"WEST","floor":0,"groups":[{"groupId":"W","numberOfSpaces":2,
                "chargingAvailable":true,"accessible":false,
                "distancesToHalls":{"H1":10,"H2":100},"distancesToGates":{"IN":10,"OUT":10}}]},
              {"zoneId":"EAST","floor":0,"groups":[{"groupId":"E","numberOfSpaces":2,
                "chargingAvailable":true,"accessible":false,
                "distancesToHalls":{"H1":100,"H2":10},"distancesToGates":{"IN":10,"OUT":10}}]}]}
            """;
    @BeforeEach void before() throws Exception {
        time.set(NOW);
        core = new EntryParkingService(AirportLayout.fromJson(AIRPORT), clock,
                PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }
    EntryRequest requestIn(String hall, String member) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("READ-" + UUID.randomUUID(), "US"), "FL-" + hall,
                new Hall(hall), "Demo Air", null, member, false, false, "H2", "IN");
    }
    @Override EntryRequest request(String member) { return requestIn("H1", member); }
    DeviceEvent wrong(EntryResult visitor, String space, DeviceEventType type) {
        core.reportDeviceStatus(new DeviceView("s-" + space, DeviceView.DeviceType.SPACE_SENSOR,
                space, DeviceView.Status.ONLINE, time.get(), null));
        return new DeviceEvent(UUID.randomUUID(), "s-" + space, type, time.get(), visitor.sessionId(), space, null, null);
    }
    void pay(EntryResult entry) {
        core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit(entry).amountDue(),
                Currency.getInstance("EUR"), PaymentMethod.CARD));
    }
    CoreOperationsView.Statistics zone(String zone, Instant from, Instant to, Duration interval) {
        return core.statisticsForZone(zone, from, to, interval);
    }
    static void reconciles(OperationsDetailsView.ChargeDetails charge) {
        assertEquals(0, charge.parkingFee().subtract(charge.discount()).subtract(charge.monthlyCoverage())
                .add(charge.overtimePenalty()).compareTo(charge.parkingTotal()));
        assertEquals(0, charge.parkingTotal().add(charge.confirmedFines()).subtract(charge.directPayments())
                .subtract(charge.settlementCredit()).compareTo(charge.amountDue()));
    }

    @Test void wrongBayShowsObservedVehicleSeparatelyFromReservationAndDestination() {
        var intruder = core.enter(request(null)); var owner = core.enter(requestIn("H2", null));
        var observation = wrong(intruder, owner.spaceId(), DeviceEventType.SPACE_ARRIVED);
        core.onDeviceEvent(observation); core.onDeviceEvent(observation);
        CoreOperationsService queries = core;
        var details = queries.getBayDetails(owner.spaceId());
        assertEquals(OccupancyStatus.OCCUPIED, details.space().occupancy());
        assertEquals(owner.sessionId(), details.allocatedVisit().session().sessionId());
        assertEquals(intruder.sessionId(), details.observedVisits().getFirst().session().sessionId());
        assertEquals("H1", details.observedVisits().getFirst().session().hall().id());
        assertEquals("FL-H1", details.observedVisits().getFirst().session().flightNumber());
        assertEquals("H2", details.space().hall().id());
        assertEquals(1, details.observedVisits().size()); assertEquals(1, details.openIncidents().size());
        core.onDeviceEvent(wrong(intruder, owner.spaceId(), DeviceEventType.SPACE_LEFT));
        var after = queries.getBayDetails(owner.spaceId());
        assertTrue(after.observedVisits().isEmpty()); assertTrue(after.openIncidents().isEmpty());
        assertEquals(OccupancyStatus.RESERVED, after.space().occupancy());
        assertEquals(1, details.observedVisits().size()); // Earlier snapshots stay stable after Core changes.
        register(owner); core.onDeviceEvent(event(owner, DeviceEventType.SPACE_ARRIVED));
        assertEquals(owner.sessionId(), queries.getBayDetails(owner.spaceId()).observedVisits().getFirst().session().sessionId());
    }

    @Test void twoIntrudersRemainDistinctAndOneDepartureDoesNotHideTheOther() {
        var first = core.enter(request(null)); var second = core.enter(request(null)); var owner = core.enter(requestIn("H2", null));
        core.onDeviceEvent(wrong(first, owner.spaceId(), DeviceEventType.SPACE_ARRIVED));
        core.onDeviceEvent(wrong(second, owner.spaceId(), DeviceEventType.SPACE_ARRIVED));
        assertEquals(2, core.getBayDetails(owner.spaceId()).observedVisits().size());
        core.onDeviceEvent(wrong(first, owner.spaceId(), DeviceEventType.SPACE_LEFT));
        assertEquals(second.sessionId(), core.getBayDetails(owner.spaceId()).observedVisits().getFirst().session().sessionId());
        assertEquals(OccupancyStatus.OCCUPIED, core.getBayDetails(owner.spaceId()).space().occupancy());
    }

    @Test void parkingOvertimeAndSensorFaultAreVisibleWithoutBorrowingAnOldVisitsAlerts() {
        var old = parked(null); time.set(NOW.plusSeconds(7201)); core.checkTimeouts();
        assertTrue(core.getBayDetails(old.spaceId()).activeAlerts().stream().anyMatch(a -> a.type() == AlertView.Type.PARKING_OVERTIME));
        core.onDeviceEvent(event(old, DeviceEventType.SPACE_LEFT));
        time.set(time.get().plusSeconds(901)); core.checkTimeouts();
        var next = core.enter(request(null)); assertEquals(old.spaceId(), next.spaceId());
        assertTrue(core.getSessionDetails(old.sessionId()).activeAlerts().stream().anyMatch(a -> a.type() == AlertView.Type.EXIT_TIMEOUT));
        assertTrue(core.getBayDetails(next.spaceId()).activeAlerts().isEmpty());
        core.reportDeviceStatus(new DeviceView("s-" + next.spaceId(), DeviceView.DeviceType.SPACE_SENSOR,
                next.spaceId(), DeviceView.Status.FAULT, time.get(), "Disconnected"));
        assertTrue(core.getBayDetails(next.spaceId()).activeAlerts().stream().anyMatch(a -> a.type() == AlertView.Type.DEVICE_FAULT));
    }

    @Test void financialDetailsDistinguishChargeFromCashAndStayFrozenAfterLeaving() {
        var entry = parked(null); time.set(NOW.plusSeconds(10860)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var before = core.getSessionDetails(entry.sessionId()); reconciles(before.charge());
        assertEquals(0, before.charge().directPayments().signum());
        pay(entry); time.set(time.get().plusSeconds(1200));
        var after = core.getSessionDetails(entry.sessionId()); reconciles(after.charge());
        assertEquals(before.charge().parkingTotal(), after.charge().parkingTotal());
        assertEquals(0, before.balance().amountDue().compareTo(after.charge().directPayments()));
        assertEquals(0, after.balance().amountDue().signum());
        assertEquals(0, after.charge().settlementCredit().signum());
    }

    @Test void entryTimeMembershipSurvivesLaterDisablingAndCategoryChanges() {
        core.updateMember(create("MEM", MemberCategory.SUBSCRIBER));
        var entry = parked("MEM"); var before = core.getSessionDetails(entry.sessionId());
        core.updateMember(change(core.findMember("MEM").orElseThrow(), MemberCategory.AIRLINE_STAFF, false));
        var after = core.getSessionDetails(entry.sessionId());
        assertEquals(before.membershipAtEntry(), after.membershipAtEntry());
        assertEquals(MemberCategory.SUBSCRIBER, after.membershipAtEntry().category());
        assertEquals(before.charge(), after.charge());
    }

    @Test void employeeDeferredBillIsNotPresentedAsMoneyReceived() throws Exception {
        core = new EntryParkingService(AirportLayout.load(CoreCompletionTest.AIRPORT), clock,
                PricingConfig.load(Path.of("files/config/pricing-operations.json")), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        core.updateMember(create("EMP", MemberCategory.AIRPORT_EMPLOYEE));
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("EMP", "US"), null, new Hall("H1"), null,
                null, "EMP", false, false, "H2"));
        register(entry); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(NOW.plusSeconds(3600)); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        var charge = core.getSessionDetails(entry.sessionId()).charge(); reconciles(charge);
        assertTrue(charge.deferredAmount().signum() > 0); assertEquals(0, charge.directPayments().signum());
        assertEquals(0, charge.amountDue().signum()); assertEquals(charge.deferredAmount(), charge.settlementCredit());
        time.set(Instant.parse("2027-01-01T00:00:00Z")); core.checkTimeouts();
        var settled = core.getSessionDetails(entry.sessionId()).charge(); reconciles(settled);
        assertEquals(0, settled.deferredAmount().signum()); assertEquals(0, settled.directPayments().signum());
        assertEquals(charge.settlementCredit(), settled.settlementCredit());
    }

    @Test void zoneHistoryUsesActualIntrusionLocationAndDoesNotDoubleCountReservedBay() {
        var intruder = core.enter(request(null)); var owner = core.enter(requestIn("H2", null));
        time.set(NOW.plusSeconds(10)); core.onDeviceEvent(wrong(intruder, owner.spaceId(), DeviceEventType.SPACE_ARRIVED));
        time.set(NOW.plusSeconds(20)); core.onDeviceEvent(wrong(intruder, owner.spaceId(), DeviceEventType.SPACE_LEFT));
        var west = zone("WEST", NOW, time.get().plusNanos(1), Duration.ofSeconds(10));
        var east = zone("EAST", NOW, time.get().plusNanos(1), Duration.ofSeconds(10));
        assertEquals(List.of(0, 0, 0), west.occupancy().stream().map(CoreOperationsView.OccupancyPoint::occupied).toList());
        assertEquals(List.of(1, 1, 1), west.occupancy().stream().map(CoreOperationsView.OccupancyPoint::reserved).toList());
        assertEquals(List.of(0, 1, 0), east.occupancy().stream().map(CoreOperationsView.OccupancyPoint::occupied).toList());
        assertEquals(List.of(1, 0, 1), east.occupancy().stream().map(CoreOperationsView.OccupancyPoint::reserved).toList());
        assertTrue(east.occupancy().stream().allMatch(p -> p.total() == 2));
        assertEquals(4, core.statistics(NOW, time.get().plusNanos(1), Duration.ofSeconds(10)).occupancy().getFirst().total());
    }

    @Test void cancelledReservationEndsAtTimeoutDetectionAndUnknownZoneIsRejected() {
        var entry = core.enter(request(null)); time.set(entry.arrivalDeadline().plusSeconds(1)); core.checkTimeouts();
        var report = zone("WEST", NOW, time.get().plusNanos(1), Duration.ofSeconds(1));
        assertEquals(1, report.occupancy().getFirst().reserved()); assertEquals(0, report.occupancy().getLast().reserved());
        rejects(ErrorCode.NOT_FOUND, () -> zone("missing", NOW, time.get(), Duration.ofSeconds(1)));
        rejects(ErrorCode.NOT_FOUND, () -> core.getBayDetails("missing"));
        rejects(ErrorCode.NOT_FOUND, () -> core.getSessionDetails(UUID.randomUUID()));
    }

    @Test void statisticsRejects10001stPartialSampleAndAcceptsHugeSingleInterval() {
        time.set(NOW.plusSeconds(10000));
        assertEquals(10000, core.statistics(NOW, time.get(), Duration.ofSeconds(1)).occupancy().size());
        assertThrows(IllegalArgumentException.class, () -> core.statistics(NOW, time.get().plusNanos(1), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> zone("WEST", NOW, time.get().plusNanos(1), Duration.ofSeconds(1)));
        assertEquals(1, core.statistics(NOW, time.get(), Duration.ofSeconds(Long.MAX_VALUE)).occupancy().size());
        assertThrows(IllegalArgumentException.class, () -> core.statistics(Instant.MIN, time.get(), Duration.ofNanos(1)));
    }

    @Test void zoneTrafficAndTravelUsePhysicalCrossingsAndAssignedZone() {
        var in = new SimulatedGateDevice("in", "IN", clock, core); var out = new SimulatedGateDevice("out", "OUT", clock, core);
        var sensor = new SimulatedExitSensor("out-sensor", "OUT", clock, core);
        core.bindEntranceGate("IN", in, "camera"); core.bindExitGate("OUT", out, sensor);
        in.start(); out.start(); sensor.start();
        core.reportDeviceStatus(new DeviceView("camera", DeviceView.DeviceType.CAMERA, "IN", DeviceView.Status.ONLINE, NOW, null));
        try {
            var west = core.enter(request(null)); core.requestEntrance(west.sessionId(), "IN");
            time.set(NOW.plusSeconds(5)); core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "camera", DeviceEventType.ENTRY_PASSED, time.get(), west.sessionId(), null, core.getSessionDetails(west.sessionId()).visit().session().vehicle(), null));
            register(west); time.set(NOW.plusSeconds(35)); core.onDeviceEvent(event(west, DeviceEventType.SPACE_ARRIVED));
            time.set(NOW.plusSeconds(95)); core.onDeviceEvent(event(west, DeviceEventType.SPACE_LEFT)); pay(west);
            core.readExitPlate("OUT", core.findSession(west.sessionId()).orElseThrow().plateNumber(), "US");
            core.requestExit(west.sessionId(), "OUT");
            time.set(NOW.plusSeconds(115)); core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "out-sensor", DeviceEventType.EXIT_DETECTED, time.get(), west.sessionId(), null, null, null));
            var east = core.enter(requestIn("H2", null)); core.requestEntrance(east.sessionId(), "IN");
            time.set(NOW.plusSeconds(125)); core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "camera", DeviceEventType.ENTRY_PASSED, time.get(), east.sessionId(), null, core.getSessionDetails(east.sessionId()).visit().session().vehicle(), null));
            register(east); time.set(NOW.plusSeconds(145)); core.onDeviceEvent(event(east, DeviceEventType.SPACE_ARRIVED));
            var w = zone("WEST", NOW, time.get().plusNanos(1), Duration.ofSeconds(30));
            var e = zone("EAST", NOW, time.get().plusNanos(1), Duration.ofSeconds(30));
            assertEquals(Duration.ofSeconds(30), w.averageEntranceToBay()); assertEquals(Duration.ofSeconds(20), w.averageBayToExit());
            assertEquals(Duration.ofSeconds(20), e.averageEntranceToBay()); assertNull(e.averageBayToExit());
            assertEquals("H1", w.dailyHallTraffic().getFirst().hallId()); assertEquals(1, w.monthlyHallTraffic().getFirst().entries());
            assertEquals("H2", e.dailyHallTraffic().getFirst().hallId()); assertEquals(1, e.entranceTravelSamples());
            assertEquals(Duration.ofSeconds(25), core.statistics(NOW, time.get().plusNanos(1), Duration.ofSeconds(30)).averageEntranceToBay());
            var visit = core.getSessionDetails(west.sessionId()).visit();
            assertEquals(NOW, visit.session().entryTime()); assertEquals(NOW.plusSeconds(5), visit.entrancePassedAt());
            assertEquals("IN", visit.entranceGateId()); assertEquals("OUT", visit.exitGateId());
            assertEquals(NOW.plusSeconds(115), visit.session().exitTime());
        } finally { in.stop(); out.stop(); sensor.stop(); }
    }
}
