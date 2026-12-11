/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import mia.parking.device.DeviceEvent;
import mia.parking.device.DeviceEventListener;
import mia.parking.device.ParkingDevice;
import mia.parking.domain.DeviceEventType;
import mia.parking.domain.GateCommand;
import mia.parking.domain.Vehicle;
import mia.parking.domain.VehicleKind;
import mia.parking.dto.DeviceView;
import mia.parking.dto.EntryResult;
import mia.parking.service.Subscription;

class DeviceSimulationTest {
    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void spaceSensorEmitsBoundSpaceAndSessionWithoutMutatingCore() {
        List<DeviceEvent> events = new ArrayList<>();
        List<DeviceView> reports = new ArrayList<>();
        SimulatedSpaceSensor sensor = new SimulatedSpaceSensor("sensor-1", "B-001", CLOCK, reports::add);
        sensor.subscribe(events::add);

        assertThrows(IllegalStateException.class, () -> sensor.simulatePresence(UUID.randomUUID(), true));
        sensor.start();
        UUID sessionId = UUID.randomUUID();
        sensor.simulatePresence(sessionId, true);
        sensor.simulatePresence(sessionId, false);

        assertEquals(2, events.size());
        assertEquals(DeviceEventType.SPACE_ARRIVED, events.get(0).type());
        assertEquals(DeviceEventType.SPACE_LEFT, events.get(1).type());
        assertEquals("B-001", events.get(0).spaceId());
        assertEquals(sessionId, events.get(0).sessionId());
        assertEquals(NOW, events.get(0).occurredAt());
        assertNull(events.getFirst().vehicle());
        assertNull(events.getLast().vehicle());
        assertEquals(DeviceView.Status.ONLINE, reports.get(0).operationalStatus());
        assertEquals(NOW, reports.get(0).lastSelfTestTime());
    }

    @Test
    void spaceSensorCarriesCameraReadingsInArrivalAndDepartureEvents() {
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedCamera camera = new SimulatedCamera("camera-1", "B-001", CLOCK, ignored -> {});
        SimulatedSpaceSensor sensor = new SimulatedSpaceSensor("sensor-1", "B-001", CLOCK, ignored -> {});
        UUID sessionId = UUID.randomUUID();

        try (DeviceSimulation simulation = new DeviceSimulation(events::add)) {
            simulation.register(camera);
            simulation.register(sensor);
            simulation.startAll();

            sensor.simulatePresence(sessionId, true, camera.capturePlate("TEST123", "US"));
            sensor.simulatePresence(sessionId, false, camera.capturePlate("OTHER456", "CN"));
        }

        assertEquals(List.of(DeviceEventType.SPACE_ARRIVED, DeviceEventType.SPACE_LEFT),
                events.stream().map(DeviceEvent::type).toList());
        assertEquals(List.of(new Vehicle("TEST123", "US"), new Vehicle("OTHER456", "CN")),
                events.stream().map(DeviceEvent::vehicle).toList());
        for (DeviceEvent event : events) {
            assertEquals(sensor.deviceId(), event.deviceId());
            assertEquals(sessionId, event.sessionId());
            assertEquals(camera.locationId(), event.spaceId());
            assertEquals(NOW, event.occurredAt());
        }
    }

