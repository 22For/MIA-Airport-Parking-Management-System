/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.BorderLayout;
import java.util.List;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Durable alerts remain visible after restart; transient device messages stay in the live feed. */
final class StoredAlertsPanel extends JPanel {
    private record Data(List<AlertView> alerts, List<CoreOperationsView.IncidentStatus> incidents, List<CoreRecord> records) {}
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
    private final Map<UUID, SecurityReportRequest.Type> reportTypes = new HashMap<>();
    private final JComboBox<String> scope = new JComboBox<>(new String[]{"Active / unresolved", "All records"});
    private final JButton resolve = new JButton("Resolve selected incident / confirm fine");
    private final JLabel resultMessage = new JLabel("Select an incident to review and resolve");
    private IncidentResolutionRequest pendingRequest;
    private UUID requestedIncident;
    private final Runnable onChange;

    private java.time.Clock clock = java.time.Clock.systemUTC();
    void setClock(java.time.Clock clock) { this.clock = clock; }

    StoredAlertsPanel(ParkingService service, GuiTasks tasks) {
        this(service, tasks, () -> {});
    }

    StoredAlertsPanel(ParkingService service, GuiTasks tasks, Runnable onChange) {
        super(new BorderLayout(0, 6)); this.service = service; this.tasks = tasks; this.onChange = onChange;
        UiTheme.table(table); table.setAutoCreateRowSorter(true); table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int i = 0; i < table.getColumnCount(); i++)
            table.getColumnModel().getColumn(i).setPreferredWidth(i == 4 ? 420 : 170);
        Runnable filter = () -> {
            @SuppressWarnings("unchecked") var sorter = (javax.swing.table.TableRowSorter<DefaultTableModel>) table.getRowSorter();
            sorter.setRowFilter(scope.getSelectedIndex() == 1 ? null : RowFilter.regexFilter("^(ACTIVE|OPEN|REVIEW)", 3));
        };
        scope.addActionListener(e -> { filter.run(); updateControls(); }); filter.run();
        JPanel heading = new JPanel(new BorderLayout(12, 0)); heading.add(message); scope.setPreferredSize(new java.awt.Dimension(225, 36)); heading.add(scope, BorderLayout.EAST);
        add(heading, BorderLayout.NORTH); add(UiTheme.tableScroll(table, "No alerts or incidents to display", "New conditions appear here as the simulation runs."));
        JPanel actions = new JPanel(new BorderLayout(8, 8));
        actions.add(resolve, BorderLayout.WEST); actions.add(resultMessage);
        add(actions, BorderLayout.SOUTH);
        table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) updateControls(); });
        updateControls();
        resolve.addActionListener(e -> resolveSelected());
    }
    void refreshData() {
        if (refreshing || commandPending) return;
        refreshing = true;
        tasks.submit(() -> new Data(service.getAlerts(),
                service instanceof CoreOperationsService core ? core.getIncidents() : List.of(),
                service instanceof CoreOperationsService core ? core.getOperationalRecords() : List.of()), data -> {
            refreshing = false;
            UUID selected = requestedIncident == null ? selectedIncidentId() : requestedIncident;
            requestedIncident = null;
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
                        incidentState(status),
                        incident.detail() + (incident.reviewId() == null ? "" : " · Review patrol case " + incident.reviewId())});
            }
            reportTypes.clear();
            for (var record : data.records()) {
                if (record instanceof CoreRecord.SecurityReport report)
                    reportTypes.put(report.incidentId(), report.request().type());
                if (!(record instanceof CoreRecord.Decision decision)) continue;
                rowIncidents.add(null);
                model.addRow(new Object[]{decision.at(), "DECISION · " + decision.action(), decision.incidentId(),
                    "RECORDED · " + decision.fine() + " " + decision.currency(),
                    decision.operator() + ": " + decision.note() + (decision.exitPermitUntil() == null ? "" : " · Permit until " + decision.exitPermitUntil())});
            }
            if (selected != null) for (int i = 0; i < rowIncidents.size(); i++) {
                var status = rowIncidents.get(i);
                if (status != null && status.incident().id().equals(selected)) {
                    int view = table.convertRowIndexToView(i); if (view >= 0) table.setRowSelectionInterval(view, view); break;
                }
            }
            message.setText(model.getRowCount() + " stored alerts / incidents");
            updateControls();
        }, ex -> { refreshing = false; message.setText("Could not load stored alerts: " + ex.getMessage()); });
    }
    private static String incidentState(CoreOperationsView.IncidentStatus status) {
        String state = status.cleared() ? "CLEARED" : "OPEN";
        if (status.exitReviewPending()) return "REVIEW · " + state;
        if (status.fineConfirmed()) return state + " · Fine " + status.fine();
        return status.fineWaived() ? state + " · Fine waived" : state;
    }
    void showIncident(UUID id) {
        requestedIncident = id;
        scope.setSelectedIndex(1);
        refreshData();
    }
    private UUID selectedIncidentId() {
        var status = selectedIncident(); return status == null ? null : status.incident().id();
    }
    private void updateControls() {
        var selected = selectedIncident();
        resolve.setEnabled(!commandPending && service instanceof CoreOperationsService
                && (pendingRequest != null || selected != null));
    }
    private CoreOperationsView.IncidentStatus selectedIncident() {
        int row = table.getSelectedRow();
        if (row < 0) return null;
        int index = table.convertRowIndexToModel(row);
        return index < rowIncidents.size() ? rowIncidents.get(index) : null;
    }
    private void resolveSelected() {
        if (commandPending || !(service instanceof CoreOperationsService core)) return;
        if (pendingRequest == null) {
            var status = selectedIncident();
            if (status == null) { resultMessage.setText("Select an operational incident, not a read-only alert."); return; }
            List<CoreRecord.Action> allowed = new ArrayList<>(); allowed.add(CoreRecord.Action.ACKNOWLEDGE);
            if (!status.cleared()) allowed.add(CoreRecord.Action.CLEAR);
            if (canConfirmFine(status, reportTypes.get(status.incident().id()))) {
                allowed.add(CoreRecord.Action.CONFIRM_FINE);
                allowed.add(CoreRecord.Action.WAIVE_FINE);
            }
            if (status.incident().type() == CoreRecord.IncidentType.NO_SHOW || status.incident().type() == CoreRecord.IncidentType.LATE_EXIT) allowed.add(CoreRecord.Action.EXTEND_EXIT);
            JComboBox<CoreRecord.Action> action = new JComboBox<>(allowed.toArray(CoreRecord.Action[]::new));
            JTextField operator = new JTextField(), note = new JTextField(), expiry = new JTextField();
            var duration = new JComboBox<>(new String[]{"+3 minutes", "+5 minutes", "+10 minutes", "Custom ISO UTC"});
            duration.setEnabled(false);
            expiry.setEnabled(false);
            Runnable toggle = () -> {
                duration.setEnabled(action.getSelectedItem() == CoreRecord.Action.EXTEND_EXIT);
                expiry.setEnabled(duration.isEnabled() && duration.getSelectedIndex() == 3);
            };
            action.addActionListener(e -> toggle.run());
            duration.addActionListener(e -> toggle.run());
            Object[] fields = {"Incident: " + status.incident().type() + " / " + status.incident().id(),
                "Decision (fine amount is determined by Core configuration)",action,"Operator",operator,
                "Reason",note,"EXTEND_EXIT from simulation time at confirmation",duration,"Custom expiry (ISO UTC)",expiry};
            if (JOptionPane.showConfirmDialog(this,fields,"Confirm incident decision",JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            try {
                CoreRecord.Action chosen = (CoreRecord.Action) action.getSelectedItem();
                pendingRequest = new IncidentResolutionRequest(UUID.randomUUID(),status.incident().id(),status.version(),chosen,
                    operator.getText().strip(),note.getText().strip(),chosen == CoreRecord.Action.EXTEND_EXIT ? switch (duration.getSelectedIndex()) {
                        case 0 -> clock.instant().plusSeconds(180);
                        case 1 -> clock.instant().plusSeconds(300);
                        case 2 -> clock.instant().plusSeconds(600);
                        default -> Instant.parse(expiry.getText().strip());
                    } : null);
            } catch (RuntimeException ex) { resultMessage.setText(ex.getMessage()); return; }
        }
        submitResolution(pendingRequest);
    }
    static boolean canConfirmFine(CoreOperationsView.IncidentStatus status, SecurityReportRequest.Type reportType) {
        if (status.departed() || status.fineConfirmed() || status.fineWaived()
                || status.incident().reviewId() != null || status.incident().sessionId() == null) return false;
        return switch (status.incident().type()) {
            case WRONG_BAY, ACCESSIBILITY_MISUSE, LATE_EXIT -> true;
            case SECURITY_REPORT -> reportType != null && reportType != SecurityReportRequest.Type.GENERAL;
            default -> false;
        };
    }
    void submitResolution(IncidentResolutionRequest request) {
        if (commandPending || !(service instanceof CoreOperationsService core)) return;
        pendingRequest = request; commandPending = true; resolve.setEnabled(false);
        tasks.submit(() -> core.resolveIncident(request), decision -> {
            commandPending = false; pendingRequest = null; updateControls();
            resultMessage.setText(decision.action() + " · Fine " + decision.fine() + " " + decision.currency() + " · " + decision.note());
            refreshData();
            onChange.run();
        }, ex -> {
            commandPending = false;
            if (ex instanceof ParkingException) pendingRequest = null;
            updateControls();
            resultMessage.setText((pendingRequest == null ? "Rejected: " : "Outcome unknown; retry same request: ") + ex.getMessage());
            refreshData();
        });
    }
}
