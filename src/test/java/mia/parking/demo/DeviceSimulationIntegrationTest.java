/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;
import mia.parking.simulation.*;

class DeviceSimulationIntegrationTest {
    private static final Path AIRPORT = Path.of("src/test/resources/six-bay-airport.json");
    private static final Path STANDARD = Path.of("files/config/pricing-standard.json");
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    private EntryParkingService core() throws Exception {
        return new EntryParkingService(AirportLayout.load(AIRPORT), CLOCK, PricingConfig.load(STANDARD),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }

    @ParameterizedTest @CsvSource({"standard,15.00", "flexible,12.00"})
    void actualDevicesDriveTheDemoAndStopCleanly(String scheme, String charge) throws Exception {
        List<String> output = new ArrayList<>();
        var core = DeviceSimulationDemo.run(AIRPORT, Path.of("files/config/pricing-" + scheme + ".json"), output::add);
        assertEquals(9, core.getDevices().size());
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
        assertEquals(List.of("WEST"), core.getDevices().stream()
                .filter(d -> d.deviceType() == DeviceView.DeviceType.EXIT_SENSOR)
                .map(DeviceView::locationId).toList());
        assertTrue(core.dashboard().spaces().stream().allMatch(s -> s.occupancy() == OccupancyStatus.FREE));
        assertEquals(1, core.dashboard().activeSessions().size());
        var session = core.dashboard().activeSessions().get(0);
        assertEquals(SessionStatus.AWAITING_EXIT, session.status());
        assertEquals(new BigDecimal(charge), session.amountDue());
        assertEquals(Duration.ofHours(3).plusMinutes(1), Duration.between(session.parkingStartTime(), session.leaveSpaceTime()));
        assertEquals(Duration.ofMinutes(5), Duration.between(session.entryTime(), session.parkingStartTime()));
        assertNull(session.exitTime());
        assertTrue(output.stream().anyMatch(line -> line.contains("Events accepted by Core: 2; deferred (not handled): 0")));
        assertTrue(output.getLast().startsWith("PASS:"));
    }

    @Test void devicesUseConfiguredLocationsWithAnEditedLayout(@TempDir Path temp) throws Exception {
        String changed = Files.readString(AIRPORT).replace("A-G01", "CUSTOM-GROUP")
                .replaceFirst("\"numberOfSpaces\": 3", "\"numberOfSpaces\": 4")
                .replace("WEST", "CUSTOM-IN").replace("EAST", "CUSTOM-OUT");
        Path airport = Files.writeString(temp.resolve("airport.json"), changed);
        var core = DeviceSimulationDemo.run(airport, STANDARD, Optional.of("CUSTOM-OUT"), ignored -> {});
        assertEquals(10, core.getDevices().size());
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
        Set<String> ids = new HashSet<>();
        core.dashboard().spaces().forEach(bay -> ids.add(bay.spaceId()));
        var sensors = core.getDevices().stream().filter(d -> d.deviceType() == DeviceView.DeviceType.SPACE_SENSOR).toList();
        assertEquals(ids, new HashSet<>(sensors.stream().map(DeviceView::locationId).toList()));
        for (DeviceView device : sensors) {
            assertEquals("sensor-" + device.locationId(), device.deviceId());
        }
        assertTrue(ids.contains("CUSTOM-GROUP-004"));

        var gates = core.getDevices().stream().filter(d -> d.deviceType() == DeviceView.DeviceType.GATE).toList();
        assertEquals(List.of("CUSTOM-IN", "CUSTOM-OUT"), gates.stream().map(DeviceView::locationId).toList());
        for (DeviceView gate : gates) {
            assertEquals("gate-" + gate.locationId(), gate.deviceId());
        }

        var exitSensors = core.getDevices().stream().filter(d -> d.deviceType() == DeviceView.DeviceType.EXIT_SENSOR).toList();
        assertEquals(1, exitSensors.size());
        assertEquals("exit-CUSTOM-OUT", exitSensors.getFirst().deviceId());
        assertEquals("CUSTOM-OUT", exitSensors.getFirst().locationId());
    }

    @Test void demoRejectsAnUnknownExitGate() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> DeviceSimulationDemo.run(AIRPORT, STANDARD, Optional.of("UNKNOWN"), ignored -> {}));
        assertTrue(error.getMessage().contains("Unknown exit gate ID: UNKNOWN"));
    }

    @Test void entryDetectionAndFaultEventsBothReachCore() throws Exception {
        var core = core();
        var router = new CoreEventRouter(core);
        var entry = new SimulatedEntryTerminal("entry-WEST", "WEST", CLOCK, core);
        var exit = new SimulatedExitSensor("exit-EAST", "EAST", CLOCK, core);
        try (var simulation = new DeviceSimulation(router)) {
            simulation.register(entry);
            simulation.register(exit);
            simulation.startAll();
            entry.simulateVehicleDetected(new Vehicle("DEFERRED", "US"));
            entry.reportFault("Simulated camera fault");
            var status = core.getDevices().stream().filter(d -> d.deviceId().equals(entry.deviceId())).findFirst().orElseThrow();
            assertEquals(DeviceView.Status.FAULT, status.operationalStatus());
            assertEquals("Simulated camera fault", status.lastErrorMessage());
            // The FAULT status and following fault event describe one durable Core incident.
            router.verifyNoRejections();
            assertEquals(2, router.acceptedCount());
            assertEquals(1, core.getAlerts().size());
            assertEquals(List.of(),
                    router.deferredEvents().stream().map(DeviceEvent::type).toList());
            assertThrows(UnsupportedOperationException.class, () -> router.deferredEvents().clear());
            assertTrue(core.dashboard().activeSessions().isEmpty());
        }
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
    }

    @Test void simulationShutdownAndReconnectKeepGateClosedAndUpdateCore() throws Exception {
        var core = core();
        var router = new CoreEventRouter(core);
        var gate = new SimulatedGateDevice("gate-WEST", core.getGateIds().getFirst(), CLOCK, core);
        try (var simulation = new DeviceSimulation(router)) {
            simulation.register(gate);
            simulation.startAll();
            gate.command(GateCommand.OPEN);
            assertTrue(gate.isOpen());
            assertEquals(DeviceView.Status.ONLINE, core.getDevices().getFirst().operationalStatus());
        }
        assertFalse(gate.isOpen());
        assertEquals(DeviceView.Status.OFFLINE, core.getDevices().getFirst().operationalStatus());
        assertThrows(IllegalStateException.class, () -> gate.command(GateCommand.OPEN));

        try (var restarted = new DeviceSimulation(router)) {
            restarted.register(gate);
            restarted.startAll();
            assertFalse(gate.isOpen());
            assertEquals(DeviceView.Status.ONLINE, core.getDevices().getFirst().operationalStatus());
            gate.command(GateCommand.OPEN);
            assertTrue(gate.isOpen());
        }
        assertFalse(gate.isOpen());
        assertEquals(DeviceView.Status.OFFLINE, core.getDevices().getFirst().operationalStatus());
    }

    @Test void aCoreRejectionCannotLookLikeSuccessfulDeviceDelivery() throws Exception {
        var core = core();
        var router = new CoreEventRouter(core);
        EntryResult entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("WRONG-BAY", "US"),
                "T1", core.halls().getFirst(), "Air", null, null, false, false));
        String wrongBay = core.dashboard().spaces().stream().map(SpaceView::spaceId)
                .filter(id -> !id.equals(entry.spaceId())).findFirst().orElseThrow();
        var sensor = new SimulatedSpaceSensor("sensor-" + wrongBay, wrongBay, CLOCK, core);
        try (var simulation = new DeviceSimulation(router)) {
            simulation.register(sensor);
            simulation.startAll();
            // B isolates callback errors. Our demo adapter must explicitly surface the Core rejection.
            assertDoesNotThrow(() -> sensor.simulatePresence(entry.sessionId(), false));
            var rejection = assertThrows(IllegalStateException.class, router::verifyNoRejections);
            assertEquals(ErrorCode.INVALID_STATE, ((ParkingException) rejection.getCause()).code());
            assertEquals(0, router.acceptedCount());
            assertEquals(SessionStatus.ASSIGNED, core.findSession(entry.sessionId()).orElseThrow().status());
            assertTrue(core.dashboard().spaces().stream().anyMatch(b -> b.spaceId().equals(entry.spaceId())
                    && b.occupancy() == OccupancyStatus.RESERVED));
        }
        assertEquals(DeviceView.Status.OFFLINE, core.getDevices().getFirst().operationalStatus());
    }

    @Test void entryTerminalReportsDetectionAndCrossingSeparatelyAndReplayLeavesTheNextGateOpeningAlone()
            throws Exception {
        try (var entrance = new EntranceFixture()) {
            var vehicle = new Vehicle("FIRST", "US");
            entrance.terminal.simulateVehicleDetected(vehicle);
            assertTrue(entrance.core.dashboard().activeSessions().isEmpty());
            assertFalse(entrance.gate.isOpen());
            var detected = entrance.events.getFirst();
            assertEquals(DeviceEventType.ENTRY_DETECTED, detected.type());
            assertEquals(vehicle, detected.vehicle());
            assertNull(detected.sessionId());
            assertNull(detected.spaceId());

            var entry = entrance.enter(vehicle);
            entrance.core.requestEntrance(entry.sessionId(), entrance.gateId);
            assertTrue(entrance.gate.isOpen());
            assertEquals(0, entrance.crossings().size());
            assertEquals(entry.arrivalDeadline(),
                    entrance.core.findSession(entry.sessionId()).orElseThrow().arrivalDeadline());

            var travel = Duration.ofSeconds(15);
            entrance.clock.advance(travel);
            entrance.terminal.simulateEntrancePassage(entry.sessionId(), vehicle);
            entrance.router.verifyNoRejections();
            var crossing = entrance.events.getLast();
            assertNotEquals(detected.eventId(), crossing.eventId());
            assertEquals(entrance.terminal.deviceId(), crossing.deviceId());
            assertEquals(DeviceEventType.ENTRY_PASSED, crossing.type());
            assertEquals(entrance.clock.instant(), crossing.occurredAt());
            assertEquals(entry.sessionId(), crossing.sessionId());
            assertEquals(vehicle, crossing.vehicle());
            assertNull(crossing.spaceId());
            assertEquals(entry.arrivalDeadline().plus(travel),
                    entrance.core.findSession(entry.sessionId()).orElseThrow().arrivalDeadline());
            assertEquals(1, entrance.crossings().size());
            assertTrue(entrance.crossings().getFirst().authorized());
            assertFalse(entrance.gate.isOpen());

            var next = entrance.enter(new Vehicle("NEXT", "US"));
            entrance.core.requestEntrance(next.sessionId(), entrance.gateId);
            entrance.router.onEvent(crossing);
            entrance.router.verifyNoRejections();
            assertEquals(1, entrance.crossings().size());
            assertTrue(entrance.gate.isOpen());
        }
    }

    @Test void entranceGateRestartAndFaultRequireFreshAuthorization() throws Exception {
        try (var entrance = new EntranceFixture()) {
            var firstVehicle = new Vehicle("FIRST", "US");
            var first = entrance.enter(firstVehicle);
            var second = entrance.enter(new Vehicle("SECOND", "US"));
            entrance.core.requestEntrance(first.sessionId(), entrance.gateId);
            assertTrue(entrance.gate.isOpen());

            entrance.simulation.stopAll();
            assertFalse(entrance.gate.isOpen());
            assertEquals(ErrorCode.DEVICE_FAILURE, assertThrows(ParkingException.class,
                    () -> entrance.core.requestEntrance(second.sessionId(), entrance.gateId)).code());
            entrance.simulation.startAll();
            assertFalse(entrance.gate.isOpen());
            entrance.core.requestEntrance(second.sessionId(), entrance.gateId);
            assertTrue(entrance.gate.isOpen());

            entrance.gate.reportFault("Simulated entrance gate failure");
            assertEquals(ErrorCode.DEVICE_FAILURE, assertThrows(ParkingException.class,
                    () -> entrance.core.requestEntrance(first.sessionId(), entrance.gateId)).code());
            entrance.gate.completeSelfTest();
            entrance.core.requestEntrance(first.sessionId(), entrance.gateId);
            entrance.terminal.simulateEntrancePassage(first.sessionId(), firstVehicle);
            entrance.router.verifyNoRejections();
            assertFalse(entrance.gate.isOpen());
            assertEquals(first.sessionId(), entrance.crossings().getFirst().sessionId());
            assertTrue(entrance.crossings().getFirst().authorized());
        }
    }

    @Test void entranceRejectsMismatchedIdentityAndAuditsAnUnidentifiedCrossing() throws Exception {
        try (var entrance = new EntranceFixture()) {
            var expected = new Vehicle("EXPECTED", "US");
            var other = new Vehicle("OTHER", "US");
            var entry = entrance.enter(expected);
            entrance.core.requestEntrance(entry.sessionId(), entrance.gateId);

            entrance.terminal.simulateEntrancePassage(entry.sessionId(), other);
            assertInvalidObservedVehicle(entrance.router);
            assertTrue(entrance.gate.isOpen());
            assertTrue(entrance.crossings().isEmpty());
            assertTrue(entrance.core.getIncidents().isEmpty());

            entrance.terminal.simulateEntrancePassage(null, other);
            assertFalse(entrance.gate.isOpen());
            assertFalse(entrance.crossings().getFirst().authorized());
            assertEquals(CoreRecord.IncidentType.UNAUTHORIZED_ENTRY,
                    entrance.core.getIncidents().getFirst().incident().type());
            entrance.core.requestEntrance(entry.sessionId(), entrance.gateId);
            entrance.terminal.simulateEntrancePassage(entry.sessionId(), expected);
            assertEquals(2, entrance.crossings().size());
            assertTrue(entrance.crossings().getLast().authorized());
            assertFalse(entrance.gate.isOpen());
        }
    }

    @Test void cameraAndBaySensorReportWrongBayOccupancyWithoutReplacingEitherReservation() throws Exception {
        var core = core();
        var router = new CoreEventRouter(core);
        var vehicle = new Vehicle("VISITOR", "US");
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), vehicle,
                null, core.halls().getFirst(), null, null, null, false, false));
        var owner = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("OWNER", "US"),
                null, core.halls().getFirst(), null, null, null, false, false));
        String wrongBay = owner.spaceId();
        var camera = new SimulatedCamera("camera-" + wrongBay, wrongBay, CLOCK, core);
        var sensor = new SimulatedSpaceSensor("sensor-" + wrongBay, wrongBay, CLOCK, core);
        try (var simulation = new DeviceSimulation(router)) {
            simulation.register(camera);
            simulation.register(sensor);
            simulation.startAll();
            var reading = camera.capturePlate(vehicle.plateNumber(), vehicle.countryCode(), vehicle.kind());
            sensor.simulatePresence(entry.sessionId(), true, reading);
            router.verifyNoRejections();

            var incident = core.getIncidents().stream()
                    .filter(i -> i.incident().type() == CoreRecord.IncidentType.WRONG_BAY).findFirst().orElseThrow();
            assertEquals(reading, incident.incident().vehicle());
            assertEquals(wrongBay, incident.incident().spaceId());
            assertEquals(OccupancyStatus.OCCUPIED, occupancy(core, wrongBay));
            assertEquals(OccupancyStatus.RESERVED, occupancy(core, entry.spaceId()));
            assertEquals(SessionStatus.ASSIGNED, core.findSession(entry.sessionId()).orElseThrow().status());
            assertEquals(SessionStatus.ASSIGNED, core.findSession(owner.sessionId()).orElseThrow().status());

            sensor.simulatePresence(entry.sessionId(), false, reading);
            router.verifyNoRejections();
            assertEquals(OccupancyStatus.RESERVED, occupancy(core, wrongBay));
            assertTrue(core.getIncidents().stream()
                    .anyMatch(i -> i.incident().id().equals(incident.incident().id()) && i.cleared()));
            sensor.simulatePresence(owner.sessionId(), true, reading);
            assertInvalidObservedVehicle(router);
            assertEquals(OccupancyStatus.RESERVED, occupancy(core, wrongBay));
        }
    }

    private static void assertInvalidObservedVehicle(CoreEventRouter router) {
        var rejection = assertThrows(IllegalStateException.class, router::verifyNoRejections);
        assertEquals(ErrorCode.INVALID_REQUEST, ((ParkingException) rejection.getCause()).code());
    }

    private static OccupancyStatus occupancy(EntryParkingService core, String spaceId) {
        return core.dashboard().spaces().stream().filter(s -> s.spaceId().equals(spaceId))
                .findFirst().orElseThrow().occupancy();
    }

    private static final class EntranceFixture implements AutoCloseable {
        final OperationsDemoClock clock = new OperationsDemoClock();
        final EntryParkingService core = new EntryParkingService(AirportLayout.load(AIRPORT), clock,
                PricingConfig.load(STANDARD), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        final String gateId = core.getGateIds().getFirst();
        final SimulatedGateDevice gate = new SimulatedGateDevice("gate-in", gateId, clock, core);
        final SimulatedEntryTerminal terminal = new SimulatedEntryTerminal("terminal-in", gateId, clock, core);
        final CoreEventRouter router = new CoreEventRouter(core);
        final List<DeviceEvent> events = new ArrayList<>();
        final DeviceSimulation simulation = new DeviceSimulation(event -> {
            events.add(event);
            router.onEvent(event);
        });

        EntranceFixture() throws Exception {
            core.bindEntranceGate(gateId, gate, terminal.deviceId());
            simulation.register(gate);
            simulation.register(terminal);
            simulation.startAll();
        }

        EntryResult enter(Vehicle vehicle) {
            return core.enter(new EntryRequest(UUID.randomUUID(), vehicle, null, core.halls().getFirst(),
                    null, null, null, false, false, null, gateId));
        }

        List<CoreRecord.Traffic> crossings() {
            return core.getOperationalRecords().stream().filter(CoreRecord.Traffic.class::isInstance)
                    .map(CoreRecord.Traffic.class::cast).filter(CoreRecord.Traffic::passed).toList();
        }

        @Override public void close() {
            simulation.close();
        }
    }
}