    @Test
    void cameraReportsItsBayAndCapturesTheSuppliedPlateWhileOnline() {
        List<DeviceView> reports = new ArrayList<>();
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedCamera camera = new SimulatedCamera("camera-1", "B-001", CLOCK, reports::add);

        assertThrows(IllegalStateException.class, () -> camera.capturePlate("TEST123", "US"));

        try (DeviceSimulation simulation = new DeviceSimulation(events::add)) {
            simulation.register(camera);
            simulation.startAll();

            assertEquals(new DeviceView("camera-1", DeviceView.DeviceType.CAMERA, "B-001",
                    DeviceView.Status.ONLINE, NOW, null), reports.getFirst());
            assertEquals(new Vehicle("TEST123", "US"), camera.capturePlate("TEST123", "US"));
            assertEquals(new Vehicle("OTHER456", "CN"), camera.capturePlate("OTHER456", "CN"));
            assertEquals(new Vehicle("TRUCK1", "US", VehicleKind.COMMERCIAL),
                    camera.capturePlate("TRUCK1", "US", VehicleKind.COMMERCIAL));
            assertThrows(IllegalArgumentException.class, () -> camera.capturePlate(" ", "US"));
            assertThrows(IllegalArgumentException.class, () -> camera.capturePlate("TEST123", " "));
            assertTrue(events.isEmpty());
        }

        assertEquals(new DeviceView("camera-1", DeviceView.DeviceType.CAMERA, "B-001",
                DeviceView.Status.OFFLINE, NOW, null), reports.getLast());
        assertThrows(IllegalStateException.class, () -> camera.capturePlate("TEST123", "US"));
    }

    @Test
    void cameraReportsFaultBeforeItsEventAndResumesCaptureAfterSelfTest() {
        List<DeviceView> reports = new ArrayList<>();
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedCamera camera = new SimulatedCamera("camera-1", "B-001", CLOCK, reports::add);
        camera.subscribe(event -> {
            assertEquals(new DeviceView("camera-1", DeviceView.DeviceType.CAMERA, "B-001",
                    DeviceView.Status.FAULT, NOW, "Lens blocked"), reports.getLast());
            events.add(event);
        });
        camera.start();

        camera.reportFault("Lens blocked");

        assertThrows(IllegalStateException.class, () -> camera.capturePlate("TEST123", "US"));
        assertEquals(1, events.size());
        DeviceEvent event = events.getFirst();
        assertEquals(DeviceEventType.DEVICE_FAULT, event.type());
        assertEquals(camera.deviceId(), event.deviceId());
        assertEquals(NOW, event.occurredAt());
        assertEquals("Lens blocked", event.detail());
        assertNull(event.sessionId());
        assertNull(event.spaceId());
        assertNull(event.vehicle());

        camera.completeSelfTest();
        assertEquals(new DeviceView("camera-1", DeviceView.DeviceType.CAMERA, "B-001",
                DeviceView.Status.ONLINE, NOW, null), reports.getLast());
        assertEquals(new Vehicle("TEST123", "US"), camera.capturePlate("TEST123", "US"));
    }

    @Test
    void entryAndExitDevicesEmitTheirRequiredPayloads() {
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedEntryTerminal entry = new SimulatedEntryTerminal("entry-1", "gate-in", CLOCK, ignored -> {});
        SimulatedExitSensor exit = new SimulatedExitSensor("exit-1", "gate-out", CLOCK, ignored -> {});
        entry.subscribe(events::add);
        exit.subscribe(events::add);
        entry.start();
        exit.start();

        Vehicle vehicle = new Vehicle("TEST123", "US");
        UUID sessionId = UUID.randomUUID();
        entry.simulateVehicleDetected(vehicle);
        exit.simulateExit(sessionId);

        assertEquals(DeviceEventType.ENTRY_DETECTED, events.get(0).type());
        assertEquals(vehicle, events.get(0).vehicle());
        assertEquals(DeviceEventType.EXIT_DETECTED, events.get(1).type());
        assertEquals(sessionId, events.get(1).sessionId());
        assertNull(events.get(1).vehicle());
    }

