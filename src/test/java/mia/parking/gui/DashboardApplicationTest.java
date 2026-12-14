/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static org.junit.jupiter.api.Assertions.*;
import static mia.parking.gui.GuiTestSupport.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.time.*;
import java.util.UUID;
import mia.parking.core.SimulationClock;
import mia.parking.domain.Vehicle;
import mia.parking.dto.EntryRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DashboardApplicationTest {
    @TempDir Path dir;

    @ParameterizedTest @ValueSource(ints = {3, 4, 500})
    void launcherHonorsCustomJsonCountsWithoutRewritingTheFile(int perGroup) throws Exception {
        var json = new ObjectMapper().readTree(Files.readString(Path.of("src/test/resources/six-bay-airport.json")));
        for (var zone : json.path("zones")) for (var group : zone.path("groups"))
            ((ObjectNode) group).put("numberOfSpaces", perGroup);
        Path airport = Files.writeString(dir.resolve("airport.json"), json.toPrettyString());
        String original = Files.readString(airport);
        Path traffic = Files.writeString(dir.resolve("traffic.json"), """
                {"speed":0,"entranceGateId":"WEST","exitGateId":"EAST","flows":[
                 {"count":1,"hallId":"H1","vehicleKind":"CAR","parkingSeconds":10}]}
                """);
        var files = new DashboardApplication.Files(airport, Path.of("files/config/pricing-standard.json"), traffic);
        try (var app = DashboardApplication.open(files, clock(new TestClock()), null, dir.resolve("backups"))) {
            assertEquals(perGroup * 2, app.core.dashboard().spaces().size());
            assertEquals(original, Files.readString(airport));
        }
    }

    @Test void defaultGeographicConfigurationProducesTenThousandBays() throws Exception {
        Instant now = Instant.parse("2031-05-06T08:00:00Z");
        try (var app = DashboardApplication.open(DashboardApplication.Files.parse(new String[0]),
                new SimulationClock(Clock.fixed(now, ZoneOffset.UTC), now, 1), null, dir.resolve("backups"))) {
            assertEquals(24, app.traffic.plannedVehicles());
            assertEquals(10_000, app.core.dashboard().spaces().size());
            assertEquals(39, app.core.dashboard().spaces().stream().map(s -> s.groupId()).distinct().count());
            assertEquals(java.util.List.of("A", "B", "C"), app.core.getZones().stream().map(z -> z.zoneId()).toList());
            var flight = app.core.getFlights().getFirst();
            assertEquals(now.plus(Duration.ofHours(1)), flight.scheduledAt());
            var entry = app.core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("DEMO-AIRLINE", "US"),
                    null, null, flight.airline(), null, null, false, false));
            assertNotNull(entry.spaceId());
        }
    }

    @Test void memoryLauncherAlsoRunsTimeoutMonitoring() throws Exception {
        var source = new TestClock();
        Path scenario = scenario(dir, flow(0, 600, 10, 10), "");
        try (var app = DashboardApplication.open(new DashboardApplication.Files(AIRPORT, PRICE, scenario),
                clock(source), null, dir.resolve("backups"))) {
            app.traffic.start();
            await(() -> !app.core.dashboard().activeSessions().isEmpty());
            var id = onlyVisit(app).sessionId();
            source.advance(400);
            await(() -> app.core.findSession(id).orElseThrow().status() == mia.parking.domain.SessionStatus.CANCELLED);
            assertTrue(app.core.getAlerts().stream().anyMatch(a -> a.type() == mia.parking.dto.AlertView.Type.ARRIVAL_TIMEOUT));
        }
    }
}
