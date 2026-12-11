/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.dto.CoreRecord;
import mia.parking.dto.SecurityReportRequest;
import mia.parking.service.CoreOperationsService;
import mia.parking.service.ParkingException;
import mia.parking.service.ParkingService;

final class PatrolReportsPanel extends JPanel {
    private record VisitChoice(UUID id, String label) {
        @Override public String toString() { return label; }
    }
    private record Data(List<VisitChoice> visits, List<CoreRecord.SecurityReport> reports) {}
    private record Result(UUID incidentId, boolean created) {}

    private final CoreOperationsService core;
    private final GuiTasks tasks;
    private final Clock clock;
    private final Consumer<UUID> inspectIncident;
    private final JTextField officer = new JTextField(12);
    private final JTextField bay = new JTextField(12);
    private final JTextField note = new JTextField(20);
    private final JComboBox<VisitChoice> visit = new JComboBox<>();
    private final JComboBox<SecurityReportRequest.Type> type = new JComboBox<>(SecurityReportRequest.Type.values());
    private final UtcDateTimePicker observed;
    private final JButton submit = UiTheme.button("Record observation", true);
    private final JButton open = UiTheme.button("Open linked incident", false);
    private final JLabel message = new JLabel("Select a visit or enter an observed bay ID.");
    private final DefaultTableModel model = new DefaultTableModel(new String[]{
            "Observed (UTC)", "Officer", "Type", "Visit", "Bay", "Observation"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = new JTable(model);
    private List<CoreRecord.SecurityReport> rows = List.of();
    private SecurityReportRequest pending;
    private boolean loading;
    private boolean busy;

    PatrolReportsPanel(ParkingService parking, GuiTasks tasks, Clock clock, Consumer<UUID> inspectIncident) {
        super(new BorderLayout(0, 12));
        this.core = parking instanceof CoreOperationsService operations ? operations : null;
        this.tasks = tasks;
        this.clock = clock;
        this.inspectIncident = inspectIncident;
        observed = new UtcDateTimePicker("Observed time (UTC)", clock.instant());
        visit.addItem(new VisitChoice(null, "No visit selected"));

        var form = new JPanel(new GridLayout(0, 2, 8, 5));
        form.add(new JLabel("Officer")); form.add(officer);
        form.add(new JLabel("Visit")); form.add(visit);
        form.add(new JLabel("Observed bay")); form.add(bay);
        form.add(new JLabel("Observation type")); form.add(type);
        form.add(new JLabel("Observation")); form.add(note);
        var fields = new JPanel(new BorderLayout(0, 6));
        fields.add(form); fields.add(observed, BorderLayout.SOUTH);
        add(fields, BorderLayout.NORTH);
        UiTheme.table(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        add(UiTheme.tableScroll(table, "No patrol reports", "Recorded human observations appear here."));
        var commands = new JPanel(new UiTheme.WrapLayout(8, 4));
        JButton reload = UiTheme.button("Refresh reports", false);
        commands.add(submit); commands.add(reload); commands.add(open); commands.add(message);
        add(commands, BorderLayout.SOUTH);

        submit.addActionListener(e -> record());
        reload.addActionListener(e -> refreshData());
        open.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row >= 0) inspectIncident.accept(rows.get(table.convertRowIndexToModel(row)).incidentId());
        });
        table.getSelectionModel().addListSelectionListener(e -> updateControls());
        if (core == null) message.setText("Patrol reports require an operational Core.");
        reload.setEnabled(core != null);
        updateControls();
    }

    void refreshData() {
        if (core == null || busy || loading) return;
        loading = true;
        updateControls();
        tasks.submit(() -> new Data(
                core.getVisitHistory(Instant.MIN, clock.instant().plusNanos(1)).reversed().stream()
                        .map(v -> new VisitChoice(v.session().sessionId(), v.session().vehicle().plateNumber()
                                + " · " + v.session().spaceId() + " · " + UiTheme.human(v.session().status()))).toList(),
                core.getSecurityReports().reversed()), data -> {
            loading = false;
            var selected = (VisitChoice) visit.getSelectedItem();
            visit.removeAllItems();
            visit.addItem(new VisitChoice(null, "No visit selected"));
            for (var option : data.visits()) {
                visit.addItem(option);
                if (selected != null && option.id().equals(selected.id())) visit.setSelectedItem(option);
            }
            rows = data.reports();
            model.setRowCount(0);
            for (var report : rows) {
                var request = report.request();
                model.addRow(new Object[]{request.observedAt(), request.operator(), UiTheme.human(request.type()),
                        request.sessionId(), request.spaceId(), request.note()});
            }
            updateControls();
        }, ex -> {
            loading = false;
            message.setText("Could not load patrol reports. " + ex.getMessage());
            updateControls();
        });
    }

    private void record() {
        if (core == null || busy || loading) return;
        if (pending == null) {
            try {
                var selected = (VisitChoice) visit.getSelectedItem();
                pending = new SecurityReportRequest(UUID.randomUUID(), observed.getInstant(), officer.getText(),
                        selected == null ? null : selected.id(), bay.getText().isBlank() ? null : bay.getText(),
                        (SecurityReportRequest.Type) type.getSelectedItem(), note.getText());
            } catch (IllegalArgumentException ex) {
                message.setText(ex.getMessage());
                return;
            }
        }
        var request = pending;
        busy = true;
        updateControls();
        tasks.submit(() -> {
            var replay = core.getSecurityReports().stream().filter(value -> {
                var previous = value.request();
                return previous.equals(new SecurityReportRequest(previous.requestId(), request.observedAt(),
                        request.operator(), request.sessionId(), request.spaceId(), request.type(), request.note()));
            }).findFirst();
            if (replay.isPresent()) return new Result(replay.get().incidentId(), false);
            if (request.type() != SecurityReportRequest.Type.GENERAL) {
                var expected = CoreRecord.IncidentType.valueOf(request.type().name());
                var existing = core.getIncidents().stream().filter(status -> !status.cleared()
                        && status.incident().type() == expected
                        && Objects.equals(status.incident().sessionId(), request.sessionId())
                        && Objects.equals(status.incident().spaceId(), request.spaceId())).findFirst();
                if (existing.isPresent()) return new Result(existing.get().incident().id(), false);
            }
            return new Result(core.reportSecurityObservation(request).incidentId(), true);
        }, result -> {
            busy = false;
            pending = null;
            if (result.created()) note.setText("");
            message.setText(result.created() ? "Observation recorded." : "Opened the existing incident.");
            refreshData();
            updateControls();
            inspectIncident.accept(result.incidentId());
        }, ex -> {
            busy = false;
            if (ex instanceof ParkingException || ex instanceof UnsupportedOperationException) pending = null;
            message.setText((pending == null ? "Report rejected. " : "Retry will use the same report. ") + ex.getMessage());
            updateControls();
        });
    }

    private void updateControls() {
        boolean editable = core != null && !busy && !loading && pending == null;
        for (var input : List.of(officer, visit, bay, type, note, observed)) input.setEnabled(editable);
        submit.setText(pending == null ? "Record observation" : "Retry same observation");
        submit.setEnabled(core != null && !busy && !loading);
        open.setEnabled(!busy && table.getSelectedRow() >= 0);
    }
}
