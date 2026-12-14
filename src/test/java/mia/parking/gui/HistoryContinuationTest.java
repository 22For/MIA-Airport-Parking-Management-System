/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static mia.parking.gui.GuiTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.swing.*;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import mia.parking.simulation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class HistoryContinuationTest {
    @TempDir Path dir;
    TestClock time;
    SimulationClock clock;
    EntryParkingService core;

    @BeforeEach void setup() throws Exception {
        time = new TestClock(); clock = clock(time);
        core = new EntryParkingService(AirportLayout.load(AIRPORT), clock, PricingConfig.load(PRICE),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }

    EntryResult cancelled(String plate, boolean admitted) {
        var request = new EntryRequest(UUID.randomUUID(), new Vehicle(plate, "US"), null,
                new Hall("H1"), null, null, null, false, false);
        var entry = core.enter(request);
        if (admitted) {
            var gate = new SimulatedGateDevice("history-in", "IN", clock, core);
            core.bindEntranceGate("IN", gate, "history-camera"); gate.start();
            core.reportDeviceStatus(new DeviceView("history-camera", DeviceView.DeviceType.CAMERA,
                    "IN", DeviceView.Status.ONLINE, clock.instant(), null));
            try {
                core.requestEntrance(entry.sessionId(), "IN");
                core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "history-camera", DeviceEventType.ENTRY_PASSED,
                        clock.instant(), entry.sessionId(), null, request.vehicle(), null));
            } finally { gate.stop(); }
        }
        time.advance(601); core.checkTimeouts();
        assertEquals(SessionStatus.CANCELLED, core.findSession(entry.sessionId()).orElseThrow().status());
        return entry;
    }

    @Test void pendingCapturesHistoryIdentityAndLocksCommandsWithoutBlockingEdt() throws Exception {
        var first = cancelled("ADMITTED", true);
        cancelled("NOT-ADMITTED", false);
        try (var tasks = new GuiTasks()) {
            var pending = new CompletableFuture<SessionView>();
            var calledId = new AtomicReference<UUID>(); var calledStatus = new AtomicReference<SessionStatus>();
            var calls = new AtomicInteger(); var refresh = new AtomicBoolean();
            var panel = edt(() -> new HistoryBillingPanel(core, clock, tasks, (id, state) -> {
                assertFalse(SwingUtilities.isEventDispatchThread()); calls.incrementAndGet();
                calledId.set(id); calledStatus.set(state); return pending;
            }, () -> { assertTrue(SwingUtilities.isEventDispatchThread()); refresh.set(true); }));
            selectVisit(panel, "ADMITTED"); await(() -> enabled(panel, "passExitButton"));
            click(panel, "passExitButton");
            selectVisit(panel, "NOT-ADMITTED");
            for (String action : List.of("payButton", "exitButton", "passExitButton", "settleButton"))
                assertFalse(enabled(panel, action));
            edt(() -> { ((JButton) field(panel, "passExitButton")).doClick(); return null; });
            await(() -> calls.get() == 1); assertEquals(first.sessionId(), calledId.get());
            assertEquals(SessionStatus.CANCELLED, calledStatus.get());
            var otherTask = new CountDownLatch(1);
            tasks.submit(() -> true, v -> otherTask.countDown(), e -> fail(e));
            assertTrue(otherTask.await(3, TimeUnit.SECONDS));
            // Stub completion validates the GUI bridge, not B's currently unsupported cancelled exit.
            pending.complete(core.findSession(first.sessionId()).orElseThrow()); await(refresh::get);
            assertTrue(text(panel, "message").contains("ADMITTED"));
            assertTrue(core.exitObservation(first.sessionId()).isEmpty());
            assertTrue(core.getPayments(first.sessionId()).isEmpty());
        }
    }

    @Test void noAdmissionAndMissingRuntimeCannotContinue() throws Exception {
        cancelled("OUTSIDE", false); cancelled("INSIDE", true);
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new HistoryBillingPanel(core, clock, tasks, (id, status) -> {
                fail("No entrance evidence must not reach Devices"); return null;
            }, () -> {}));
            selectVisit(panel, "OUTSIDE"); await(() -> edt(() -> !(boolean) field(panel, "refreshing")));
            assertFalse(enabled(panel, "passExitButton"));
            var disconnected = edt(() -> new HistoryBillingPanel(core, clock, tasks));
            selectVisit(disconnected, "INSIDE"); assertFalse(enabled(disconnected, "passExitButton"));
        }
    }

    @Test void exitGateIsShownAsTextUntilMoreThanOneLaneIsAvailable() throws Exception {
        var legacy = new EntryParkingService(AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")), clock,
                PricingConfig.load(PRICE), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new HistoryBillingPanel(legacy, clock, tasks));
            assertEquals("No exit available", text(panel, "fixedExitGate"));
            var east = new SimulatedExitSensor("billing-east-reader", "EAST", clock, legacy);
            var west = new SimulatedExitSensor("billing-west-reader", "WEST", clock, legacy);
            try {
                east.start();
                edt(() -> { panel.refreshData(); return null; });
                await(() -> "EAST".equals(text(panel, "fixedExitGate")));
                assertFalse(edt(() -> ((JComboBox<?>) field(panel, "exitGate")).isVisible()));
                west.start();
                edt(() -> { panel.refreshData(); return null; });
                await(() -> edt(() -> ((JComboBox<?>) field(panel, "exitGate")).isVisible()));
                assertEquals("EAST", edt(() -> ((JComboBox<?>) field(panel, "exitGate")).getSelectedItem()));
                assertFalse(edt(() -> ((JLabel) field(panel, "fixedExitGate")).isVisible()));
            } finally { west.stop(); east.stop(); }
        }
    }

    @ParameterizedTest @EnumSource(value=ErrorCode.class, names={"PAYMENT_REQUIRED", "DEADLINE_EXCEEDED", "DEVICE_FAILURE", "INVALID_STATE"})
    void synchronousAndWrappedFailuresKeepCoreCodeAndDoNotFabricateExit(ErrorCode code) throws Exception {
        var entry = cancelled("REFUSED", true);
        for (boolean synchronous : new boolean[]{true, false}) try (var tasks = new GuiTasks()) {
            var refreshed = new AtomicBoolean();
            var panel = edt(() -> new HistoryBillingPanel(core, clock, tasks, (id, status) -> {
                var error = new ParkingException(code, "Core <detail>");
                if (synchronous) throw error;
                return CompletableFuture.failedFuture(new CompletionException(error));
            }, () -> { assertTrue(SwingUtilities.isEventDispatchThread()); refreshed.set(true); }));
            selectVisit(panel, "REFUSED"); await(() -> enabled(panel, "passExitButton")); click(panel, "passExitButton");
            await(refreshed::get);
            assertTrue(text(panel, "message").contains(code + ": Core &lt;detail&gt;"));
            assertEquals(SessionStatus.CANCELLED, core.findSession(entry.sessionId()).orElseThrow().status());
            assertTrue(core.exitObservation(entry.sessionId()).isEmpty()); assertTrue(core.getPayments(entry.sessionId()).isEmpty());
        }
    }

    @Test void staleCancelledSelectionCannotSendASecondPhysicalExit() throws Exception {
        var entry = cancelled("ALREADY-EXITED", true);
        var incident = core.getIncidents().getFirst();
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(), incident.version(),
                CoreRecord.Action.EXTEND_EXIT, "SECURITY", "Vehicle located", clock.instant().plusSeconds(120)));
        try (var tasks = new GuiTasks()) {
            var calls = new AtomicInteger();
            var panel = edt(() -> new HistoryBillingPanel(core, clock, tasks, (id, status) -> {
                calls.incrementAndGet(); return CompletableFuture.completedFuture(core.findSession(id).orElseThrow());
            }, () -> {}));
            selectVisit(panel, "ALREADY-EXITED"); await(() -> enabled(panel, "passExitButton"));
            var gate = new SimulatedGateDevice("history-out", "OUT", clock, core);
            var sensor = new SimulatedExitSensor("history-exit", "OUT", clock, core);
            try {
                core.bindExitGate("OUT", gate, sensor); gate.start(); sensor.start();
                core.readExitPlate("OUT", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
                core.requestExit(entry.sessionId(), "OUT");
                core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "history-exit", DeviceEventType.EXIT_DETECTED,
                        clock.instant(), entry.sessionId(), null,
                        core.getSessionDetails(entry.sessionId()).visit().session().vehicle(), null));
            } finally { sensor.stop(); gate.stop(); }
            assertEquals("CANCELLED", rowStatus(panel, "ALREADY-EXITED"));
            click(panel, "passExitButton");
            await(() -> text(panel, "message").contains("INVALID_STATE"));
            await(() -> rowStatus(panel, "ALREADY-EXITED").equals("CLOSED"));
            assertEquals(0, calls.get()); assertFalse(enabled(panel, "passExitButton"));
            assertTrue(core.exitObservation(entry.sessionId()).isPresent());
            assertTrue(core.getPayments(entry.sessionId()).isEmpty());
        }
    }

    @Test void unavailableZoneQueryClearsPreviousAirportFigures() throws Exception {
        var service = (ParkingService) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ParkingService.class, CoreOperationsService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("statisticsForZone")) {
                        assertFalse(SwingUtilities.isEventDispatchThread());
                        throw new UnsupportedOperationException("Zone history unavailable");
                    }
                    try { return method.invoke(core, args); }
                    catch (java.lang.reflect.InvocationTargetException ex) { throw ex.getCause(); }
                });
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new StatisticsPanel(service, clock, tasks, core.getZones()));
            edt(() -> { panel.refreshData(); return null; });
            await(() -> text(panel, "message").contains("history samples"));
            assertFalse(edt(() -> ((List<?>)field(field(panel, "chart"), "points")).isEmpty()));
            edt(() -> { ((JComboBox<?>)field(panel, "zone")).setSelectedItem("PUBLIC"); return null; });
            await(() -> text(panel, "message").startsWith("History unavailable"));
            assertTrue(edt(() -> ((List<?>)field(field(panel, "chart"), "points")).isEmpty()));
            assertEquals("Unavailable", text(panel, "entranceAverage"));
            assertEquals("Unavailable", text(panel, "exitAverage"));
            for (String model : List.of("daily", "monthly"))
                assertEquals(0, edt(() -> ((javax.swing.table.DefaultTableModel)field(panel, model)).getRowCount()));
        }
    }
}
