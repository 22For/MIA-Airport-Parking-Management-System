/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import javax.swing.*;
import mia.parking.simulation.TrafficSimulationRuntime;
import mia.parking.simulation.TrafficSimulationRuntime.DriveOptions;
import mia.parking.simulation.VehicleDimensions;

/** One driver's physical inputs. No status, allocation or fee is set here. */
final class DriveOptionsPanel extends JPanel {
    private final TrafficSimulationRuntime runtime;
    private final JButton edit = UiTheme.button("Driving options", false);
    private final JLabel summary = new JLabel();
    private DriveOptions override;

    DriveOptionsPanel(TrafficSimulationRuntime runtime) {
        super(new FlowLayout(FlowLayout.LEFT, 4, 0));
        this.runtime = runtime;
        setOpaque(false);
        edit.addActionListener(e -> choose());
        add(edit);
        add(summary);
        reset();
    }

    void reset() {
        override = null;
        summary.setText("Use traffic settings");
        summary.setToolTipText(null);
    }

    DriveOptions options() { return override == null ? runtime.defaultDrive() : override; }

    private void choose() {
        var current = options();
        var bay = new JTextField(current.wrongBayId());
        var dwell = new JTextField(Long.toString(current.wrongBayId() == null ? 20 : current.wrongBaySeconds()));
        var inbound = new JTextField(Long.toString(current.toBaySeconds()));
        var outbound = new JTextField(Long.toString(current.toExitSeconds()));
        var size = current.dimensions();
        var measured = new JTextField(size == null ? "" : size.lengthMm() + " " + size.widthMm() + " " + size.heightMm());
        Object[] fields = {
            "Travel times use simulation seconds. Leave the bay when ready.",
            "Entrance to first bay", inbound,
            "Optional first bay before the assigned bay (e.g. ACCESS-001)", bay,
            "Seconds there if different from the assigned bay", dwell,
            "Bay to exit", outbound,
            "Optional camera measurement in mm (length width height)", measured,
            "Example: 6200 2280 2800. Measurements override the vehicle type.",
            "Late arrival and exit use the actual deadlines set by Core."
        };
        while (true) {
            int result = JOptionPane.showOptionDialog(this, fields, "Driving options", JOptionPane.DEFAULT_OPTION,
                    JOptionPane.PLAIN_MESSAGE, null, new String[]{"Apply", "Use defaults", "Cancel"}, "Apply");
            if (result == 1) reset();
            if (result != 0) return;
            try {
                VehicleDimensions dimensions = null;
                if (!measured.getText().isBlank()) {
                    var parts = measured.getText().strip().split("\\s+");
                    if (parts.length != 3) throw new IllegalArgumentException("Enter three measurements in mm.");
                    dimensions = new VehicleDimensions(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                }
                String first = bay.getText().strip();
                override = new DriveOptions(dimensions, Long.parseLong(inbound.getText().strip()),
                        first.isEmpty() ? null : first, first.isEmpty() ? 0 : Long.parseLong(dwell.getText().strip()),
                        Long.parseLong(outbound.getText().strip()));
                summary.setText(override.toBaySeconds() + "s in · " + override.toExitSeconds() + "s out"
                        + (first.isEmpty() ? "" : " · via " + first) + (dimensions == null ? "" : " · measured"));
                summary.setToolTipText(summary.getText());
                return;
            } catch (RuntimeException error) {
                JOptionPane.showMessageDialog(this, error instanceof NumberFormatException ? "Use whole numbers." : error.getMessage(),
                        "Check driving options", JOptionPane.WARNING_MESSAGE);
            }
        }
    }
}
