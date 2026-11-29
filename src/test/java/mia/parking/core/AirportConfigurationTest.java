/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.*;
import static org.junit.jupiter.api.Assertions.*;

class AirportConfigurationTest {
    private static final Path MULTI = Path.of("files/config/airport-multi-zone.json");

    @Test void configurationRoundTripPreservesIdsEmptyZonesAndGateOrder() throws Exception {
        var layout = AirportLayout.load(MULTI);
        var restored = AirportLayout.fromJson(layout.toJson());
        assertEquals(layout.bays(), restored.bays());
        assertEquals(layout.zones(), restored.zones());
        assertEquals(layout.gates(), restored.gates());
        assertEquals(1000, restored.bays().size());
        assertEquals(4, restored.zones().size());
        assertEquals(3, restored.halls().size());
        assertThrows(UnsupportedOperationException.class, () -> restored.gates().clear());
    }

    @Test void oneThousandConfiguredBaysCreateOneThousandBoundDevicesAndExposeTheEmptyZone() throws Exception {
        var clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        var core = new EntryParkingService(AirportLayout.load(MULTI), clock,
                PricingConfig.load(Path.of("files/config/pricing-standard.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        assertEquals(List.of("NORTH_IN", "SOUTH_IN", "NORTH_OUT", "SERVICE"), core.getGateIds());
        assertTrue(core.getZones().stream().anyMatch(z -> z.zoneId().equals("FUTURE_EXTENSION")));
        assertTrue(core.getParkingSpaces("FUTURE_EXTENSION").isEmpty());
        Map<String, SimulatedSpaceSensor> devices = new HashMap<>();
        try (var simulation = new DeviceSimulation(core::onDeviceEvent)) {
            for (var bay : core.dashboard().spaces()) {
                var sensor = new SimulatedSpaceSensor("sensor-" + bay.spaceId(), bay.spaceId(), clock, core);
                devices.put(bay.spaceId(), sensor); simulation.register(sensor);
            }
            simulation.startAll();
            assertEquals(1000, core.getDevices().size());
            assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.ONLINE));
            var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("SCALE", "US"),
                    "T1", new Hall("SOUTH_TERMINAL"), "Air", null, null, true, true));
            assertEquals("S-CHARGE-001", entry.spaceId());
            devices.get(entry.spaceId()).simulatePresence(entry.sessionId(), true);
            assertEquals(SessionStatus.PARKED, core.findSession(entry.sessionId()).orElseThrow().status());
            devices.get(entry.spaceId()).simulatePresence(entry.sessionId(), false);
            assertEquals(SessionStatus.AWAITING_EXIT, core.findSession(entry.sessionId()).orElseThrow().status());
        }
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
    }
}
