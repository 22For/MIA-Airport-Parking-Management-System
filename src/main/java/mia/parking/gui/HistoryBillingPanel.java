/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import mia.parking.simulation.TrafficSimulationRuntime;
import java.util.function.BiFunction;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.*;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Operator history and billing views, backed by the existing Core query/command interfaces. */
final class HistoryBillingPanel extends JPanel {
    private record VisitRow(CoreOperationsView.VisitDetails details, SessionView view, List<Payment> payments,
                            String user, OperationsDetailsView.ChargeDetails fee) {}
    private record Data(List<VisitRow> visits, List<CoreOperationsView.InvoiceStatus> invoices, List<String> exitGates) {}
    private final ParkingService service;
    private final CoreOperationsService operations;
    private final Clock clock;
    private final GuiTasks tasks;
    private final BiFunction<UUID, SessionStatus, CompletionStage<SessionView>> continuation;
    private final Runnable refreshViews;
    private final JTextField plate = new JTextField(9), country = new JTextField("US", 3);
    private final JButton read = UiTheme.button("Read exit plate", false);
    private final JTextField fromDate = new JTextField(9), toDate = new JTextField(9), search = new JTextField(12);
    private final JLabel message = new JLabel(" ");
    private final ReadOnlyRows visitsModel = new ReadOnlyRows("Plate", "Bay", "Status", "Balance", "Card paid",
            "Deferred", "Plan", "Registered (UTC)", "Parked (UTC)", "Left bay (UTC)", "Exit (UTC)",
            "User at entry", "Base fee", "Discount", "Plan credit", "Parking total", "Overtime", "Member no.");
    private final JTable visitsTable = table(visitsModel);
    private final JCheckBox showAllColumns = new JCheckBox("Show all columns");
    private List<TableColumn> visitColumns = List.of();
    private final DefaultTableModel paymentsModel = model("Payment ID", "Amount", "Status", "Paid at (UTC)", "Reference");
    private final JTable paymentsTable = table(paymentsModel);
    private final DefaultTableModel invoicesModel = model("Invoice ID", "Member", "Issued (UTC)", "Amount", "Status", "Attempts");
    private final JTable invoicesTable = table(invoicesModel);
    private final JButton payButton = UiTheme.button("1. Pay balance", true);
    private final JButton exitButton = new JButton("2. Authorize exit");
    private final JButton passExitButton = UiTheme.button("3. Simulate exit", false);
    private final JButton settleButton = new JButton("Retry invoice settlement");
    private final JComboBox<String> exitGate = new JComboBox<>();
    private final JLabel fixedExitGate = new JLabel();
    private List<VisitRow> visits = List.of();
    private List<CoreOperationsView.InvoiceStatus> invoices = List.of();
    private boolean refreshing, refreshAgain, commandPending;
    private UUID authorizedSession;
    private final TrafficSimulationRuntime runtime;

    HistoryBillingPanel(ParkingService service, Clock clock, GuiTasks tasks) {
        this(service, clock, tasks, null, () -> {});
    }

    HistoryBillingPanel(ParkingService service, Clock clock, GuiTasks tasks,
            BiFunction<UUID, SessionStatus, CompletionStage<SessionView>> continuation, Runnable refreshViews) {
        this(service, clock, tasks, continuation, refreshViews, null);
    }

