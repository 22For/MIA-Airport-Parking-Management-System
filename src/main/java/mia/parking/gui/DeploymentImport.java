/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.nio.file.*;
import java.time.*;
import javax.swing.*;
import mia.parking.core.SimulationClock;

/** A replacement layout or tariff needs its own Core and devices. Never migrate active stays implicitly. */
final class DeploymentImport {
    private static final Path ROOT = Path.of("files/config");
    private DeploymentImport() {}

    static Path pick(Component parent, String title) {
        var chooser = new JFileChooser(ROOT.toFile());
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("JSON files", "json"));
        return chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath() : null;
    }

    static DashboardApplication open(Path airport, Path pricing, Path traffic) throws Exception {
        for (Path file : java.util.List.of(airport, pricing, traffic)) {
            if (!Files.isRegularFile(file) || Files.size(file) > 8_000_000)
                throw new IllegalArgumentException("Choose a regular JSON file under 8 MB: " + file);
        }
        var clock = new SimulationClock(Clock.systemUTC(), Instant.now(), 10);
        return DashboardApplication.open(new DashboardApplication.Files(airport, pricing, traffic),
                clock, null, Path.of("files/backups"));
    }

    static void newAirport(Component parent) {
        String[] choices = {"empty · 0 parked", "normal · 120 parked", "busy · 1,200 parked",
                "peak · 5,000 parked", "warning · B 2,399 / 3,000 · add 1 to reach 80%",
                "suspension · B 2,699 / 3,000 · add 2 to test 90% and diversion",
                "congestion · B 2,399 / 3,000 · 302 arrivals (stress test)"};
        var selection = (String) JOptionPane.showInputDialog(parent,
                "Independent memory window. Zone B presets also include 48 parked in A and 36 in C.",
                "New airport", JOptionPane.PLAIN_MESSAGE, null, choices, choices[0]);
        if (selection == null) return;
        new SwingWorker<DashboardApplication, Void>() {
            protected DashboardApplication doInBackground() throws Exception {
                var files = DashboardApplication.Files.parse(new String[]{"--load=" + selection.split(" ")[0]});
                return DashboardApplication.open(files, new SimulationClock(Clock.systemUTC(), Instant.now(), 10),
                        null, Path.of("files/backups"));
            }
            protected void done() {
                try { ParkingDashboardApp.show(get()); }
                catch (Exception e) { JOptionPane.showMessageDialog(parent, e.toString()); }
            }
        }.execute();
    }

    static void choose(Component parent, boolean airport) {
        String[] labels = {"Airport", "Pricing", "Traffic"};
        Path[] paths = {ROOT.resolve("airport-10000.json"), ROOT.resolve("pricing-operations.json"),
                ROOT.resolve("traffic-single.json")};
        int first = airport ? 0 : 1;
        paths[first] = pick(parent, "Import " + labels[first] + " JSON");
        if (paths[first] == null) return;
        var panel = new JPanel(new BorderLayout(0, 12));
        panel.add(ScenarioEditor.message("Open an independent empty parking system in memory. Review all three files. "
                + "The other selections start with bundled defaults. Existing visits, prices and MySQL data stay in the original window."), BorderLayout.NORTH);
        var rows = new JPanel(new GridLayout(0, 1, 0, 6));
        for (int i = 0; i < paths.length; i++) {
            final int index = i;
            var row = new JPanel(new BorderLayout(12, 0));
            var field = new JTextField(paths[i].toString(), 34);
            field.setEditable(false);
            var browse = UiTheme.button("Browse…", false);
            browse.addActionListener(e -> {
                var file = pick(panel, "Choose " + labels[index] + " JSON");
                if (file != null) { paths[index] = file; field.setText(file.toString()); }
            });
            row.add(new JLabel(labels[i]), BorderLayout.WEST);
            row.add(field);
            row.add(browse, BorderLayout.EAST);
            rows.add(row);
        }
        panel.add(rows);
        if (JOptionPane.showOptionDialog(parent, panel, "Import configuration", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{"Open in memory", "Cancel"}, "Cancel") != 0) return;
        new SwingWorker<DashboardApplication, Void>() {
            protected DashboardApplication doInBackground() throws Exception { return open(paths[0], paths[1], paths[2]); }
            protected void done() {
                try { ParkingDashboardApp.show(get()); }
                catch (Exception ex) {
                    var cause = ex.getCause() == null ? ex : ex.getCause();
                    JOptionPane.showMessageDialog(parent, ScenarioEditor.message(cause.getMessage()),
                            "Configuration rejected", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }
}
