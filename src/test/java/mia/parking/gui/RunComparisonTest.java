/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.nio.file.Path;
import java.time.*;
import mia.parking.core.SimulationClock;
import mia.parking.simulation.TrafficPlayback;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RunComparisonTest {
    @Test void numericColumnsUseLeftAlignmentAndNumericSorting() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = RunComparison.grid(java.util.List.of(new Object[]{12}, new Object[]{3}),
                    new int[]{90}, "Parking");
            var scroll = (javax.swing.JScrollPane) panel.getComponent(0);
            var table = (javax.swing.JTable) scroll.getViewport().getView();
            var header = table.getTableHeader().getDefaultRenderer()
                    .getTableCellRendererComponent(table, "Parking", false, false, -1, 0);
            var cell = table.prepareRenderer(table.getCellRenderer(0, 0), 0, 0);
            assertEquals(javax.swing.SwingConstants.LEFT, ((javax.swing.JLabel) header).getHorizontalAlignment());
            assertEquals(javax.swing.SwingConstants.LEFT, ((javax.swing.JLabel) cell).getHorizontalAlignment());
            table.getRowSorter().toggleSortOrder(0);
            assertEquals(3, table.getValueAt(0, 0));
        });
    }

    @Test void onlySelectedDurationsAppearAndBoundariesUseActualCharges() throws Exception {
        var data = TrafficPlayback.compareDurations(Path.of("files/config"), RunComparison::read);
        assertEquals(12, data.fees().size());
        assertEquals(12, data.outcomes().size());
        assertEquals(java.util.List.of("4.00","4.00","11.00","12.50","25.00","12.50",
                "0.00","29.00","45.00","60.00","100.00","245.00"),
                data.fees().stream().map(row -> row[3].toString()).toList());
        assertEquals("Airport employee", data.fees().get(3)[1]);
        assertEquals("4.00", data.fees().get(2)[7].toString());
        assertEquals("25.00", data.fees().get(6)[6].toString());
        assertEquals(1382400L, data.fees().getLast()[14]);
    }

    @Test void noArgumentsKeepAccountsWithoutPreoccupyingSpaces() throws Exception {
        var clock = new SimulationClock(Clock.systemUTC(), Instant.now(), 1);
        try (var app = DashboardApplication.open(DashboardApplication.Files.parse(new String[0]), clock, null, Path.of("out"))) {
            assertTrue(app.core.dashboard().activeSessions().isEmpty());
            assertTrue(app.core.findMember("DEMO-SUBSCRIBER").isPresent());
            assertEquals(24, app.traffic.plannedVehicles());
        }
    }
}
