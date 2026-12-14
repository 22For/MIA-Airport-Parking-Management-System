/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.dto.CoreOperationsView.GateTraffic;
import mia.parking.service.CoreOperationsService;
import mia.parking.service.ParkingService;
import mia.parking.simulation.TrafficSimulationRuntime;

/** Physical crossings from Core and the live admission queue from the simulator. */
final class TrafficPanel extends JPanel {
    private final CoreOperationsService core;
    private final TrafficSimulationRuntime runtime;
    private final GuiTasks tasks;
    private final JLabel entered = value(), exited = value(), waiting = value(), mode = value();
    private final JLabel message = new JLabel("Loading recorded crossings…");
    private final DefaultTableModel gates = new DefaultTableModel(
            new String[]{"Gate", "Entered", "Exited", "Waiting to enter"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private List<GateTraffic> crossings = List.of();
    private boolean loading, countsAvailable;

    TrafficPanel(ParkingService service, TrafficSimulationRuntime runtime, GuiTasks tasks) {
        super(new BorderLayout(0, 12));
        this.core = service instanceof CoreOperationsService queries ? queries : null;
        this.runtime = runtime;
        this.tasks = tasks;
        setOpaque(false);
        JPanel metrics = new JPanel(new GridLayout(1, 4, 8, 0));
        metrics.setOpaque(false);
        metrics.add(metric("Vehicles entered", entered));
        metrics.add(metric("Vehicles exited", exited));
        metrics.add(metric("Entrance queue", waiting));
        metrics.add(metric("Traffic mode", mode));
        add(metrics, BorderLayout.NORTH);
        JTable table = new JTable(gates);
        UiTheme.table(table);
        table.setAutoCreateRowSorter(true);
        JPanel detail = UiTheme.card("Gate traffic", "Since deployment · Peak while vehicles are queued");
        detail.add(UiTheme.tableScroll(table, "No gate traffic recorded", "Actual entrance and exit crossings appear here."));
        message.setForeground(UiTheme.MUTED);
        detail.add(message, BorderLayout.SOUTH);
        add(detail);
    }

    void refresh() {
        render();
        if (loading) return;
        if (core == null) {
            message.setText("Recorded gate traffic is unavailable.");
            return;
        }
        loading = true;
        tasks.submit(core::getGateTraffic, rows -> {
            loading = false;
            crossings = rows;
            countsAvailable = true;
            message.setText(" ");
            render();
        }, error -> {
            loading = false;
            crossings = List.of();
            countsAvailable = false;
            message.setText("Recorded gate traffic unavailable: " + error.getMessage());
            render();
        });
    }

    private void render() {
        var queue = runtime == null ? null : runtime.admissionQueue();
        var queues = runtime == null ? java.util.Map.<String, Integer>of() : runtime.admissionQueues().stream()
                .collect(java.util.stream.Collectors.toMap(TrafficSimulationRuntime.AdmissionQueue::entranceGateId,
                        TrafficSimulationRuntime.AdmissionQueue::waitingVehicles));
        long in = crossings.stream().mapToLong(GateTraffic::entered).sum();
        long out = crossings.stream().mapToLong(GateTraffic::exited).sum();
        entered.setText(countsAvailable ? Long.toString(in) : "—");
        exited.setText(countsAvailable ? Long.toString(out) : "—");
        waiting.setText(queue == null ? "—" : Integer.toString(queue.waitingVehicles()));
        mode.setText(queue == null ? "—" : queue.waitingVehicles() > 0 ? "Peak" : "Normal");
        mode.setForeground(queue != null && queue.waitingVehicles() > 0 ? new Color(0xA55A10) : UiTheme.INK);
        Object[][] rows = crossings.stream().map(gate -> new Object[]{gate.gateId(), gate.entered(), gate.exited(),
                queues.containsKey(gate.gateId()) ? queues.get(gate.gateId()) : "—"})
                .toArray(Object[][]::new);
        if (gates.getRowCount() == rows.length) {
            for (int row = 0; row < rows.length; row++)
                for (int column = 0; column < rows[row].length; column++)
                    if (!java.util.Objects.equals(rows[row][column], gates.getValueAt(row, column)))
                        gates.setValueAt(rows[row][column], row, column);
        } else {
            gates.setRowCount(0);
            for (Object[] row : rows) gates.addRow(row);
        }
    }

    private static JLabel value() {
        JLabel value = new JLabel("—");
        value.setFont(new Font("Segoe UI", Font.BOLD, 23));
        return value;
    }

    private static JPanel metric(String title, JLabel value) {
        JPanel card = UiTheme.card(title, null);
        card.add(value);
        return card;
    }
}
