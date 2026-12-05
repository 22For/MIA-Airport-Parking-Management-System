/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.BorderLayout;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Durable alerts remain visible after restart; transient device messages stay in the live feed. */
final class StoredAlertsPanel extends JPanel {
    private record Data(List<AlertView> alerts, List<CoreOperationsView.IncidentStatus> incidents) {}
    private final ParkingService service;
    private final GuiTasks tasks;
    private final DefaultTableModel model = new DefaultTableModel(
            new String[]{"Raised (UTC)", "Type", "Location / session", "State", "Details"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JLabel message = new JLabel("Stored alerts and operational incidents");
    private boolean refreshing;

    StoredAlertsPanel(ParkingService service, GuiTasks tasks) {
        super(new BorderLayout(0, 6)); this.service = service; this.tasks = tasks;
        JTable table = new JTable(model); table.setRowHeight(28); table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int i = 0; i < table.getColumnCount(); i++)
            table.getColumnModel().getColumn(i).setPreferredWidth(i == 4 ? 420 : 170);
        add(message, BorderLayout.NORTH); add(new JScrollPane(table));
    }
    void refreshData() {
        if (refreshing) return;
        refreshing = true;
        tasks.submit(() -> new Data(service.getAlerts(),
                service instanceof CoreOperationsService core ? core.getIncidents() : List.of()), data -> {
            refreshing = false; model.setRowCount(0);
            for (var alert : data.alerts())
                model.addRow(new Object[]{alert.raisedAt(), alert.type(),
                        alert.spaceId() != null ? alert.spaceId() : alert.deviceId() != null ? alert.deviceId() : alert.sessionId(),
                        alert.active() ? "ACTIVE" : "RESOLVED " + alert.resolvedAt(), alert.message()});
            for (var status : data.incidents()) {
                var incident = status.incident();
                model.addRow(new Object[]{incident.at(), incident.type(),
                        incident.spaceId() != null ? incident.spaceId() : incident.sessionId(),
                        (status.cleared() ? "CLEARED" : "OPEN") + (status.fineConfirmed() ? " · Fine " + status.fine() : ""),
                        incident.detail()});
            }
            message.setText(model.getRowCount() + " stored alerts / incidents");
        }, ex -> { refreshing = false; message.setText("Could not load stored alerts: " + ex.getMessage()); });
    }
}
