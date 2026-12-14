/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import mia.parking.device.*;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.gui.ParkingViewListener;
import mia.parking.service.*;
import mia.parking.simulation.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class OperationalAlertsTest extends OperationsFixture {
    @Test void arrivalDeadlineIsInclusiveAndTimeoutCancelsExactlyOnce() throws Exception {
        setup("standard"); var request = request(null); var entry = core.enter(request); register(entry);
        time.set(entry.arrivalDeadline()); core.checkTimeouts(); assertTrue(core.getAlerts().isEmpty());
        time.set(time.get().plusNanos(1)); core.checkTimeouts(); core.checkTimeouts();
        assertEquals(SessionStatus.CANCELLED, visit(entry).status()); assertEquals(OccupancyStatus.FREE, bay(entry).occupancy());
        assertEquals(new BigDecimal("0.00"), visit(entry).amountDue()); assertNull(visit(entry).exitTime());
        assertEquals(1, core.getAlerts().size()); assertEquals(AlertView.Type.ARRIVAL_TIMEOUT, core.getAlerts().getFirst().type());
        assertEquals(entry, core.enter(request)); // A replay never silently creates a replacement visit.
        var next = core.enter(request(null)); assertEquals(entry.spaceId(), next.spaceId());
        rejects(ErrorCode.INVALID_STATE, () -> core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED)));
        assertEquals(SessionStatus.ASSIGNED, visit(next).status()); assertEquals(OccupancyStatus.RESERVED, bay(next).occupancy());
        assertThrows(UnsupportedOperationException.class, () -> core.getAlerts().clear());
    }
    @Test void exactDeadlineArrivalIsAcceptedAndNoShowDoesNotReenableDisabledBay() throws Exception {
        setup("standard"); var arrived = core.enter(request(null)); register(arrived); time.set(arrived.arrivalDeadline());
        core.onDeviceEvent(event(arrived, DeviceEventType.SPACE_ARRIVED)); core.checkTimeouts(); assertTrue(core.getAlerts().isEmpty());
        var absent = core.enter(request(null)); core.setSpaceOperation(absent.spaceId(), OperationalStatus.DISABLED);
        time.set(absent.arrivalDeadline().plusSeconds(1)); core.checkTimeouts();
        assertEquals(OperationalStatus.DISABLED, bay(absent).operation()); assertEquals(OccupancyStatus.FREE, bay(absent).occupancy());
        assertEquals(OccupancyStatus.OCCUPIED, bay(arrived).occupancy());
    }
    @Test void parkingAndExitOvertimePreserveOccupancyBalanceAndPhysicalExitBoundary() throws Exception {
        setup("standard"); var entry = parked(null);
        time.set(START.plus(Duration.ofHours(2))); core.checkTimeouts(); assertTrue(core.getAlerts().isEmpty());
        time.set(time.get().plusNanos(1)); core.checkTimeouts(); core.checkTimeouts();
        assertEquals(1, core.getAlerts().size()); assertEquals(OccupancyStatus.OCCUPIED, bay(entry).occupancy());
        assertEquals(new BigDecimal("11.00"), visit(entry).amountDue());
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT)); assertFalse(core.getAlerts().getFirst().active());
        time.set(visit(entry).exitDeadline()); core.checkTimeouts(); assertEquals(1, core.getAlerts().size());
        time.set(time.get().plusNanos(1)); core.checkTimeouts(); core.checkTimeouts();
        assertEquals(2, core.getAlerts().size()); assertTrue(core.getAlerts().stream().anyMatch(a -> a.type() == AlertView.Type.EXIT_TIMEOUT && a.active()));
        assertEquals(new BigDecimal("11.00"), visit(entry).amountDue()); assertEquals(SessionStatus.AWAITING_EXIT, visit(entry).status());
        assertNull(visit(entry).exitTime());
        var gate = new SimulatedGateDevice("g", "EAST", clock, core); var exit = new SimulatedExitSensor("e", "EAST", clock, core);
        try {
            gate.start(); exit.start(); core.bindExitGate("EAST", gate, exit);
            core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "e", DeviceEventType.EXIT_DETECTED, time.get(), entry.sessionId(), null, null, null));
            assertEquals(SessionStatus.CLOSED, visit(entry).status()); assertTrue(core.getAlerts().stream().noneMatch(AlertView::active));
            assertTrue(core.exitObservation(entry.sessionId()).orElseThrow().afterDeadline());
        } finally { gate.stop(); exit.stop(); }
    }
    @Test void lateDepartureRaisesResolvedAlertEvenWithoutAnEarlierTimerTick() throws Exception {
        setup("standard"); var entry = parked(null); time.set(START.plus(Duration.ofHours(3)));
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        assertEquals(1, core.getAlerts().size()); assertFalse(core.getAlerts().getFirst().active());
        assertEquals(AlertView.Type.PARKING_OVERTIME, core.getAlerts().getFirst().type());
    }
    @ParameterizedTest @EnumSource(value=DeviceView.DeviceType.class, names={"SPACE_SENSOR", "CAMERA"})
    void faultyBayDeviceDisablesAllocationWithoutLosingAnOccupiedVehicle(DeviceView.DeviceType type) throws Exception {
        setup("standard"); var entry = parked(null);
        var fault = new DeviceView("fault", type, entry.spaceId(), DeviceView.Status.FAULT, time.get(), "Injected fault");
        core.reportDeviceStatus(fault); core.reportDeviceStatus(fault);
        var event = new DeviceEvent(UUID.randomUUID(), "fault", DeviceEventType.DEVICE_FAULT, time.get(), null, null, null, "Injected fault");
        core.onDeviceEvent(event); core.onDeviceEvent(event);
        assertEquals(1, core.getAlerts().size()); assertEquals(OperationalStatus.DISABLED, bay(entry).operation());
        assertEquals(OccupancyStatus.OCCUPIED, bay(entry).occupancy()); assertEquals(SessionStatus.PARKED, visit(entry).status());
        rejects(ErrorCode.DEVICE_FAILURE, () -> core.setSpaceOperation(entry.spaceId(), OperationalStatus.ENABLED));
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT)); assertEquals(OccupancyStatus.FREE, bay(entry).occupancy());
        assertNotEquals(entry.spaceId(), core.enter(request(null)).spaceId());
        core.reportDeviceStatus(new DeviceView("fault", type, entry.spaceId(), DeviceView.Status.ONLINE, time.get(), null));
        assertFalse(core.getAlerts().getFirst().active()); assertEquals(OperationalStatus.DISABLED, bay(entry).operation());
        core.setSpaceOperation(entry.spaceId(), OperationalStatus.ENABLED); assertEquals(entry.spaceId(), core.enter(request(null)).spaceId());
    }
    @Test void realBSensorStatusAndFaultEventBecomeOneIncidentAndSelfTestResolvesIt() throws Exception {
        setup("standard"); String bay = core.dashboard().spaces().getFirst().spaceId();
        var sensor = new SimulatedSpaceSensor("b-sensor", bay, clock, core); AtomicReference<RuntimeException> rejected = new AtomicReference<>();
        var subscription = sensor.subscribe(e -> { try { core.onDeviceEvent(e); } catch (RuntimeException ex) { rejected.set(ex); } });
        try {
            sensor.start(); sensor.reportFault("Disconnected"); assertNull(rejected.get()); assertEquals(1, core.getAlerts().size());
            sensor.completeSelfTest(); assertFalse(core.getAlerts().getFirst().active());
            sensor.reportFault("Disconnected again"); assertEquals(2, core.getAlerts().size());
        } finally { subscription.close(); sensor.stop(); }
        assertEquals(1, core.getAlerts().stream().filter(AlertView::active).count());
    }
    @Test void routineHealthChangesUseTheDeviceStreamWithoutRebuildingEveryBay() throws Exception {
        setup("standard");
        var reports = new ArrayList<DeviceView.Status>();
        var snapshots = new ArrayList<DashboardView>();
        core.subscribe(new ParkingViewListener() {
            @Override public void onDashboardChanged(DashboardView view) { snapshots.add(view); }
            @Override public void onDeviceStatusChanged(DeviceView device) { reports.add(device.operationalStatus()); }
            @Override public void onError(ErrorCode code, String message) { fail(message); }
        });
        var gate = new SimulatedGateDevice("test", "EAST", clock, core);
        gate.start();
        gate.stop();
        assertEquals(List.of(DeviceView.Status.ONLINE, DeviceView.Status.OFFLINE), reports);
        assertTrue(snapshots.isEmpty());
    }
    @Test void normalDeviceShutdownDoesNotDisableAllBaysOrCreateFaults() throws Exception {
        setup("standard"); var sensor = new SimulatedSpaceSensor("b", core.dashboard().spaces().getFirst().spaceId(), clock, core);
        sensor.start(); sensor.stop(); assertTrue(core.getAlerts().isEmpty());
        assertTrue(core.dashboard().spaces().stream().allMatch(s -> s.operation() == OperationalStatus.ENABLED));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "unknown", DeviceEventType.DEVICE_FAULT,
                time.get(), null, null, null, "Not registered")));
    }
    @Test void backgroundMonitorDetectsTimeoutAndCanBeClosedByComposition() throws Exception {
        setup("standard"); var entry = core.enter(request(null)); var notified = new CountDownLatch(1);
        core.subscribe(new ParkingViewListener() {
            @Override public void onDashboardChanged(DashboardView view) { if (!core.getAlerts().isEmpty()) notified.countDown(); }
            @Override public void onError(ErrorCode code, String message) { fail(message); }
        });
        time.set(entry.arrivalDeadline().plusSeconds(1));
        try (var monitor = new CoreMonitor(core, Duration.ofMillis(10))) {
            assertTrue(notified.await(3, TimeUnit.SECONDS)); assertTrue(monitor.failure().isEmpty());
        }
        assertEquals(SessionStatus.CANCELLED, visit(entry).status());
    }
    @Test void timerClosesExpiredGateAuthorizationWithoutInventingAnExit() throws Exception {
        setup("standard"); var entry = parked(null); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT));
        core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit(entry).amountDue(), Currency.getInstance("EUR"), PaymentMethod.CARD));
        var gate = new SimulatedGateDevice("g", "EAST", clock, core); var exit = new SimulatedExitSensor("e", "EAST", clock, core);
        try {
            gate.start(); exit.start(); core.bindExitGate("EAST", gate, exit);
            core.readExitPlate("EAST", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
            core.requestExit(entry.sessionId(), "EAST");
            time.set(visit(entry).exitDeadline()); core.checkTimeouts(); assertTrue(gate.isOpen());
            time.set(time.get().plusNanos(1)); core.checkTimeouts(); assertFalse(gate.isOpen());
            assertEquals(SessionStatus.AWAITING_EXIT, visit(entry).status()); assertNull(visit(entry).exitTime());
            var next = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("NEXT-PLATE", "US"), null,
                    new Hall("H1"), null, null, null, false, false));
            register(next); core.onDeviceEvent(event(next, DeviceEventType.SPACE_ARRIVED));
            core.onDeviceEvent(event(next, DeviceEventType.SPACE_LEFT));
            core.pay(new PaymentRequest(UUID.randomUUID(), next.sessionId(), visit(next).amountDue(), Currency.getInstance("EUR"), PaymentMethod.CARD));
            core.readExitPlate("EAST", core.findSession(next.sessionId()).orElseThrow().plateNumber(), "US");
            core.requestExit(next.sessionId(), "EAST"); assertTrue(gate.isOpen());
        } finally { gate.stop(); exit.stop(); }
    }
}
