/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.domain.ErrorCode;
import mia.parking.domain.Hall;
import mia.parking.dto.FlightScheduleUpdateRequest;
import mia.parking.dto.FlightScheduleView;
import mia.parking.dto.FlightView;
import mia.parking.service.CoreOperationsService;
import mia.parking.service.ParkingException;
import mia.parking.service.ParkingService;

final class FlightTimetablePanel extends JPanel {
    private final CoreOperationsService core;
    private final GuiTasks tasks;
    private final Runnable onPublish;
    private final JTextField number = new JTextField(8);
    private final JTextField airline = new JTextField(12);
    private final JComboBox<Hall> hall;
    private final JComboBox<String> direction = new JComboBox<>(new String[]{"Departure", "Arrival"});
    private final UtcDateTimePicker scheduled;
    private final JTextField operator = new JTextField(12);
    private final JTextField reason = new JTextField(18);
    private final JButton add = UiTheme.button("Add flight", false);
    private final JButton replace = UiTheme.button("Update selected", false);
    private final JButton remove = UiTheme.button("Remove selected", false);
    private final JButton importJson = UiTheme.button("Import JSON…", false);
    private final JButton publish = UiTheme.button("Publish timetable", true);
    private final JButton reload = UiTheme.button("Reload published", false);
    private final JButton showPublished = UiTheme.button("View published", false);
    private final JLabel version = new JLabel("Loading timetable");
    private final JLabel message = new JLabel("Edits stay in the draft until published.");
    private final DefaultTableModel model = new DefaultTableModel(new String[]{
            "Flight", "Airline", "Hall", "Direction", "Scheduled (UTC)"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = new JTable(model);
    private final List<FlightView> draft = new ArrayList<>();
    private FlightScheduleView baseline;
    private FlightScheduleView published;
    private FlightScheduleUpdateRequest pending;
    private boolean loading;
    private boolean busy;

    FlightTimetablePanel(ParkingService parking, List<Hall> halls, GuiTasks tasks, Clock clock, Runnable onPublish) {
        super(new BorderLayout(0, 10));
        core = parking instanceof CoreOperationsService operations ? operations : null;
        this.tasks = tasks;
        this.onPublish = onPublish;
        hall = new JComboBox<>(halls.toArray(Hall[]::new));
        scheduled = new UtcDateTimePicker("Scheduled time (UTC)", clock.instant());
        var fields = new JPanel(new GridLayout(0, 2, 8, 5));
        fields.add(new JLabel("Flight number")); fields.add(number);
        fields.add(new JLabel("Airline")); fields.add(airline);
        fields.add(new JLabel("Hall")); fields.add(hall);
        fields.add(new JLabel("Direction")); fields.add(direction);
        var draftActions = new JPanel(new UiTheme.WrapLayout(8, 4));
        draftActions.add(add); draftActions.add(replace); draftActions.add(remove); draftActions.add(importJson); draftActions.add(version);
        var heading = new JPanel(new BorderLayout(0, 6));
        heading.add(fields, BorderLayout.NORTH); heading.add(scheduled);
        heading.add(draftActions, BorderLayout.SOUTH);
        add(heading, BorderLayout.NORTH);

        UiTheme.table(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        add(UiTheme.tableScroll(table, "No flights in the draft", "An empty timetable can be published."));
        var buttons = new JPanel(new UiTheme.WrapLayout(8, 4));
        buttons.add(new JLabel("Operator")); buttons.add(operator);
        buttons.add(new JLabel("Reason")); buttons.add(reason);
        buttons.add(publish); buttons.add(reload); buttons.add(showPublished); buttons.add(message);
        add(buttons, BorderLayout.SOUTH);

        table.getSelectionModel().addListSelectionListener(e -> {
            int row = table.getSelectedRow();
            if (row >= 0 && row < draft.size()) {
                FlightView value = draft.get(row);
                number.setText(value.flightNumber()); airline.setText(value.airline()); hall.setSelectedItem(value.hall());
                direction.setSelectedIndex(value.departure() ? 0 : 1); scheduled.setInstant(value.scheduledAt());
            }
            updateControls();
        });
        add.addActionListener(e -> edit(-1));
        replace.addActionListener(e -> edit(table.getSelectedRow()));
        remove.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row >= 0) { draft.remove(row); render(); }
        });
        importJson.addActionListener(e -> {
            var file = DeploymentImport.pick(this, "Import flight timetable");
            if (file == null) return;
            var hallsInUse = new ArrayList<Hall>();
            for (int i = 0; i < hall.getItemCount(); i++) hallsInUse.add(hall.getItemAt(i));
            busy = true;
            updateControls();
            tasks.submit(() -> readFlights(file, hallsInUse), flights -> {
                busy = false;
                updateControls();
                if (JOptionPane.showConfirmDialog(this, "Replace " + draft.size() + " draft flights with "
                        + flights.size() + " imported flights? The published timetable stays in use until you publish.",
                        "Replace flight draft", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
                draft.clear();
                draft.addAll(flights);
                render();
                message.setText("Imported " + flights.size() + " flights. Review the draft before publishing.");
            }, ex -> {
                busy = false;
                updateControls();
                JOptionPane.showMessageDialog(this, ScenarioEditor.message(ex.getMessage()), "Import rejected", JOptionPane.ERROR_MESSAGE);
            });
        });
        publish.addActionListener(e -> publish());
        reload.addActionListener(e -> {
            if (!dirty() || JOptionPane.showConfirmDialog(this, "Discard this draft and load the published timetable?",
                    "Reload timetable", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) load(true);
        });
        showPublished.addActionListener(e -> {
            var text = new JTextArea(16, 65);
            text.setEditable(false);
            for (var flight : published.flights())
                text.append(flight.flightNumber() + "  " + flight.airline() + "  " + flight.hall() + "  "
                        + (flight.departure() ? "Departure" : "Arrival") + "  " + flight.scheduledAt() + "\n");
            JOptionPane.showMessageDialog(this, new JScrollPane(text), "Published timetable v" + published.version(),
                    JOptionPane.PLAIN_MESSAGE);
        });
        if (core == null) version.setText("Timetable management requires an operational Core.");
        updateControls();
    }

    static List<FlightView> readFlights(java.nio.file.Path file, List<Hall> halls) throws java.io.IOException {
        if (java.nio.file.Files.size(file) > 2_000_000) throw new IllegalArgumentException("Flight file exceeds 2 MB");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        var flights = mapper.readValue(file.toFile(), FlightView[].class);
        if (flights == null || flights.length == 0) throw new IllegalArgumentException("Provide a non-empty JSON array of flights");
        var numbers = new java.util.HashSet<String>();
        for (var flight : flights) {
            if (flight == null || !halls.contains(flight.hall())) throw new IllegalArgumentException("Missing flight or unknown hall");
            if (!numbers.add(flight.flightNumber())) throw new IllegalArgumentException("Duplicate flight " + flight.flightNumber());
        }
        return List.of(flights);
    }

    void refreshData() { load(!dirty()); }

    private void load(boolean replaceDraft) {
        if (core == null || loading || busy || pending != null) return;
        loading = true;
        updateControls();
        tasks.submit(core::getFlightSchedule, view -> {
            loading = false;
            published = view;
            if (replaceDraft || baseline == null) {
                baseline = view;
                draft.clear();
                draft.addAll(view.flights());
                render();
            }
            showVersion();
            updateControls();
        }, ex -> {
            loading = false;
            message.setText("Could not load timetable. " + ex.getMessage());
            updateControls();
        });
    }

    private void edit(int row) {
        try {
            var entry = new FlightView(number.getText().strip(), airline.getText().strip(),
                    (Hall) hall.getSelectedItem(), scheduled.getInstant(), direction.getSelectedIndex() == 0);
            for (int index = 0; index < draft.size(); index++) {
                if (index != row && draft.get(index).flightNumber().equals(entry.flightNumber()))
                    throw new IllegalArgumentException("That flight number already exists in the draft.");
            }
            if (row < 0) draft.add(entry); else draft.set(row, entry);
            render();
            message.setText("Draft updated.");
        } catch (RuntimeException ex) {
            message.setText(ex.getMessage());
        }
    }

    private void publish() {
        if (busy || loading || (pending == null && (!dirty() || stale()))) return;
        if (pending == null) {
            try {
                pending = new FlightScheduleUpdateRequest(UUID.randomUUID(), baseline.version(), draft,
                        operator.getText(), reason.getText());
            } catch (IllegalArgumentException ex) {
                message.setText(ex.getMessage());
                return;
            }
        }
        var request = pending;
        busy = true;
        updateControls();
        tasks.submit(() -> core.updateFlightSchedule(request), result -> {
            busy = false;
            pending = null;
            baseline = result;
            published = result;
            message.setText("Published version " + result.version() + ".");
            render();
            load(true);
            onPublish.run();
        }, ex -> {
            busy = false;
            if (ex instanceof ParkingException || ex instanceof UnsupportedOperationException) pending = null;
            if (ex instanceof ParkingException failure && failure.code() == ErrorCode.INVALID_STATE) {
                message.setText("Version conflict. Review the published timetable and reconcile your draft.");
                load(false);
            } else {
                message.setText((pending == null ? "Publication rejected. " : "Retry will use the same request. ") + ex.getMessage());
            }
            updateControls();
        });
    }

    private boolean dirty() { return baseline != null && !draft.equals(baseline.flights()); }
    private boolean stale() { return baseline != null && published != null && baseline.version() != published.version(); }

    private void render() {
        model.setRowCount(0);
        for (var flight : draft) model.addRow(new Object[]{flight.flightNumber(), flight.airline(),
                flight.hall(), flight.departure() ? "Departure" : "Arrival", flight.scheduledAt()});
        showVersion();
        updateControls();
    }

    private void showVersion() {
        version.setText("Published v" + published.version() + (dirty() ? " · draft based on v" + baseline.version() : "")
                + (stale() ? " · review required" : ""));
    }

    private void updateControls() {
        boolean idle = core != null && !busy && !loading;
        boolean edit = idle && baseline != null && pending == null;
        boolean selected = table.getSelectedRow() >= 0;
        for (var input : List.of(number, airline, hall, direction, scheduled, operator, reason)) input.setEnabled(edit);
        importJson.setEnabled(edit);
        add.setEnabled(edit); replace.setEnabled(edit && selected); remove.setEnabled(edit && selected);
        publish.setText(pending == null ? "Publish timetable" : "Retry same publication");
        publish.setEnabled(idle && (pending != null || dirty() && !stale()));
        reload.setEnabled(idle && pending == null);
        showPublished.setEnabled(published != null);
    }
}
