/* Team member 1 (Core): [NAME]
 * Team member 2 (Devices): [NAME]
 * Team member 3 (GUI): [NAME]
 */
package mia.parking.gui;

import javax.swing.*;
import mia.parking.core.SimulationClock;
import java.time.Clock;
import java.time.Instant;

/** Standalone demo launcher for the Swing GUI with preset data. */
public final class ParkingDashboardApp {
    private ParkingDashboardApp() {}
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); }
            catch (Exception ignored) { }
            SimulationClock simulationClock = new SimulationClock(Clock.systemUTC(), Instant.now(), 60);
            MockParkingService service = new MockParkingService(simulationClock);
            DashboardFrame frame = new DashboardFrame(service, simulationClock);
            frame.setExtendedState(JFrame.MAXIMIZED_BOTH);
            frame.setVisible(true);
        });
    }
}
