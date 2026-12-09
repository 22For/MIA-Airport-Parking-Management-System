/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.BorderLayout;
import java.awt.GraphicsEnvironment;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import mia.parking.core.SimulationClock;
import mia.parking.domain.Hall;
import mia.parking.domain.OccupancyStatus;
import mia.parking.domain.OperationalStatus;
import mia.parking.domain.SessionStatus;
import mia.parking.dto.DashboardView;
import mia.parking.dto.SessionView;
import mia.parking.dto.SpaceView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Checks the rendered parking counts and vehicle details using hidden Swing components. */
class ParkingDisplayTest {
    private static final Instant NOW = Instant.parse("2026-12-05T06:00:00Z");
    private static final String BAY_ID = "A-G01-001";

    @ParameterizedTest
    @CsvSource({"X00001,193", "X00002,194", "X00003,194"})
    void disablingAndEnablingBaysCountsOnlyAvailableSpaces(String bayId, String expectedAfterDisable)
            throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "JFrame requires a display; grid tests also run headless");
        var clock = new SimulationClock(Clock.fixed(NOW, ZoneOffset.UTC), NOW, 1);
        var service = new MockParkingService(clock);
        var frame = new AtomicReference<DashboardFrame>();
        try {
            onEdt(() -> frame.set(new DashboardFrame(service, clock)));
            assertAvailable(frame, "194");
            // X00001 is free, X00002 occupied, and X00003 reserved in the preview.
            service.setSpaceOperation(bayId, OperationalStatus.DISABLED);
            assertAvailable(frame, expectedAfterDisable);
            service.setSpaceOperation(bayId, OperationalStatus.ENABLED);
            assertAvailable(frame, "194");
        } finally {
            onEdt(() -> { if (frame.get() != null) frame.get().dispose(); });
        }
    }

    @ParameterizedTest
    @CsvSource({"ASSIGNED,false", "ASSIGNED,true", "PARKED,false", "PARKED,true"})
    void currentBayHolderIsIndependentOfAwaitingExitSessionOrder(SessionStatus status, boolean departedLast)
            throws Exception {
        var current = currentVisit(status);
        var departed = departedVisit();
        var visits = departedLast ? List.of(current, departed) : List.of(departed, current);
        var occupancy = status == SessionStatus.ASSIGNED ? OccupancyStatus.RESERVED : OccupancyStatus.OCCUPIED;
        withGrid(grid -> {
            grid.setSnapshot(snapshot(occupancy, visits));
            assertTrue(tooltip(grid).contains("License plate CURRENT"), tooltip(grid));
            assertFalse(tooltip(grid).contains("DEPARTED"), tooltip(grid));
            assertEquals("CURRENT", displayedPlate(grid));
        });
    }

    @ParameterizedTest
    @EnumSource(OccupancyStatus.class)
    void awaitingExitRecordAloneDoesNotIdentifyABayOccupant(OccupancyStatus occupancy) throws Exception {
        withGrid(grid -> {
            grid.setSnapshot(snapshot(occupancy, List.of(departedVisit())));
            assertFalse(tooltip(grid).contains("License plate"), tooltip(grid));
            assertEquals("—", displayedPlate(grid));
        });
    }

    @Test
    void leavingTheBayClearsItsPreviousVehicleDetailsOnRefresh() throws Exception {
        withGrid(grid -> {
            grid.setSnapshot(snapshot(OccupancyStatus.OCCUPIED, List.of(currentVisit(SessionStatus.PARKED))));
            assertEquals("CURRENT", displayedPlate(grid));
            grid.setSnapshot(snapshot(OccupancyStatus.FREE, List.of(departedVisit())));
            assertFalse(tooltip(grid).contains("License plate"), tooltip(grid));
            assertEquals("—", displayedPlate(grid));
        });
    }

    private static DashboardView snapshot(OccupancyStatus occupancy, List<SessionView> visits) {
        var bay = new SpaceView(BAY_ID, Hall.NORTH, "A", 1, false, false,
                occupancy, OperationalStatus.ENABLED, 5, "A-G01");
        return new DashboardView(NOW, List.of(bay), visits);
    }

    private static SessionView currentVisit(SessionStatus status) {
        return new SessionView(UUID.fromString("00000000-0000-0000-0000-000000000001"),
                "CURRENT", BAY_ID, status, NOW.minusSeconds(120), NOW.plusSeconds(480),
                status == SessionStatus.PARKED ? NOW.minusSeconds(60) : null, null, null, null,
                new BigDecimal("7.00"), Currency.getInstance("EUR"));
    }

    private static SessionView departedVisit() {
        return new SessionView(UUID.fromString("00000000-0000-0000-0000-000000000002"),
                "DEPARTED", BAY_ID, SessionStatus.AWAITING_EXIT, NOW.minusSeconds(600),
                NOW.minusSeconds(300), NOW.minusSeconds(570), NOW.minusSeconds(180),
                NOW.plusSeconds(720), null, new BigDecimal("7.00"), Currency.getInstance("EUR"));
    }

    private static void assertAvailable(AtomicReference<DashboardFrame> frame, String expected) throws Exception {
        // Snapshot enrichment queries run off the EDT before rendering.
        GuiTestSupport.await(() -> GuiTestSupport.edt(() -> expected.equals(
                ((JLabel) field(frame.get(), "availableValue")).getText())));
    }

    private static String tooltip(ParkingGridPanel grid) throws ReflectiveOperationException {
        var tiles = (Map<?, ?>) field(grid, "tiles");
        return ((JButton) tiles.get(BAY_ID)).getToolTipText();
    }

    private static String displayedPlate(ParkingGridPanel grid) throws ReflectiveOperationException {
        var fields = (JPanel) field(grid, "detailFields");
        for (var child : fields.getComponents()) {
            var cell = (JPanel) child;
            var layout = (BorderLayout) cell.getLayout();
            var caption = (JLabel) layout.getLayoutComponent(BorderLayout.NORTH);
            if ("License plate".equals(caption.getText()))
                return ((JLabel) layout.getLayoutComponent(BorderLayout.CENTER)).getText();
        }
        throw new AssertionError("License plate detail is missing");
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    @FunctionalInterface private interface CheckedAction { void run() throws Exception; }
    @FunctionalInterface private interface GridAction { void run(ParkingGridPanel grid) throws Exception; }

    private static void withGrid(GridAction action) throws Exception {
        onEdt(() -> {
            var grid = new ParkingGridPanel();
            try { action.run(grid); } finally { grid.stopAnimation(); }
        });
    }

    private static void onEdt(CheckedAction action) throws Exception {
        var failure = new AtomicReference<Throwable>();
        SwingUtilities.invokeAndWait(() -> {
            try { action.run(); } catch (Throwable ex) { failure.set(ex); }
        });
        Throwable ex = failure.get();
        if (ex instanceof Exception e) throw e;
        if (ex instanceof Error e) throw e;
        if (ex != null) throw new RuntimeException(ex);
    }
}