    @ParameterizedTest
    @CsvSource({
        "3000, 1200, 1800, MOTORCYCLE",
        "3001, 1200, 1800, CAR",
        "5000, 2050, 2200, CAR",
        "5001, 2050, 2200, COMMERCIAL",
        "5000, 2051, 2200, COMMERCIAL",
        "5000, 2050, 2201, COMMERCIAL"
    })
    void entryCameraClassifiesMeasurementsAndPublishesItsEvidence(
            int length, int width, int height, VehicleKind expected) {
        List<DeviceEvent> events = new ArrayList<>();
        var entry = new SimulatedEntryTerminal("entry-1", "gate-in", CLOCK, ignored -> {});
        try (var simulation = new DeviceSimulation(events::add)) {
            simulation.register(entry);
            simulation.startAll();
            var measured = entry.simulateVehicleDetected("MEASURED1", "US",
                    new VehicleDimensions(length, width, height));
            assertEquals(new Vehicle("MEASURED1", "US", expected), measured);
            var event = events.getFirst();
            assertEquals(DeviceEventType.ENTRY_DETECTED, event.type());
            assertEquals(measured, event.vehicle());
            assertNull(event.sessionId());
            assertEquals("Entrance detection: %d x %d x %d mm (L/W/H), %s".formatted(length, width, height, expected),
                    event.detail());
        }
    }

