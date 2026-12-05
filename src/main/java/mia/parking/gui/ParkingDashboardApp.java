/* Team member 1 (Core): [NAME]
 * Team member 2 (Devices): [NAME]
 * Team member 3 (GUI): [NAME]
 */
package mia.parking.gui;

import javax.swing.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.PersistentCoreRuntime;
import mia.parking.core.SimulationClock;
import mia.parking.core.persistence.JdbcCoreStore;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.simulation.TrafficSimulationRuntime;

/** Launches the Swing dashboard against Core and the shared background traffic runtime. */
public final class ParkingDashboardApp {
    private static final Path AIRPORT_CONFIG = Path.of("files/config/airport-operations.json");
    private static final Path PRICING_CONFIG = Path.of("files/config/pricing-operations.json");
    private static final Path TRAFFIC_SCENARIO = Path.of("files/config/traffic-scenario.json");

    private record ApplicationCore(EntryParkingService core, PersistentCoreRuntime persistentRuntime) {}

    private ParkingDashboardApp() {}

    public static void main(String[] args) {
        final SimulationClock clock = new SimulationClock(Clock.systemUTC(), Instant.now(), 60);
        final ApplicationCore application;
        final TrafficSimulationRuntime traffic;
        try {
            application = createCore(clock);
            traffic = new TrafficSimulationRuntime(application.core(), clock, TRAFFIC_SCENARIO,
                    application.persistentRuntime() == null
                            ? Optional::empty : application.persistentRuntime()::monitorFailure,
                    System.out::println);
        } catch (Exception ex) {
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null,
                    "The parking dashboard could not start.\n\n" + ex.getMessage(),
                    "MIA Airport Parking", JOptionPane.ERROR_MESSAGE));
            return;
        }

        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) { }
            DashboardFrame frame = new DashboardFrame(application.core(), clock, traffic,
                    application.persistentRuntime());
            frame.setExtendedState(JFrame.MAXIMIZED_BOTH);
            frame.setVisible(true);
        });
    }

    private static ApplicationCore createCore(SimulationClock clock) throws Exception {
        String databaseUrl = System.getenv("MIA_DB_URL");
        if (databaseUrl != null && !databaseUrl.isBlank()) {
            // Persistent launch mode restores an existing deployment; it never initializes or resets one.
            JdbcCoreStore store = JdbcCoreStore.fromEnvironment();
            store.createSchema();
            EntryParkingService core = EntryParkingService.recover(store, clock);
            PersistentCoreRuntime persistent = new PersistentCoreRuntime(core, store, clock,
                    Path.of("backups"), Duration.ofMinutes(5));
            return new ApplicationCore(core, persistent);
        }

        // A configuration-backed Core keeps the app runnable without a local MySQL setup.
        AirportLayout airport = loadGuiDemoAirport();
        PricingConfig pricing = PricingConfig.load(PRICING_CONFIG);
        EntryParkingService core = new EntryParkingService(airport, clock, pricing,
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        return new ApplicationCore(core, null);
    }

    /** The GUI preview exposes one representative 50-space group at a time. */
    private static AirportLayout loadGuiDemoAirport() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode root = mapper.readTree(Files.readString(AIRPORT_CONFIG));
        for (JsonNode zone : root.path("zones")) {
            for (JsonNode group : zone.path("groups")) {
                if (group instanceof ObjectNode object) object.put("numberOfSpaces", 50);
            }
        }
        return AirportLayout.fromJson(mapper.writeValueAsString(root));
    }
}