    HistoryBillingPanel(ParkingService service, Clock clock, GuiTasks tasks,
            BiFunction<UUID, SessionStatus, CompletionStage<SessionView>> continuation, Runnable refreshViews,
            TrafficSimulationRuntime runtime) {
        super(new BorderLayout(8, 8));
        this.runtime = runtime;
        this.service = service; this.clock = clock; this.tasks = tasks;
        this.continuation = continuation; this.refreshViews = refreshViews;
        operations = service instanceof CoreOperationsService value ? value : null;
        setBorder(new EmptyBorder(10, 10, 10, 10)); setBackground(Color.WHITE);
        JPanel filters = new JPanel(); filters.setLayout(new BoxLayout(filters, BoxLayout.Y_AXIS));
        JPanel dates = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        dates.add(new JLabel("Registration date UTC · from")); dates.add(fromDate);
        dates.add(new JLabel("through")); dates.add(toDate);
        fromDate.setToolTipText("yyyy-MM-dd; blank includes all earlier visits");
        toDate.setToolTipText("yyyy-MM-dd inclusive; blank includes the current simulation time");
        JButton refresh = new JButton("Refresh");
        refresh.addActionListener(e -> refreshData());
        dates.add(refresh); filters.add(dates);
        JPanel searchRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        searchRow.add(new JLabel("Search")); searchRow.add(search);
        var sorter = new TableRowSorter<>(visitsModel); visitsTable.setRowSorter(sorter);
        var users = new JComboBox<>(new String[]{"All users", "Visitor", "Member"});
        for (var category : mia.parking.domain.MemberCategory.values()) users.addItem(UiTheme.human(category));
        var states = new JComboBox<>(new String[]{"All statuses"});
        for (var status : SessionStatus.values()) states.addItem(UiTheme.human(status));
        var fees = new JComboBox<>(new String[]{"All fees", "Outstanding", "Discount", "Monthly coverage",
                "Overtime", "Confirmed fine", "Payment received", "Deferred"});
        Runnable filter = () -> {
            var query = search.getText().trim().toLowerCase(java.util.Locale.ROOT);
            sorter.setRowFilter(new RowFilter<>() {
                @Override public boolean include(Entry<? extends ReadOnlyRows, ? extends Integer> entry) {
                    var row = visits.get(entry.getIdentifier());
                    if (users.getSelectedIndex() == 2 ? row.user().equals("Visitor")
                            : users.getSelectedIndex() > 0 && !row.user().equals(users.getSelectedItem())) return false;
                    if (states.getSelectedIndex() > 0 && !UiTheme.human(row.view().status()).equals(states.getSelectedItem())) return false;
                    var f = row.fee();
                    boolean match = switch (fees.getSelectedIndex()) {
                        case 1 -> row.view().amountDue().signum() > 0;
                        case 2 -> f != null && f.discount().signum() > 0;
                        case 3 -> f != null && f.monthlyCoverage().signum() > 0;
                        case 4 -> f != null && f.overtimePenalty().signum() > 0;
                        case 5 -> f != null && f.confirmedFines().signum() > 0;
                        case 6 -> row.payments().stream().anyMatch(p -> p.status() == PaymentStatus.PAID);
                        case 7 -> row.details().deferredAmount().signum() > 0;
                        default -> true;
                    };
                    if (!match || query.isEmpty()) return match;
                    for (int i = 0; i < entry.getValueCount(); i++)
                        if (entry.getStringValue(i).toLowerCase(java.util.Locale.ROOT).contains(query)) return true;
                    return false;
                }
            });
            updateButtons();
        };
        var facets = new JPanel(new UiTheme.WrapLayout(6, 2));
        for (var combo : java.util.List.of(users, states, fees)) {
            combo.setPreferredSize(new Dimension(205, 34));
            facets.add(combo);
            combo.addActionListener(e -> filter.run());
        }
        var clear = new JButton("Clear filters");
        clear.addActionListener(e -> {
            search.setText("");
            users.setSelectedIndex(0);
            states.setSelectedIndex(0);
            fees.setSelectedIndex(0);
            filter.run();
        });
        facets.add(clear);
        filters.add(facets);
        search.addActionListener(e -> filter.run());
        JButton find = new JButton("Search"); find.addActionListener(e -> search.postActionEvent()); searchRow.add(find);
        showAllColumns.setOpaque(false); showAllColumns.setToolTipText("Show payment totals, plan and all recorded timestamps.");
        showAllColumns.addActionListener(e -> updateVisibleColumns()); searchRow.add(showAllColumns);
        JButton journey = UiTheme.button("Vehicle journey", false);
        journey.addActionListener(e -> {
            var selected = selectedVisit();
            if (selected == null) message.setText("Select a visit to follow its journey.");
            else JourneyMonitor.open(this, service, runtime, tasks, clock, selected.view().sessionId());
        });
        if (operations != null) searchRow.add(journey);
        filters.add(searchRow);
        widths(visitsTable, 165, 100, 125, 105, 105, 105, 75, 165, 165, 165, 155, 172, 95, 95, 105, 115, 100, 200);
        visitColumns = List.copyOf(Collections.list(visitsTable.getColumnModel().getColumns()));
        updateVisibleColumns();
        widths(paymentsTable, 280, 105, 90, 165, 290);
        widths(invoicesTable, 280, 120, 165, 105, 95, 90);
        add(filters, BorderLayout.NORTH);
        JTabbedPane tabs = new JTabbedPane();
        JPanel visitsPage = new JPanel(new BorderLayout(0, 6));
        visitsPage.add(UiTheme.tableScroll(visitsTable, "No visits in this period", "Start a parking session or choose a different date range."));
        JPanel reader = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        reader.add(new JLabel("Exit gate")); reader.add(fixedExitGate); reader.add(exitGate);
        exitGate.setPrototypeDisplayValue("EXIT-0000");
        updateExitGates(runtime == null ? List.of() : runtime.exitGateIds());
        reader.add(new JLabel("Observed plate")); reader.add(plate);
        reader.add(new JLabel("Country")); reader.add(country); reader.add(read);
        read.addActionListener(e -> {
            String gate = (String) exitGate.getSelectedItem(), number = plate.getText().strip(), region = country.getText().strip();
            if (gate == null || commandPending) return;
            commandPending = true; updateButtons();
            tasks.submitAsync(() -> runtime != null && runtime.exitGateIds().contains(gate)
                    ? runtime.scanExit(gate, number, region)
                    : CompletableFuture.completedFuture(service.readExitPlate(gate, number, region)), bill -> {
                for (int i = 0; i < visits.size(); i++) {
                    if (visits.get(i).view().sessionId().equals(bill.sessionId())) {
                        int row = visitsTable.convertRowIndexToView(i);
                        if (row >= 0) visitsTable.setRowSelectionInterval(row, row);
                        break;
                    }
                }
                finish("Plate read at " + gate + ": " + bill.plateNumber() + " · Balance " + money(bill.currency(), bill.amountDue()));
            }, ex -> finish("Exit plate rejected: " + ex.getMessage()));
        });
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        actions.add(payButton); actions.add(exitButton);
        actions.add(passExitButton);
        payButton.setToolTipText("Simulate a card payment for the selected visit's outstanding balance.");
        JButton detail = UiTheme.button("Visit details", false);
        detail.addActionListener(e -> {
            VisitRow selected = selectedVisit();
            if (selected == null) message.setText("Select a visit to view its recorded movement and fee breakdown.");
            else SessionDetailsDialog.open(this, service, tasks, selected.view().sessionId());
        }); actions.add(detail);
        JPanel controls = new JPanel(new BorderLayout());
        controls.add(reader, BorderLayout.NORTH); controls.add(actions, BorderLayout.CENTER);
        JLabel exitNote = new JLabel("<html>Read the plate and settle the balance. Authorize exit opens the gate.<br>Simulate exit checks permission again and records passage. See Visit details for the exit deadline.</html>");
        exitNote.setForeground(UiTheme.MUTED);
        exitNote.setBorder(new EmptyBorder(0, 6, 2, 0)); controls.add(exitNote, BorderLayout.SOUTH);
        visitsPage.add(controls, BorderLayout.SOUTH);
        tabs.addTab("Visits", visitsPage);
        JPanel receipts = new JPanel(new BorderLayout(0, 8));
        receipts.add(new JLabel("Card receipts for the visit selected on the Visits tab."), BorderLayout.NORTH);
        receipts.add(UiTheme.tableScroll(paymentsTable, "No card receipts for this visit", "Select a visit on the Visits tab to see its payments.")); tabs.addTab("Selected card receipts", receipts);
        JPanel invoicePage = new JPanel(new BorderLayout());
        invoicePage.add(UiTheme.tableScroll(invoicesTable, "No member invoices", "Invoices appear here when member charges are settled."));
        JPanel invoiceActions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        invoiceActions.add(settleButton);
        invoiceActions.add(new JLabel("Member invoices include automatic settlement attempts."));
        invoicePage.add(invoiceActions, BorderLayout.SOUTH); tabs.addTab("Member invoices", invoicePage);
        add(tabs, BorderLayout.CENTER); add(message, BorderLayout.SOUTH);
        visitsTable.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) showPayments(); });
        invoicesTable.getSelectionModel().addListSelectionListener(e -> updateButtons());
        exitGate.addActionListener(e -> updateButtons());
        payButton.addActionListener(e -> paySelected());
        exitButton.addActionListener(e -> exitSelected());
        passExitButton.addActionListener(e -> passExitSelected());
        settleButton.addActionListener(e -> settleSelected());
        if (operations == null) message.setText("History and billing are unavailable in preview mode.");
        updateButtons();
    }

    private void updateVisibleColumns() {
        if (visitColumns.isEmpty()) return;
        UUID selected = selectedVisit() == null ? null : selectedVisit().view().sessionId();
        TableColumnModel columns = visitsTable.getColumnModel();
        while (columns.getColumnCount() > 0) columns.removeColumn(columns.getColumn(0));
        int[] order = showAllColumns.isSelected()
                ? new int[]{0,11,17,1,2,12,13,14,16,15,3,4,5,6,7,8,9,10}
                : new int[]{0,11,1,2,12,13,14,15,3,10};
        for (int index : order) columns.addColumn(visitColumns.get(index));
        UiTheme.fitTableColumns(visitsTable);
        if (selected != null) for (int i = 0; i < visits.size(); i++) if (visits.get(i).view().sessionId().equals(selected)) {
            int row = visitsTable.convertRowIndexToView(i);
            if (row >= 0) visitsTable.setRowSelectionInterval(row, row);
        }
    }

    void refreshData() {
        if (operations == null) return;
        if (refreshing) { refreshAgain = true; return; }
        final Instant from, to;
        try {
            from = fromDate.getText().isBlank() ? Instant.MIN : LocalDate.parse(fromDate.getText().trim()).atStartOfDay(ZoneOffset.UTC).toInstant();
            to = toDate.getText().isBlank() ? clock.instant().plusNanos(1)
                    : LocalDate.parse(toDate.getText().trim()).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            if (!to.isAfter(from)) throw new IllegalArgumentException("The end date must follow the start date.");
        } catch (RuntimeException ex) { message.setText("Use valid dates in yyyy-MM-dd format. " + ex.getMessage()); return; }
        refreshing = true; updateButtons();
        tasks.submit(() -> {
            List<VisitRow> rows = new ArrayList<>();
            for (var visit : operations.getVisitHistory(from, to)) {
                UUID id = visit.session().sessionId();
                var detail = operations.getSessionDetails(id);
                var eligibility = detail.membershipAtEntry();
                String user = eligibility != null ? UiTheme.human(eligibility.category())
                        : visit.session().membershipNumber() == null ? "Visitor" : "Member";
                rows.add(new VisitRow(visit, detail.balance(), service.getPayments(id), user,
                        detail.balance().leaveSpaceTime() == null ? null : detail.charge()));
            }
            rows.sort(java.util.Comparator.comparing((VisitRow r) -> r.view().entryTime()).reversed());
            List<CoreOperationsView.InvoiceStatus> bills = new ArrayList<>();
            var members = new TreeSet<String>();
            for (var record : operations.getOperationalRecords())
                if (record instanceof CoreRecord.Invoice invoice) members.add(invoice.membershipNumber());
            for (String member : members) bills.addAll(operations.getInvoices(member));
            List<String> gates = service.getDevices().stream().filter(d -> d.deviceType() == DeviceView.DeviceType.EXIT_SENSOR)
                    .map(DeviceView::locationId).filter(service.getGateIds()::contains).distinct().sorted().toList();
            var availableGates = new TreeSet<>(gates);
            if (runtime != null) availableGates.addAll(runtime.exitGateIds());
            return new Data(List.copyOf(rows), List.copyOf(bills), List.copyOf(availableGates));
        }, data -> {
            refreshing = false;
            UUID selection = selectedVisit() == null ? null : selectedVisit().view().sessionId();
            UUID invoiceSelection = selectedInvoice() == null ? null : selectedInvoice().invoice().id();
            visits = data.visits(); invoices = data.invoices();
            var rows = new java.util.ArrayList<Object[]>(visits.size());
            for (VisitRow row : visits) {
                var session = row.details().session(); var view = row.view();
                BigDecimal paid = row.payments().stream().filter(p -> p.status() == PaymentStatus.PAID)
                        .map(Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
                var fee = row.fee();
                rows.add(new Object[]{view.plateNumber(), view.spaceId(), view.status(),
                        money(view.currency(), view.amountDue()), money(view.currency(), paid),
                        money(view.currency(), row.details().deferredAmount()), Objects.toString(session.selectedTariffOptionId(), "—"),
                        time(view.entryTime()), time(view.parkingStartTime()), time(view.leaveSpaceTime()), time(view.exitTime()),
                        row.user(), fee == null ? "—" : money(fee.currency(), fee.parkingFee()),
                        fee == null ? "—" : money(fee.currency(), fee.discount()),
                        fee == null ? "—" : money(fee.currency(), fee.monthlyCoverage()),
                        fee == null ? "—" : money(fee.currency(), fee.parkingTotal()),
                        fee == null ? "—" : money(fee.currency(), fee.overtimePenalty()),
                        Objects.toString(session.membershipNumber(), "—")});
                if (view.sessionId().equals(authorizedSession) && view.status() == SessionStatus.CLOSED) {
                    message.setText("Physical exit confirmed for " + view.plateNumber() + " at " + time(view.exitTime()) + " UTC.");
                    authorizedSession = null;
                }
            }
            visitsModel.replace(rows);
            invoicesModel.setRowCount(0);
            for (var bill : invoices) {
                var invoice = bill.invoice();
                invoicesModel.addRow(new Object[]{invoice.id(), invoice.membershipNumber(), time(invoice.at()),
                        money(invoice.currency(), invoice.amount()), bill.paid() ? "PAID" : "UNPAID", bill.attempts()});
            }
            updateExitGates(data.exitGates());
            for (int i = 0; i < visits.size(); i++) if (visits.get(i).view().sessionId().equals(selection)) {
                int row = visitsTable.convertRowIndexToView(i);
                if (row >= 0) visitsTable.setRowSelectionInterval(row, row);
            }
            for (int i = 0; i < invoices.size(); i++) if (invoices.get(i).invoice().id().equals(invoiceSelection))
                invoicesTable.setRowSelectionInterval(i, i);
            showPayments(); updateButtons();
            finishRefresh();
        }, ex -> { refreshing = false; message.setText("Could not load history: " + ex.getMessage()); updateButtons(); finishRefresh(); });
    }

    private void finishRefresh() {
        if (refreshAgain) { refreshAgain = false; refreshData(); }
    }

    private VisitRow selectedVisit() {
        int selected = visitsTable.getSelectedRow();
        if (selected < 0) return null;
        int row = visitsTable.convertRowIndexToModel(selected);
        return row < visits.size() ? visits.get(row) : null;
    }
    private CoreOperationsView.InvoiceStatus selectedInvoice() {
        int row = invoicesTable.getSelectedRow();
        return row >= 0 && row < invoices.size() ? invoices.get(row) : null;
    }
    private void showPayments() {
        paymentsModel.setRowCount(0);
        VisitRow row = selectedVisit();
        if (row != null) for (Payment payment : row.payments())
            paymentsModel.addRow(new Object[]{payment.paymentId(), money(payment.currency(), payment.amount()),
                    payment.status(), time(payment.paidAt()), payment.reference()});
        updateButtons();
    }
    private void updateButtons() {
        VisitRow row = selectedVisit();
        boolean canSimulateSelectedGate = runtime == null || runtime.exitGateIds().contains(exitGate.getSelectedItem());
        boolean canPay = row != null && (row.view().status() == SessionStatus.AWAITING_EXIT
                || row.view().status() == SessionStatus.CLOSED || row.view().status() == SessionStatus.CANCELLED);
        boolean matching = runtime == null || row != null
                && runtime.hasExitPlateMatch((String) exitGate.getSelectedItem(), row.view().sessionId());
        read.setEnabled(!commandPending && exitGate.getSelectedItem() != null);
        payButton.setEnabled(!commandPending && canPay && row.view().amountDue().signum() > 0
                && (matching || row.view().status() == SessionStatus.CLOSED));
        exitButton.setEnabled(!commandPending && matching && row != null
                && (row.view().status() == SessionStatus.AWAITING_EXIT || row.view().status() == SessionStatus.CANCELLED)
                && row.view().amountDue().signum() == 0 && exitGate.getSelectedItem() != null);
        passExitButton.setEnabled(!commandPending && matching && continuation != null && canSimulateSelectedGate && row != null
                && canPassExit(row.view(), row.details()));
        passExitButton.setToolTipText(continuation == null ? "Device runtime is not connected."
                : !canSimulateSelectedGate ? "This lane uses its own passage sensor."
                : "Checks approval again and records passage at the selected exit.");
        var invoice = selectedInvoice();
        settleButton.setEnabled(!commandPending && invoice != null && !invoice.paid());
    }

    private void updateExitGates(List<String> gates) {
        var selected = (String) exitGate.getSelectedItem();
        var shownGates = java.util.stream.IntStream.range(0, exitGate.getItemCount())
                .mapToObj(exitGate::getItemAt).toList();
        if (!shownGates.equals(gates)) {
            exitGate.setModel(new DefaultComboBoxModel<>(gates.toArray(String[]::new)));
            if (selected != null && gates.contains(selected)) exitGate.setSelectedItem(selected);
        }
        boolean choose = gates.size() > 1;
        exitGate.setVisible(choose);
        fixedExitGate.setVisible(!choose);
        fixedExitGate.setText(gates.isEmpty() ? "No exit available" : gates.getFirst());
    }
    private static boolean canPassExit(SessionView view, CoreOperationsView.VisitDetails visit) {
        if (view.exitTime() != null || visit.session().exitTime() != null) return false;
        return view.status() == SessionStatus.AWAITING_EXIT
                || (view.status() == SessionStatus.CANCELLED && visit.entrancePassedAt() != null);
    }

    private void passExitSelected() {
        VisitRow row = selectedVisit();
        if (row == null || commandPending || continuation == null || !canPassExit(row.view(), row.details())) return;
        UUID id = row.view().sessionId();
        SessionStatus expected = row.view().status();
        String plate = row.view().plateNumber();
        String gate = (String) exitGate.getSelectedItem();
        commandPending = true; updateButtons();
        message.setText(plate + " · Waiting for device exit confirmation…");
        tasks.submitAsync(() -> {
            // Query fresh persisted movement evidence off the EDT; never invent an arrival or exit.
            var current = operations.getSessionDetails(id);
            if (current.balance().status() != expected || !canPassExit(current.balance(), current.visit()))
                throw new ParkingException(ErrorCode.INVALID_STATE, "Visit changed or no eligible physical exit remains. Refresh and select it again.");
            return runtime == null ? continuation.apply(id, expected) : runtime.passExit(id, expected, gate);
        }, result -> {
            finish(plate + " · Device action completed: " + UiTheme.human(result.status()));
            refreshViews.run();
        }, error -> {
            String detail = error instanceof ParkingException ex ? ex.code() + ": " + ex.getMessage()
                    : error.getClass().getSimpleName() + ": " + error.getMessage();
            finish("<html>" + UiTheme.html(plate + " · " + detail) + "</html>");
            refreshViews.run();
        });
    }
    private void paySelected() {
        VisitRow row = selectedVisit(); if (row == null || commandPending) return;
        String gate = (String) exitGate.getSelectedItem();
        UUID id = row.view().sessionId(), requestId = UUID.randomUUID();
        commandPending = true; updateButtons();
        tasks.submit(() -> {
            var current = service.findSession(id).orElseThrow();
            var request = new PaymentRequest(requestId, id, current.amountDue(), current.currency(), PaymentMethod.CARD);
            return current.status() == SessionStatus.CLOSED ? service.pay(request) : service.payAtExit(request, gate);
        }, result -> finish("Card payment: " + result.status() + " · Remaining " + money(result.currency(), result.remainingDue())),
                ex -> finish("Payment failed: " + ex.getMessage()));
    }
    private void exitSelected() {
        VisitRow row = selectedVisit(); String gate = (String) exitGate.getSelectedItem();
        if (row == null || gate == null || commandPending) return;
        UUID id = row.view().sessionId();
        commandPending = true; updateButtons();
        tasks.submit(() -> {
            service.requestExit(id, gate);
            if (runtime != null) runtime.recordExitAuthorization(id, gate);
            return gate;
        },
                value -> { authorizedSession = id; finish("Exit authorized at " + value + ". Waiting for the physical exit sensor."); },
                ex -> finish("Exit refused: " + ex.getMessage()));
    }
    private void settleSelected() {
        var invoice = selectedInvoice(); if (invoice == null || commandPending) return;
        UUID requestId = UUID.randomUUID();
        commandPending = true; updateButtons();
        tasks.submit(() -> operations.settleInvoice(requestId, invoice.invoice().id()),
                result -> finish(result.approved() ? "Invoice settled." : "Invoice settlement declined; it remains unpaid."),
                ex -> finish("Settlement failed: " + ex.getMessage()));
    }
    private void finish(String text) { commandPending = false; message.setText(text); updateButtons(); refreshData(); }
    private static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) { @Override public boolean isCellEditable(int row, int column) { return false; } };
    }
    private static JTable table(DefaultTableModel model) {
        JTable table = new JTable(model) {
            @Override public String getToolTipText(java.awt.event.MouseEvent event) {
                int row = rowAtPoint(event.getPoint()), column = columnAtPoint(event.getPoint());
                return row < 0 || column < 0 ? null : Objects.toString(getValueAt(row, column), "");
            }
        };
        UiTheme.table(table); table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int i = 0; i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setPreferredWidth(145);
        return table;
    }
    private static void widths(JTable table, int... widths) {
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
    }
    private static String time(Instant at) {
        return at == null ? "—" : DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC).format(at);
    }
    private static String money(Currency currency, BigDecimal amount) { return currency.getCurrencyCode() + " " + amount.toPlainString(); }
}
