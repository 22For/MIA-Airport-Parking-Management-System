/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static mia.parking.gui.GuiTestSupport.*;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;
import javax.swing.JTable;
import mia.parking.core.*;
import mia.parking.core.persistence.JdbcCoreStore;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.DeviceView;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Exercises real Swing commands, Devices and MySQL using disposable prefixed tables. */
@EnabledIfEnvironmentVariable(named = "MIA_TEST_DB_URL", matches = "jdbc:mysql:.+")
class GuiMySqlRecoveryTest {
    @TempDir Path dir;
    private String prefix;
    private JdbcCoreStore store;

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(System.getenv("MIA_TEST_DB_URL"),
                Objects.requireNonNullElse(System.getenv("MIA_TEST_DB_USER"), "root"),
                Objects.requireNonNullElse(System.getenv("MIA_TEST_DB_PASSWORD"), ""));
    }

    @BeforeEach void initialize() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "Swing window tests need a display");
        prefix = "gui_" + UUID.randomUUID().toString().replace("-", "") + "_";
        store = new JdbcCoreStore(GuiMySqlRecoveryTest::connection, prefix);
        store.createSchema();
    }

    @AfterEach void cleanup() throws Exception {
        if (prefix == null) return;
        if (!prefix.matches("gui_[a-f0-9]{32}_")) throw new IllegalStateException("Unexpected test prefix");
        try (var connection = connection(); var statement = connection.createStatement()) {
            for (String table : List.of("operations_log", "subscription_purchases", "member_updates", "member_accounts", "alerts",
                    "visit_memberships", "members", "exits", "payments", "events", "requests", "sessions", "spaces", "deployment"))
                statement.executeUpdate("DROP TABLE IF EXISTS " + prefix + table);
        }
    }

    private DashboardApplication open(TestClock source, Path scenario) throws Exception {
        if (store.load().isEmpty())
            EntryParkingService.initialize(store, AirportLayout.load(AIRPORT), clock(source),
                    PricingConfig.load(PRICE), Duration.ofMinutes(10), Duration.ofMinutes(15));
        // A deployed database must restore its own layout and tariff even when the original JSON is absent.
        return DashboardApplication.open(new DashboardApplication.Files(dir.resolve("absent-airport.json"),
                dir.resolve("absent-pricing.json"), scenario), clock(source), store, dir.resolve("backups"));
    }

    @ParameterizedTest @CsvSource({"standard,H2", "flexible,H3"})
    void noArgumentLaunchRecoversVisitorPricingAndOpensTheDashboard(String scheme, String option) throws Exception {
        var defaults = DashboardApplication.Files.parse(new String[0]);
        var clock = clock(new TestClock());
        EntryParkingService.initialize(store, AirportLayout.load(defaults.airport()), clock,
                PricingConfig.load(Path.of("files/config/pricing-" + scheme + ".json")), Duration.ofMinutes(10), Duration.ofMinutes(15));
        try (var app = DashboardApplication.open(defaults, clock, store, dir.resolve("backups"))) {
            assertEquals(10000, app.core.dashboard().spaces().size());
            assertEquals(option, app.core.pricingCatalog().orElseThrow().defaultOptionId());
            assertEquals(1, app.traffic.plannedVehicles());
            var window = frame(app);
            try { assertTrue(edt(() -> { window.setVisible(true); return window.isShowing(); })); }
            finally { close(window); }
        }
    }

    @Test void paidVisitAndCardReceiptRemainInHistoryAfterClosingAndReopening() throws Exception {
        var source = new TestClock();
        Path scenario = scenario(dir, flow(0, 5, 10, 10), "");
        UUID sessionId;
        String plate;
        UUID paymentId;
        try (var app = open(source, scenario)) {
            var frame = frame(app);
            try {
                start(frame);
                await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var visit = onlyVisit(app);
                sessionId = visit.sessionId(); plate = visit.plateNumber();
                advance(app, source, 5);
                await(() -> app.core.findSession(sessionId).orElseThrow().status() == SessionStatus.PARKED);
                click(frame, "trafficStopButton");
                advance(app, source, 10);
                await(() -> app.core.findSession(sessionId).orElseThrow().status() == SessionStatus.AWAITING_EXIT);
                var history = history(frame);
                selectVisit(history, plate);
                scanPlate(history, plate);
                await(() -> enabled(history, "payButton"));
                click(history, "payButton");
                await(() -> app.core.findSession(sessionId).orElseThrow().amountDue().signum() == 0);
                paymentId = app.core.getPayments(sessionId).getFirst().paymentId();
                advance(app, source, 10);
                await(() -> app.core.findSession(sessionId).orElseThrow().status() == SessionStatus.CLOSED);
            } finally { close(frame); }
        }
        try (var recovered = open(new TestClock(), scenario)) {
            var frame = frame(recovered);
            try {
                var visit = recovered.core.findSession(sessionId).orElseThrow();
                assertEquals(SessionStatus.CLOSED, visit.status());
                assertEquals(0, visit.amountDue().signum());
                assertNotNull(visit.exitTime());
                assertEquals(paymentId, recovered.core.getPayments(sessionId).getFirst().paymentId());
                assertFalse(recovered.clock.instant().isBefore(visit.exitTime()));
                assertEquals(62, recovered.core.dashboard().spaces().size());
                var history = history(frame);
                selectVisit(history, plate);
                assertEquals("CLOSED", rowStatus(history, plate));
                await(() -> edt(() -> ((JTable) field(history, "paymentsTable")).getRowCount() == 1));
                assertEquals(PaymentStatus.PAID, edt(() -> ((JTable) field(history, "paymentsTable")).getValueAt(0, 2)));
                assertTrue(recovered.storageDescription.startsWith("MySQL"));
            } finally { close(frame); }
        }
    }

    @Test void interruptedAdmissionChecksBothSidesOfTheDatabaseCommit() throws Exception {
        Path scenario = scenario(dir, flow(0, 1, 300, 1), "");
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var saved = json.createObjectNode();
        saved.set("scenario", json.readTree(scenario.toFile()));
        saved.put("plate", "RUN-1-FLOW-1-1");
        saved.put("flow", 0);
        Path directory;
        try (var app = open(new TestClock(), scenario)) {
            app.traffic.start();
            await(() -> !app.core.dashboard().activeSessions().isEmpty());
        }
        try (var paths = java.nio.file.Files.list(dir.resolve("backups/journeys"))) {
            directory = paths.findFirst().orElseThrow();
        }
        var file = directory.resolve("pending-arrivals.json").toFile();
        json.writeValue(file, saved);
        try (var app = open(new TestClock(), scenario)) {
            assertFalse(app.traffic.hasPendingScenario());
        }
        saved.put("plate", "RUN-2-FLOW-1-1");
        json.writeValue(file, saved);
        try (var app = open(new TestClock(), scenario)) {
            assertTrue(app.traffic.hasPendingScenario());
            app.traffic.configure(app.traffic.pendingScenario());
            assertEquals(1, app.traffic.plannedVehicles());
        }
    }

    @Test void pendingArrivalsCanRunAfterRestartWithoutReusingTheParkedPlate() throws Exception {
        Path scenario = scenario(dir, flow(0, 1, 300, 1) + "," + flow(0, 1, 300, 1), "");
        var source = new TestClock();
        try (var app = open(source, scenario)) {
            app.traffic.start();
            await(() -> app.traffic.admissionQueue().waitingVehicles() == 1);
            advance(app, source, 1);
            await(() -> onlyVisit(app).status() == SessionStatus.PARKED);
        }
        try (var app = open(new TestClock(), scenario)) {
            assertTrue(app.traffic.hasPendingScenario());
            app.traffic.configure(app.traffic.pendingScenario());
            assertEquals(1, app.traffic.plannedVehicles());
            app.traffic.start();
            await(() -> app.core.dashboard().activeSessions().size() == 2);
            assertEquals(2, app.core.dashboard().activeSessions().stream().map(s -> s.plateNumber()).distinct().count());
            assertFalse(app.traffic.hasPendingScenario());
        }
    }

    @Test void closingWhileParkedPreservesOccupancyAndResumesAtLastObservedTime() throws Exception {
        var source = new TestClock();
        Path scenario = scenario(dir, flow(0, 20, 600, 10), "");
        UUID sessionId;
        String plate;
        String spaceId;
        Instant parkedAt;
        try (var app = open(source, scenario)) {
            var frame = frame(app);
            try {
                start(frame);
                await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var visit = onlyVisit(app);
                sessionId = visit.sessionId(); plate = visit.plateNumber(); spaceId = visit.spaceId();
                advance(app, source, 20);
                await(() -> app.core.findSession(sessionId).orElseThrow().status() == SessionStatus.PARKED);
                parkedAt = app.core.findSession(sessionId).orElseThrow().parkingStartTime();
            } finally { close(frame); }
            assertTrue(app.core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
        }
        try (var recovered = open(new TestClock(), scenario)) {
            var frame = frame(recovered);
            try {
                var visit = recovered.core.findSession(sessionId).orElseThrow();
                assertEquals(SessionStatus.PARKED, visit.status());
                assertEquals(parkedAt, visit.parkingStartTime());
                assertTrue(recovered.traffic.journeySteps(sessionId).stream()
                        .anyMatch(step -> step.message().startsWith("Dimensions")));
                assertFalse(recovered.traffic.hasExitPlateMatch(recovered.traffic.exitGateId(), sessionId));
                assertFalse(recovered.clock.instant().isBefore(parkedAt));
                assertNull(visit.leaveSpaceTime());
                assertEquals(OccupancyStatus.OCCUPIED, recovered.core.dashboard().spaces().stream()
                        .filter(bay -> bay.spaceId().equals(spaceId)).findFirst().orElseThrow().occupancy());
                var history = history(frame);
                selectVisit(history, plate);
                assertEquals("PARKED", rowStatus(history, plate));
                assertTrue(recovered.core.getPayments(sessionId).isEmpty());
            } finally { close(frame); }
        }
    }
}