    @Test
    void incompleteOrNonpositiveMeasurementsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new VehicleDimensions(0, 1800, 1450));
        assertThrows(IllegalArgumentException.class, () -> new VehicleDimensions(4500, -1, 1450));
        assertThrows(IllegalArgumentException.class, () -> new VehicleDimensions(4500, 1800, 0));
    }

    @Test
    void exitSensorCarriesTheObservedVehicleAndSession() {
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedExitSensor exit = new SimulatedExitSensor("exit-1", "gate-out", CLOCK, ignored -> {});
        exit.subscribe(events::add);
        exit.start();
        UUID sessionId = UUID.randomUUID();
        Vehicle observed = new Vehicle("TEST123", "US");

        exit.simulateExit(sessionId, observed);

        assertEquals(1, events.size());
        DeviceEvent event = events.getFirst();
        assertEquals(DeviceEventType.EXIT_DETECTED, event.type());
        assertEquals(exit.deviceId(), event.deviceId());
        assertEquals(NOW, event.occurredAt());
        assertEquals(sessionId, event.sessionId());
        assertEquals(observed, event.vehicle());
        assertNull(event.spaceId());
    }

    @Test
    void gateAndPrinterSimulateCommandsAndTickets() {
        SimulatedGateDevice gate = new SimulatedGateDevice("gate-1", "north-gate", CLOCK, ignored -> {});
        SimulatedTicketPrinter printer = new SimulatedTicketPrinter("printer-1", "north-gate", CLOCK,
                ignored -> {});
        gate.start();
        printer.start();
        gate.command(GateCommand.OPEN);

        assertTrue(gate.isOpen());
        gate.command(GateCommand.CLOSE);
        assertFalse(gate.isOpen());

        EntryResult result = new EntryResult(UUID.randomUUID(), "B-001", "Zone A", NOW,
                java.time.Duration.ofHours(2));
        printer.printTicket(result);
        assertEquals(result, printer.lastTicket().orElseThrow());
    }

    @Test
    void gateClosesWhenStoppedAndStaysClosedOnRestart() {
        SimulatedGateDevice gate = new SimulatedGateDevice("gate-1", "north-gate", CLOCK, ignored -> {});
        gate.start();
        gate.command(GateCommand.OPEN);
        assertTrue(gate.isOpen());

        gate.stop();
        assertEquals(DeviceView.Status.OFFLINE, gate.operationalStatus());
        assertFalse(gate.isOpen());
        assertThrows(IllegalStateException.class, () -> gate.command(GateCommand.OPEN));

        gate.start();
        assertEquals(DeviceView.Status.ONLINE, gate.operationalStatus());
        assertFalse(gate.isOpen());
        gate.command(GateCommand.OPEN);
        assertTrue(gate.isOpen());
    }

    @Test
    void lifecycleReportsFaultAndOfflineSnapshotsAndIsIdempotent() {
        List<DeviceView> reports = new ArrayList<>();
        SimulatedEntryTerminal terminal = new SimulatedEntryTerminal("entry-2", "gate-in", CLOCK, reports::add);
        List<DeviceEvent> events = new ArrayList<>();
        terminal.subscribe(events::add);

        assertThrows(IllegalStateException.class, () -> terminal.reportFault("Paper feed blocked"));
        terminal.start();
        terminal.start();
        terminal.reportFault("Paper feed blocked");
        terminal.stop();
        terminal.stop();

        assertEquals(3, reports.size());
        assertEquals(DeviceView.Status.ONLINE, reports.get(0).operationalStatus());
        assertEquals(DeviceView.Status.FAULT, reports.get(1).operationalStatus());
        assertEquals("Paper feed blocked", reports.get(1).lastErrorMessage());
        assertEquals(1, events.size());
        assertEquals(DeviceEventType.DEVICE_FAULT, events.get(0).type());
        assertEquals("entry-2", events.get(0).deviceId());
        assertEquals("Paper feed blocked", events.get(0).detail());
        assertEquals(NOW, events.get(0).occurredAt());
        assertEquals(DeviceView.Status.OFFLINE, reports.get(2).operationalStatus());
        assertThrows(IllegalStateException.class, terminal::completeSelfTest);
    }

    @Test
    void listenerFailureDoesNotPreventDeliveryToLaterListeners() {
        List<DeviceEvent> firstListenerEvents = new ArrayList<>();
        List<DeviceEvent> laterListenerEvents = new ArrayList<>();
        SimulatedExitSensor exit = new SimulatedExitSensor("exit-1", "gate-out", CLOCK, ignored -> {});
        exit.subscribe(event -> {
            firstListenerEvents.add(event);
            throw new IllegalStateException("Listener failed");
        });
        exit.subscribe(laterListenerEvents::add);
        exit.start();

        UUID sessionId = UUID.randomUUID();
        exit.simulateExit(sessionId);

        assertEquals(1, laterListenerEvents.size());
        assertEquals(sessionId, laterListenerEvents.getFirst().sessionId());
        assertEquals(firstListenerEvents, laterListenerEvents);
    }

    @Test
    void reporterFailureDoesNotInterruptLifecycleOrFaultEventDelivery() {
        List<DeviceView.Status> attemptedReports = new ArrayList<>();
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedEntryTerminal terminal = new SimulatedEntryTerminal("entry-1", "gate-in", CLOCK, snapshot -> {
            attemptedReports.add(snapshot.operationalStatus());
            throw new IllegalStateException("Status reporter failed");
        });
        terminal.subscribe(events::add);

        terminal.start();
        assertEquals(DeviceView.Status.ONLINE, terminal.operationalStatus());
        terminal.reportFault("Terminal disconnected");
        assertEquals(DeviceView.Status.FAULT, terminal.operationalStatus());
        terminal.completeSelfTest();
        assertEquals(DeviceView.Status.ONLINE, terminal.operationalStatus());
        terminal.stop();
        assertEquals(DeviceView.Status.OFFLINE, terminal.operationalStatus());

        assertEquals(List.of(DeviceView.Status.ONLINE, DeviceView.Status.FAULT,
                DeviceView.Status.ONLINE, DeviceView.Status.OFFLINE), attemptedReports);
        assertEquals(1, events.size());
        assertEquals(DeviceEventType.DEVICE_FAULT, events.getFirst().type());
        assertEquals("Terminal disconnected", events.getFirst().detail());
    }

    @Test
    void managerRollsBackStartedDevicesAndCanRetryAfterStartFailure() {
        SimulatedEntryTerminal first = new SimulatedEntryTerminal("entry-1", "gate-in", CLOCK, ignored -> {});
        SimulatedExitSensor last = new SimulatedExitSensor("exit-1", "gate-out", CLOCK, ignored -> {});
        AtomicBoolean failOnStart = new AtomicBoolean(true);
        RuntimeException startupFailure = new IllegalStateException("Start failed");
        try (DeviceSimulation simulation = new DeviceSimulation(ignored -> {})) {
            simulation.register(first);
            simulation.register(new LifecycleDevice("failing-device", () -> {
                if (failOnStart.getAndSet(false)) throw startupFailure;
            }, () -> {}));
            simulation.register(last);

            assertSame(startupFailure, assertThrows(IllegalStateException.class, simulation::startAll));
            assertEquals(DeviceView.Status.OFFLINE, first.operationalStatus());
            assertEquals(DeviceView.Status.UNKNOWN, last.operationalStatus());

            simulation.startAll();
            assertEquals(DeviceView.Status.ONLINE, first.operationalStatus());
            assertEquals(DeviceView.Status.ONLINE, last.operationalStatus());
        }
    }

    @Test
    void managerContinuesRollbackWhenStoppingAStartedDeviceFails() {
        RuntimeException startupFailure = new IllegalStateException("Start failed");
        RuntimeException rollbackFailure = new IllegalStateException("Stop failed");
        SimulatedExitSensor exit = new SimulatedExitSensor("exit-1", "gate-out", CLOCK, ignored -> {});
        try (DeviceSimulation simulation = new DeviceSimulation(ignored -> {})) {
            simulation.register(new LifecycleDevice("stop-fails", () -> {}, () -> { throw rollbackFailure; }));
            simulation.register(exit);
            simulation.register(new LifecycleDevice("start-fails", () -> { throw startupFailure; }, () -> {}));

            assertSame(startupFailure, assertThrows(IllegalStateException.class, simulation::startAll));
            assertEquals(List.of(rollbackFailure), List.of(startupFailure.getSuppressed()));
            assertEquals(DeviceView.Status.OFFLINE, exit.operationalStatus());
        }
    }

    @Test
    void managerRejectsDuplicateDeviceIdWithoutSubscribingToTheDuplicate() {
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedExitSensor original = new SimulatedExitSensor("exit-1", "gate-out", CLOCK, ignored -> {});
        SimulatedExitSensor duplicate = new SimulatedExitSensor("exit-1", "other-gate", CLOCK, ignored -> {});
        try (DeviceSimulation simulation = new DeviceSimulation(events::add)) {
            simulation.register(original);
            assertThrows(IllegalArgumentException.class, () -> simulation.register(duplicate));

            simulation.startAll();
            UUID originalSessionId = UUID.randomUUID();
            original.simulateExit(originalSessionId);
            assertEquals(DeviceView.Status.UNKNOWN, duplicate.operationalStatus());
            duplicate.start();
            duplicate.simulateExit(UUID.randomUUID());
            duplicate.stop();

            assertEquals(1, events.size());
            assertEquals(originalSessionId, events.getFirst().sessionId());
        }
    }

    @Test
    void managerStartsStopsAndReleasesItsEventSubscription() {
        List<DeviceEvent> events = new ArrayList<>();
        SimulatedEntryTerminal terminal = new SimulatedEntryTerminal("entry-3", "gate-in", CLOCK, ignored -> {});
        DeviceSimulation simulation = new DeviceSimulation(events::add);
        simulation.register(terminal);
        simulation.startAll();
        simulation.startAll();
        terminal.simulateVehicleDetected(new Vehicle("TEST456", "US"));
        simulation.close();
        simulation.close();

        assertEquals(DeviceView.Status.OFFLINE, terminal.operationalStatus());
        assertThrows(IllegalStateException.class, simulation::startAll);
        assertThrows(IllegalStateException.class, () -> simulation.register(terminal));
        terminal.start();
        terminal.simulateVehicleDetected(new Vehicle("TEST789", "US"));
        assertEquals(1, events.size());
    }

    private record LifecycleDevice(String deviceId, Runnable onStart, Runnable onStop) implements ParkingDevice {
        @Override public Subscription subscribe(DeviceEventListener listener) { return () -> {}; }
        @Override public void start() { onStart.run(); }
        @Override public void stop() { onStop.run(); }
    }
}
