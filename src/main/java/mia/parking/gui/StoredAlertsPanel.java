/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.BorderLayout;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.time.Instant;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Durable alerts remain visible after restart; transient device messages stay in the live feed. */
final class StoredAlertsPanel extends JPanel {
    private record Data(List<AlertView> alerts, List<CoreOperationsView.IncidentStatus> incidents, List<CoreRecord.Decision> decisions) {}
    private final ParkingService service;
    private final GuiTasks tasks;
    private final DefaultTableModel model = new DefaultTableModel(
            new String[]{"Raised (UTC)", "Type", "Location / session", "State", "Details"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JLabel message = new JLabel("Stored alerts and operational incidents");
    private boolean refreshing;
    private boolean commandPending;
    private final JTable table = new JTable(model);
    private final List<CoreOperationsView.IncidentStatus> rowIncidents = new ArrayList<>();
    private final JButton resolve = new JButton("Resolve selected incident / confirm fine");
    private final JLabel resultMessage = new JLabel("Select an incident to submit a Core decision");
    private IncidentResolutionRequest pendingRequest;

    StoredAlertsPanel(ParkingService service, GuiTasks tasks) {
        super(new BorderLayout(0, 6)); this.service = service; this.tasks = tasks;
        table.setRowHeight(28); table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int i = 0; i < table.getColumnCount(); i++)
            table.getColumnModel().getColumn(i).setPreferredWidth(i == 4 ? 420 : 170);
        add(message, BorderLayout.NORTH); add(new JScrollPane(table));
        JPanel actions = new JPanel(new BorderLayout(8, 8));
        actions.add(resolve, BorderLayout.WEST); actions.add(resultMessage);
        add(actions, BorderLayout.SOUTH);
        resolve.setEnabled(service instanceof CoreOperationsService);
        resolve.addActionListener(e -> resolveSelected());
    }
    void refreshData() {
        if (refreshing || commandPending) return;
        refreshing = true;
        tasks.submit(() -> new Data(service.getAlerts(),
                service instanceof CoreOperationsService core ? core.getIncidents() : List.of(),
                service instanceof CoreOperationsService core ? core.getOperationalRecords().stream()
                    .filter(CoreRecord.Decision.class::isInstance).map(CoreRecord.Decision.class::cast).toList() : List.of()), data -> {
            refreshing = false;
            UUID selected = selectedIncidentId();
            model.setRowCount(0); rowIncidents.clear();
            for (var alert : data.alerts()) {
                rowIncidents.add(null);
                model.addRow(new Object[]{alert.raisedAt(), alert.type(),
                        alert.spaceId() != null ? alert.spaceId() : alert.deviceId() != null ? alert.deviceId() : alert.sessionId(),
                        alert.active() ? "ACTIVE" : "RESOLVED " + alert.resolvedAt(), alert.message()});
            }
            for (var status : data.incidents()) {
                rowIncidents.add(status);
                var incident = status.incident();
                model.addRow(new Object[]{incident.at(), incident.type(),
                        incident.spaceId() != null ? incident.spaceId() : incident.sessionId(),
                        (status.cleared() ? "CLEARED" : "OPEN") + (status.fineConfirmed() ? " · Fine " + status.fine() : ""),
                        incident.detail()});
            }
            for (var decision : data.decisions()) {
                rowIncidents.add(null);
                model.addRow(new Object[]{decision.at(), "DECISION · " + decision.action(), decision.incidentId(),
                    "RECORDED · " + decision.fine() + " " + decision.currency(),
                    decision.operator() + ": " + decision.note() + (decision.exitPermitUntil() == null ? "" : " · Permit until " + decision.exitPermitUntil())});
            }
            if (selected != null) for (int i = 0; i < rowIncidents.size(); i++) {
                var status = rowIncidents.get(i);
                if (status != null && status.incident().id().equals(selected)) {
                    int view = table.convertRowIndexToView(i); table.setRowSelectionInterval(view, view); break;
                }
            }
            message.setText(model.getRowCount() + " stored alerts / incidents");
        }, ex -> { refreshing = false; message.setText("Could not load stored alerts: " + ex.getMessage()); });
    }
    private UUID selectedIncidentId() {
        var status = selectedIncident(); return status == null ? null : status.incident().id();
    }
    private CoreOperationsView.IncidentStatus selectedIncident() {
        int row = table.getSelectedRow();
        return row < 0 ? null : rowIncidents.get(table.convertRowIndexToModel(row));
    }
    private void resolveSelected() {
        if (commandPending || !(service instanceof CoreOperationsService core)) return;
        if (pendingRequest == null) {
            var status = selectedIncident();
            if (status == null) { resultMessage.setText("Select an operational incident, not a read-only alert."); return; }
            JComboBox<CoreRecord.Action> action = new JComboBox<>(CoreRecord.Action.values());
            JTextField operator = new JTextField(), note = new JTextField(), expiry = new JTextField();
            Object[] fields = {"Incident: " + status.incident().type() + " / " + status.incident().id(),
                "Decision (fine amount is determined by Core configuration)",action,"Operator",operator,
                "Reason",note,"EXTEND_EXIT only: permit expiry (ISO UTC)",expiry};
            if (JOptionPane.showConfirmDialog(this,fields,"Confirm incident decision",JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            try {
                CoreRecord.Action chosen = (CoreRecord.Action) action.getSelectedItem();
                pendingRequest = new IncidentResolutionRequest(UUID.randomUUID(),status.incident().id(),status.version(),chosen,
                    operator.getText().strip(),note.getText().strip(),chosen == CoreRecord.Action.EXTEND_EXIT ? Instant.parse(expiry.getText().strip()) : null);
            } catch (RuntimeException ex) { resultMessage.setText(ex.getMessage()); return; }
        }
        submitResolution(pendingRequest);
    }
    void submitResolution(IncidentResolutionRequest request) {
        if (commandPending || !(service instanceof CoreOperationsService core)) return;
        pendingRequest = request; commandPending = true; resolve.setEnabled(false);
        tasks.submit(() -> core.resolveIncident(request), decision -> {
            commandPending = false; pendingRequest = null; resolve.setEnabled(true);
            resultMessage.setText(decision.action() + " · Fine " + decision.fine() + " " + decision.currency() + " · " + decision.note());
            refreshData();
        }, ex -> {
            commandPending = false; resolve.setEnabled(true);
            if (ex instanceof ParkingException) pendingRequest = null;
            resultMessage.setText((pendingRequest == null ? "Rejected: " : "Outcome unknown; retry same request: ") + ex.getMessage());
            refreshData();
        });
    }
}
