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

    @Test void mixedDeviceEventsAreDeferredAndFaultStatusStillReachesCore() throws Exception {
        var core = core();
        var router = new CoreEventRouter(core);
        var entry = new SimulatedEntryTerminal("entry-WEST", "WEST", CLOCK, core);
        var exit = new SimulatedExitSensor("exit-EAST", "EAST", CLOCK, core);
        try (var simulation = new DeviceSimulation(router)) {
            simulation.register(entry);
            simulation.register(exit);
            simulation.startAll();
            entry.simulateVehicleDetected(new Vehicle("DEFERRED", "US"));
            exit.simulateExit(UUID.randomUUID());
            entry.reportFault("Simulated camera fault");
            var status = core.getDevices().stream().filter(d -> d.deviceId().equals(entry.deviceId())).findFirst().orElseThrow();
            assertEquals(DeviceView.Status.FAULT, status.operationalStatus());
            assertEquals("Simulated camera fault", status.lastErrorMessage());
            // B publishes the fault event itself; the router retains it without claiming Core handled it.
            router.verifyNoRejections();
            assertEquals(0, router.acceptedCount());
            assertEquals(List.of(DeviceEventType.ENTRY_DETECTED, DeviceEventType.EXIT_DETECTED, DeviceEventType.DEVICE_FAULT),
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
            assertDoesNotThrow(() -> sensor.simulatePresence(entry.sessionId(), true));
            var rejection = assertThrows(IllegalStateException.class, router::verifyNoRejections);
            assertEquals(ErrorCode.INVALID_STATE, ((ParkingException) rejection.getCause()).code());
            assertEquals(0, router.acceptedCount());
            assertEquals(SessionStatus.ASSIGNED, core.findSession(entry.sessionId()).orElseThrow().status());
            assertTrue(core.dashboard().spaces().stream().anyMatch(b -> b.spaceId().equals(entry.spaceId())
                    && b.occupancy() == OccupancyStatus.RESERVED));
        }
        assertEquals(DeviceView.Status.OFFLINE, core.getDevices().getFirst().operationalStatus());
    }
}
