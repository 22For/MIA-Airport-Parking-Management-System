/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.nio.file.*;
import javax.swing.*;
import mia.parking.simulation.TrafficSimulationRuntime;

/** Edits the next run. Imported text never changes the active scenario until Apply succeeds. */
final class ScenarioEditor {
    private static Path choose(JDialog owner, boolean save) {
        var picker = new JFileChooser(Path.of("files/config").toFile());
        picker.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Traffic scenarios (*.json)", "json"));
        picker.setDialogTitle(save ? "Export JSON" : "Import JSON");
        if (save) picker.setSelectedFile(new java.io.File("my-traffic.json"));
        int result = save ? picker.showSaveDialog(owner) : picker.showOpenDialog(owner);
        return result == JFileChooser.APPROVE_OPTION ? picker.getSelectedFile().toPath() : null;
    }

    static JTextArea message(String value) {
        var area = new JTextArea(value, 0, 46);
        area.setFont(new Font(Font.DIALOG, Font.PLAIN, 13));
        area.setEditable(false);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        return area;
    }

    static void open(Component owner, GuiTasks tasks, TrafficSimulationRuntime runtime, Runnable refresh) {
        var dialog = new JDialog(SwingUtilities.getWindowAncestor(owner), "Traffic scenario", Dialog.ModalityType.APPLICATION_MODAL);
        var panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        var text = new JTextArea(runtime.scenarioJson(), 20, 74);
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        text.setCaretPosition(0);
        panel.add(new JScrollPane(text));
        panel.add(new JLabel("<html><b>Automatic traffic</b> · Each flow creates count vehicles. All times use simulation seconds.<br>"
                + "Use hallId, flightNumber or airline. membershipNumber refers to a registered badge.<br>"
                + "gatePassageSeconds is the time from gate opening to sensor confirmation.<br>"
                + "Choose vehicleKind (CAR, MOTORCYCLE, COMMERCIAL) or dimensions, never both.<br>"
                + "<b>Guided visits</b> · guidedToBaySeconds and guidedToExitSeconds control driving time.<br>"
                + "The top bar controls GUI speed. Apply lasts until restart. Export saves a reusable file.</html>"), BorderLayout.NORTH);
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var load = UiTheme.button("Import JSON", false);
        var save = UiTheme.button("Export JSON", false);
        var cancel = UiTheme.button("Cancel", false);
        var apply = UiTheme.button("Apply scenario", true);
        var recover = UiTheme.button("Load pending arrivals", false);
        if (runtime.hasPendingScenario()) buttons.add(recover);
        buttons.add(load); buttons.add(save); buttons.add(cancel); buttons.add(apply);
        panel.add(buttons, BorderLayout.SOUTH);
        java.util.function.Consumer<Boolean> busy = value -> {
            for (var button : buttons.getComponents()) button.setEnabled(!value);
            text.setEditable(!value);
            dialog.setDefaultCloseOperation(value ? JDialog.DO_NOTHING_ON_CLOSE : JDialog.DISPOSE_ON_CLOSE);
        };
        java.util.function.Consumer<Exception> error = failure -> {
            busy.accept(false);
            var message = message(failure.getMessage());
            message.setRows(6);
            JOptionPane.showMessageDialog(dialog, new JScrollPane(message), "Scenario error", JOptionPane.ERROR_MESSAGE);
        };
        recover.addActionListener(e -> {
            busy.accept(true);
            tasks.submit(runtime::pendingScenario, json -> {
                text.setText(json);
                text.setCaretPosition(0);
                busy.accept(false);
            }, error);
        });
        load.addActionListener(e -> {
            Path file = choose(dialog, false);
            if (file == null) return;
            busy.accept(true);
            tasks.submit(() -> {
                if (Files.size(file) > 2_000_000) throw new IllegalArgumentException("Choose a JSON file under 2 MB.");
                return Files.readString(file);
            }, json -> { text.setText(json); text.setCaretPosition(0); busy.accept(false); }, error);
        });
        save.addActionListener(e -> {
            Path file = choose(dialog, true);
            if (file == null) return;
            if (!file.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".json")) file = Path.of(file + ".json");
            final Path target = file;
            if (Files.exists(target) && JOptionPane.showConfirmDialog(dialog, message("Replace " + target + "?"),
                    "Confirm overwrite", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            String json = text.getText();
            busy.accept(true);
            tasks.submit(() -> Files.writeString(target, runtime.validateScenario(json)), saved -> {
                busy.accept(false);
                JOptionPane.showMessageDialog(dialog, message("Saved " + saved + ". Choose Apply to use it here."));
            }, error);
        });
        apply.addActionListener(e -> {
            String json = text.getText();
            busy.accept(true);
            tasks.submit(() -> { runtime.configure(json); return runtime.plannedVehicles(); }, count -> {
                refresh.run();
                dialog.dispose();
                JOptionPane.showMessageDialog(owner, count + (count == 1 ? " vehicle" : " vehicles") + " ready. Choose Start simulation to begin.");
            }, error);
        });
        cancel.addActionListener(e -> dialog.dispose());
        busy.accept(false);
        dialog.setContentPane(panel);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }
}
