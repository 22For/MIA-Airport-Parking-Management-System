/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static mia.parking.gui.GuiTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;
import mia.parking.core.*;
import mia.parking.core.persistence.JdbcCoreStore;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Device-confirmed no-show exit before and after MySQL recovery, using disposable tables. */
@EnabledIfEnvironmentVariable(named = "MIA_TEST_DB_URL", matches = "jdbc:mysql:.+")
class GuiCancelledExitRecoveryTest {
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
        store = new JdbcCoreStore(GuiCancelledExitRecoveryTest::connection, prefix);
        store.createSchema();
        EntryParkingService.initialize(store, AirportLayout.load(AIRPORT), clock(new TestClock()),
                PricingConfig.load(PRICE), Duration.ofMinutes(10), Duration.ofMinutes(15));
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
        return DashboardApplication.open(new DashboardApplication.Files(dir.resolve("absent-airport.json"),
                dir.resolve("absent-pricing.json"), scenario), clock(source), store, dir.resolve("backups"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void admittedNoShowCanExitThroughHistoryWithoutInventedParkingOrPayment(boolean restartBeforeExit) throws Exception {
        var source = new TestClock();
        Path scenario = scenario(dir, flow(0, 3600, 10, 10), "");
        UUID id;
        String plate;
        Instant enteredAt;
        try (var app = open(source, scenario)) {
            var frame = frame(app);
            try {
                start(frame);
                await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var visit = onlyVisit(app);
                id = visit.sessionId(); plate = visit.plateNumber();
                await(() -> app.core.getSessionDetails(id).visit().entrancePassedAt() != null);
                enteredAt = app.core.getSessionDetails(id).visit().entrancePassedAt();
                advance(app, source, 601);
                app.core.checkTimeouts();
                assertEquals(SessionStatus.CANCELLED, app.core.findSession(id).orElseThrow().status());
                var incident = app.core.getIncidents().stream()
                        .filter(i -> i.incident().type() == CoreRecord.IncidentType.NO_SHOW
                                && id.equals(i.incident().sessionId())).findFirst().orElseThrow();
                app.core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(),
                        incident.version(), CoreRecord.Action.EXTEND_EXIT, "SECURITY", "Vehicle located for review",
                        app.clock.instant().plusSeconds(120)));
                if (!restartBeforeExit) {
                    assertTrue(app.traffic.ownsJourney(id), "The no-show's arrival action is still queued");
                    exitThroughHistory(app, frame, id, plate);
                }
            } finally { close(frame); }
        }
        try (var app = open(new TestClock(), scenario)) {
            var frame = frame(app);
            try {
                assertEquals(restartBeforeExit ? SessionStatus.CANCELLED : SessionStatus.CLOSED,
                        app.core.findSession(id).orElseThrow().status());
                var history = history(frame);
                if (restartBeforeExit) exitThroughHistory(app, frame, id, plate);
                selectVisit(history, plate);
                await(() -> rowStatus(history, plate).equals("CLOSED"));
                var closed = app.core.findSession(id).orElseThrow();
                assertNull(closed.parkingStartTime()); assertNull(closed.leaveSpaceTime());
                assertNotNull(closed.exitTime()); assertEquals(0, closed.amountDue().signum());
                assertTrue(app.core.exitObservation(id).isPresent());
                assertTrue(app.core.getPayments(id).isEmpty());
                assertEquals(enteredAt, app.core.getSessionDetails(id).visit().entrancePassedAt());
                assertEquals(1L, app.core.getGateTraffic().stream().mapToLong(CoreOperationsView.GateTraffic::entered).sum());
                assertEquals(1L, app.core.getGateTraffic().stream().mapToLong(CoreOperationsView.GateTraffic::exited).sum());
                assertFalse(enabled(history, "passExitButton"));
            } finally { close(frame); }
        }
        try (var app = open(new TestClock(), scenario)) {
            var closed = app.core.findSession(id).orElseThrow();
            assertEquals(SessionStatus.CLOSED, closed.status());
            assertEquals(enteredAt, app.core.getSessionDetails(id).visit().entrancePassedAt());
            assertTrue(app.core.exitObservation(id).isPresent());
            assertNull(closed.parkingStartTime()); assertNull(closed.leaveSpaceTime());
            assertTrue(app.core.getPayments(id).isEmpty());
        }
    }

    private static void exitThroughHistory(DashboardApplication app, DashboardFrame frame, UUID id, String plate) throws Exception {
        var history = history(frame);
        selectVisit(history, plate);
        scanPlate(history, plate);
        await(() -> enabled(history, "passExitButton"));
        click(history, "passExitButton");
        await(() -> app.core.findSession(id).orElseThrow().status() == SessionStatus.CLOSED);
    }
}
