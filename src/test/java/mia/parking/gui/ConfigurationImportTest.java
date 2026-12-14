/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.nio.file.*;
import java.util.List;
import mia.parking.domain.Hall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationImportTest {
    private static final Path CONFIG = Path.of("files/config");

    @Test void importedAirportAndPricesOpenInIndependentMemory() throws Exception {
        var airport = CONFIG.resolve("airport-10000.json");
        var pricing = CONFIG.resolve("pricing-operations.json");
        try (var app = DeploymentImport.open(airport, pricing, CONFIG.resolve("traffic-single.json"))) {
            assertEquals(10000, app.core.dashboard().spaces().size());
            assertTrue(app.core.dashboard().activeSessions().isEmpty());
            assertEquals(1, app.traffic.plannedVehicles());
            assertTrue(app.storageDescription.contains("In memory"));
            var imported = FlightTimetablePanel.readFlights(CONFIG.resolve("flights-example.json"), app.core.halls());
            assertEquals(6, imported.size());
            assertEquals("MIA701", imported.getFirst().flightNumber());
            assertFalse(app.core.getFlights().equals(imported));
        }
        assertThrows(Exception.class, () -> DeploymentImport.open(airport, airport, CONFIG.resolve("traffic-single.json")));
    }

    @Test void badTimetableCannotPartiallyReplaceDraft(@TempDir Path dir) throws Exception {
        var file = dir.resolve("flights.json");
        String flight = """
            {"flightNumber":"M1","airline":"MIA","hall":{"id":"H1"},
             "scheduledAt":"2027-01-31T12:00:00Z","departure":true}
            """;
        for (String json : List.of("[]", "[" + flight + "," + flight + "]",
                "[" + flight.replace("H1","H9") + "]", "[" + flight.replace("2027-01-31","invalid") + "]",
                "[" + flight.replace(",\"departure\":true","") + "]")) {
            Files.writeString(file,json);
            assertThrows(Exception.class, () -> FlightTimetablePanel.readFlights(file, List.of(new Hall("H1"))));
        }
    }
}
