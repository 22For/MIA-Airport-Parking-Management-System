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
        configurationDialog(parent, paths).setVisible(true);
    }

    /** Keep the action row outside the scrollable form, including at high display scaling. */
    static JDialog configurationDialog(Component parent, Path[] initialPaths) {
        if (initialPaths.length != 3) throw new IllegalArgumentException("Select airport, pricing and traffic files");
        Path[] paths = initialPaths.clone();
        String[] labels = {"Airport", "Pricing", "Traffic"};
        Window owner = parent instanceof Window window ? window
                : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        var dialog = new JDialog(owner, "Import configuration", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        var panel = new JPanel(new BorderLayout(0, 12));
        panel.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        var form = new UiTheme.VerticalPanel();
        var explanation = ScenarioEditor.message("Choose three matching JSON files to open a separate in-memory parking system.\n"
                + "Current visits, prices and MySQL data remain in the original window.");
        explanation.setRows(3);
        explanation.setAlignmentX(Component.LEFT_ALIGNMENT);
        explanation.setMaximumSize(new Dimension(Integer.MAX_VALUE, explanation.getPreferredSize().height));
        form.add(explanation);
        form.add(Box.createVerticalStrut(12));
        var rows = new JPanel(new GridBagLayout());
        rows.setAlignmentX(Component.LEFT_ALIGNMENT);
        var browseButtons = new java.util.ArrayList<JButton>();
        var feedback = ScenarioEditor.message("Ready. Check the airport, pricing and traffic selections before importing.");
        feedback.setRows(2);
        feedback.setForeground(UiTheme.MUTED);
        for (int i = 0; i < paths.length; i++) {
            final int index = i;
            var field = new JTextField(paths[i].toString(), 34);
            field.setName(labels[i] + " configuration");
            field.setEditable(false);
            field.setCaretPosition(0);
            field.setToolTipText(paths[i].toAbsolutePath().toString());
            var label = new JLabel(labels[i]);
            label.setLabelFor(field);
            var browse = UiTheme.button("Browse…", false);
            browseButtons.add(browse);
            browse.addActionListener(e -> {
                var file = pick(dialog, "Choose " + labels[index] + " JSON");
                if (file != null) {
                    paths[index] = file;
                    field.setText(file.toString());
                    field.setCaretPosition(0);
                    field.setToolTipText(file.toAbsolutePath().toString());
                    feedback.setText("Selection updated. Choose Import & open when all three files match.");
                    feedback.setForeground(UiTheme.MUTED);
                    feedback.setCaretPosition(0);
                }
            });
            var c = new GridBagConstraints();
            c.gridy = i;
            c.gridx = 0;
            c.anchor = GridBagConstraints.WEST;
            c.insets = new Insets(4, 0, 4, 10);
            rows.add(label, c);
            c.gridx = 1;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            rows.add(field, c);
            c.gridx = 2;
            c.weightx = 0;
            c.insets = new Insets(4, 0, 4, 0);
            rows.add(browse, c);
        }
        form.add(rows);
        var formScroll = new JScrollPane(form, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        formScroll.setBorder(BorderFactory.createEmptyBorder());
        panel.add(formScroll, BorderLayout.CENTER);

        var confirm = UiTheme.button("Import & open", true);
        var cancel = UiTheme.button("Cancel", false);
        var actions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        actions.add(cancel);
        actions.add(confirm);
        var footer = new JPanel(new BorderLayout(0, 8));
        var feedbackScroll = new JScrollPane(feedback, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        feedbackScroll.setBorder(BorderFactory.createEmptyBorder());
        footer.add(feedbackScroll, BorderLayout.CENTER);
        footer.add(actions, BorderLayout.SOUTH);
        panel.add(footer, BorderLayout.SOUTH);
        cancel.addActionListener(e -> dialog.dispose());
        java.util.function.Consumer<Boolean> busy = value -> {
            confirm.setEnabled(!value);
            cancel.setEnabled(!value);
            for (JButton browse : browseButtons) browse.setEnabled(!value);
            dialog.setDefaultCloseOperation(value ? JDialog.DO_NOTHING_ON_CLOSE : JDialog.DISPOSE_ON_CLOSE);
            dialog.setCursor(Cursor.getPredefinedCursor(value ? Cursor.WAIT_CURSOR : Cursor.DEFAULT_CURSOR));
        };
        confirm.addActionListener(event -> {
            // Capture one reviewed selection. File validation and Core creation run off the EDT.
            Path[] chosen = paths.clone();
            busy.accept(true);
            feedback.setForeground(UiTheme.MUTED);
            feedback.setText("Validating files and opening the new parking system…");
            feedback.setCaretPosition(0);
            new SwingWorker<DashboardApplication, Void>() {
                protected DashboardApplication doInBackground() throws Exception {
                    return open(chosen[0], chosen[1], chosen[2]);
                }
                protected void done() {
                    try {
                        DashboardApplication application = get();
                        dialog.dispose();
                        ParkingDashboardApp.show(application);
                    } catch (Exception ex) {
                        var cause = ex.getCause() == null ? ex : ex.getCause();
                        feedback.setForeground(UiTheme.RED);
                        feedback.setText("Import failed: " + java.util.Objects.toString(cause.getMessage(), cause.toString()));
                        feedback.setCaretPosition(0);
                        busy.accept(false);
                    }
                }
            }.execute();
        });
        dialog.setContentPane(panel);
        dialog.getRootPane().setDefaultButton(confirm);
        dialog.getRootPane().registerKeyboardAction(e -> { if (cancel.isEnabled()) dialog.dispose(); },
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        UiTheme.apply(panel);
        rows.setMaximumSize(new Dimension(Integer.MAX_VALUE, rows.getPreferredSize().height));
        dialog.pack();
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int width = Math.min(Math.max(700, dialog.getWidth()), Math.max(320, screen.width - 32));
        int height = Math.min(Math.max(370, dialog.getHeight()), Math.max(240, screen.height - 48));
        dialog.setSize(width, height);
        dialog.setMinimumSize(new Dimension(Math.min(560, width), Math.min(300, height)));
        dialog.setLocationRelativeTo(parent);
        return dialog;
    }
}
