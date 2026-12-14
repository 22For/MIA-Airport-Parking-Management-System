/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import javax.swing.*;
import mia.parking.core.SimulationClock;
import mia.parking.core.persistence.JdbcCoreStore;

/** Launch the same GUI with configuration-backed memory or an existing MySQL deployment. */
public final class ParkingDashboardApp {
    private ParkingDashboardApp() {}

    public static void main(String[] args) {
        final DashboardApplication application;
        try {
            if (args.length == 1 && args[0].equals("--members")) {
                var demo = MemberShowcase.open();
                SwingUtilities.invokeLater(() -> show(demo, true));
                return;
            }
            var files = DashboardApplication.Files.parse(args);
            // Leave headroom for 20,004 device reports during the default 10,000-bay startup.
            // Operators can still select 1x or 60x while the simulation is idle.
            var clock = new SimulationClock(Clock.systemUTC(), Instant.now(), 10);
            String url = System.getenv("MIA_DB_URL");
            JdbcCoreStore store = null;
            if (url != null && !url.isBlank()) {
                store = JdbcCoreStore.fromEnvironment();
                store.createSchema();
            }
            application = DashboardApplication.open(files, clock, store, Path.of("files/backups"));
        } catch (Exception ex) {
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null,
                    "The parking dashboard could not start.\n\n" + ex.getMessage(),
                    "MIA Airport Parking", JOptionPane.ERROR_MESSAGE));
            return;
        }
        SwingUtilities.invokeLater(() -> show(application, false));
    }

    static void show(DashboardApplication application, boolean demo) {
        try {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); }
            catch (Exception ignored) { }
            UiTheme.install();
            var frame = new DashboardFrame(application.core, application.clock, application.traffic, application);
            if (demo) {
                frame.setTitle("Five users demo · In memory only");
                frame.memberDemo(application);
                frame.navigateTo("Simulation Center");
            }
            frame.setExtendedState(JFrame.MAXIMIZED_BOTH);
            frame.setVisible(true);
        } catch (RuntimeException ex) {
            Thread cleanup = new Thread(() -> {
                try { application.close(); } catch (Exception close) { ex.addSuppressed(close); }
            }, "mia-failed-startup-cleanup");
            cleanup.start();
            JOptionPane.showMessageDialog(null, ex.getMessage(), "MIA startup failed", JOptionPane.ERROR_MESSAGE);
        }
    }
}
