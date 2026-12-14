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
        area.setFont(new Font(Font.DIALOG, Font.PLAIN, 15));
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
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 15));
        text.setCaretPosition(0);
        panel.add(new JScrollPane(text));
        panel.add(new JLabel("<html><b>Automatic traffic</b> · Each flow creates count vehicles. All times use simulation seconds.<br>"
                + "Use hallId, flightNumber or airline. membershipNumber refers to a registered badge.<br>"
                + "entranceGateIds / exitGateIds assign each airport gate a role. A flow may select entranceGateId / exitGateId.<br>"
                + "Changing connected gate roles requires a restart; flow routes and defaults can use any connected lane.<br>"
                + "gatePassageSeconds is the time from gate opening to sensor confirmation.<br>"
                + "Choose vehicleKind (CAR, MOTORCYCLE, COMMERCIAL) or dimensions, never both.<br>"
                + "<b>Guided visits</b> · guidedToBaySeconds and guidedToExitSeconds control driving time.<br>"
                + "The top bar controls GUI speed. Compare stays runs a separate 1 h to 16 day pricing check.</html>"), BorderLayout.NORTH);
        var buttons = new JPanel(new UiTheme.WrapLayout(6, 4));
        var load = UiTheme.button("Import JSON", false);
        var save = UiTheme.button("Export JSON", false);
        var cancel = UiTheme.button("Cancel", false);
        var apply = UiTheme.button("Apply scenario", true);
        var recover = UiTheme.button("Load pending arrivals", false);
        String[] files = {"operations", "single", "patrol", "members", "eligibility", "mixed", "congestion",
                "journey", "needs", "limits", "faults", "routing", "warning", "suspension"};
        var presets = new JComboBox<>(new String[]{"Custom / choose plan", "Daily operations · 24", "Single visitor · 1",
                "Wrong bay & patrol · 1", "Member pricing · 5", "Eligibility · 15", "Vehicle mix", "Zone B congestion · 302",
                "One journey · 125 s", "Space needs · 60", "Deadlines · 4", "Device faults", "Routing & refusals · 6",
                "B warning · 1", "B suspension · 2"});
        String[] focus = {"Apply to use this draft. After a run, click Compare results.",
                "Compare charges, incidents and device faults. Look for a patrol observation.",
                "Follow one visitor from entry to exit.", "Check Patrol Reports and the linked incident. A fine requires a decision.",
                "Compare discount and monthly coverage with the visitor rate.",
                "Compare 5 identities × 3 vehicles with the same stay length.",
                "Compare vehicle sizes and assigned bays.",
                "New airport → congestion starts B at 2,399/3,000. Stress test with 302 arrivals. Check Zone changes.",
                "At 1× follow entry, 75 seconds parked, payment and exit.",
                "Each identity and vehicle requests standard, charging, accessible and both. Check refusals.",
                "Compare arrival, overstay and exit deadlines. Review unresolved visits in Alerts & Incidents.",
                "Inspect the device incidents and recovery of NEAR-099.",
                "Compare hall, flight, airline and rejected credentials. Check timetable validity.",
                "Use New airport → warning for B at 2,399. Watch 2,400 trigger a warning, then return to normal.",
                "Use New airport → suspension for B at 2,699. Check the second car and Zone changes."};
        var hint = new JLabel(focus[0]);
        var footer = new JPanel(new BorderLayout());
        footer.add(hint, BorderLayout.NORTH);
        footer.add(buttons);
        presets.setPrototypeDisplayValue("Zone B congestion · 302    ");
        String active = runtime.scenarioJson();
        for (int i = 0; i < files.length; i++) {
            try {
                if (active.equals(runtime.validateScenario(Files.readString(Path.of("files/config/traffic-" + files[i] + ".json"))))) {
                    presets.setSelectedIndex(i + 1);
                    hint.setText(focus[i + 1]);
                    break;
                }
            } catch (Exception unavailable) { /* A preset may not fit a custom airport. Validate on selection. */ }
        }
        presets.setToolTipText("Loads the draft only. Apply scenario before starting.");
        buttons.add(presets);
        var durations = UiTheme.button("Compare stays", false);
        durations.setToolTipText("Run 1-hour to 16-day boundary cases in a separate standard airport. Your draft is unchanged.");
        durations.addActionListener(e -> {
            for (var c : buttons.getComponents()) c.setEnabled(false);
            tasks.submit(() -> mia.parking.simulation.TrafficPlayback.compareDurations(Path.of("files/config"), RunComparison::read),
                    data -> {
                        for (var c : buttons.getComponents()) c.setEnabled(true);
                        RunComparison.show(dialog, data, "Isolated standard airport · 12 stays up to 16 days · event clock");
                    }, failure -> {
                        for (var c : buttons.getComponents()) c.setEnabled(true);
                        JOptionPane.showMessageDialog(dialog, failure.getMessage());
                    });
        });
        buttons.add(durations);
        if (runtime.hasPendingScenario()) buttons.add(recover);
        buttons.add(load); buttons.add(save); buttons.add(cancel); buttons.add(apply);
        panel.add(footer, BorderLayout.SOUTH);
        java.util.function.Consumer<Boolean> busy = value -> {
            for (var button : buttons.getComponents()) button.setEnabled(!value);
            text.setEditable(!value);
            dialog.setDefaultCloseOperation(value ? JDialog.DO_NOTHING_ON_CLOSE : JDialog.DISPOSE_ON_CLOSE);
        };
        java.util.function.Consumer<Exception> error = failure -> {
            presets.setSelectedIndex(0);
            busy.accept(false);
            var message = message(failure.getMessage());
            message.setRows(6);
            JOptionPane.showMessageDialog(dialog, new JScrollPane(message), "Scenario error", JOptionPane.ERROR_MESSAGE);
        };
        presets.addActionListener(e -> {
            int index = presets.getSelectedIndex() - 1;
            hint.setText(focus[index + 1]);
            if (index < 0) return;
            busy.accept(true);
            tasks.submit(() -> runtime.validateScenario(Files.readString(Path.of("files/config/traffic-" + files[index] + ".json"))),
                    json -> { text.setText(json); text.setCaretPosition(0); busy.accept(false); }, error);
        });
        text.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            private void changed() { if (text.isEditable()) presets.setSelectedIndex(0); }
        });
        recover.addActionListener(e -> {
            busy.accept(true);
            presets.setSelectedIndex(0);
            tasks.submit(runtime::pendingScenario, json -> {
                text.setText(json);
                text.setCaretPosition(0);
                busy.accept(false);
            }, error);
        });
        load.addActionListener(e -> {
            Path file = choose(dialog, false);
            if (file == null) return;
            presets.setSelectedIndex(0);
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
        buttons.setSize(850, 1);
        dialog.pack();
        var bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        dialog.setSize(Math.min(bounds.width - 36, Math.max(dialog.getWidth(), 900)),
                Math.min(bounds.height - 50, dialog.getHeight() + 36));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }
}
