/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.dto.CoreRecord;
import mia.parking.service.CoreOperationsService;
import mia.parking.simulation.TrafficSimulationRuntime.RunEvidence;

/** Current balances by automatic admission attempt, plus airport events within the run's journal bounds. */
final class RunComparison {
    record Data(List<Object[]> fees, List<Object[]> outcomes, List<Object[]> capacity, List<String> events) {}

    static Data read(CoreOperationsService core, RunEvidence run) {
        var data = new Data(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        var plates = new HashMap<UUID,String>();
        for (var a : run.attempts()) {
            String label = Objects.toString(a.label(), "Automatic");
            if (a.id() == null) {
                data.outcomes.add(new Object[]{a.plate(), "Refused", label, "—", "—", "—", a.refusal()});
                continue;
            }
            plates.put(a.id(), a.plate());
            var d = core.getSessionDetails(a.id());
            var s = d.visit().session();
            var f = s.leaveSpaceTime() == null ? null : d.charge();
            var who = d.membershipAtEntry() == null ? "Visitor" : UiTheme.human(d.membershipAtEntry().category());
            String needs = s.chargingRequired() ? (s.accessibilityRequired() ? "Both" : "Charging")
                    : s.accessibilityRequired() ? "Accessible" : "Standard";
            String action = !d.openIncidents().isEmpty() ? "Review in Alerts & Incidents before release"
                    : d.balance().amountDue().signum() > 0 ? "Check outstanding balance in Visits"
                    : switch (s.status()) {
                        case CANCELLED -> "Check arrival deadline and incident history";
                        case CLOSED -> "Exit recorded";
                        case AWAITING_EXIT -> "Check deadline and exit authorization in Visits";
                        default -> "Follow in Simulation Center";
                    };
            data.outcomes.add(new Object[]{a.plate(), UiTheme.human(s.status()), label, needs, s.spaceId(),
                    s.selectedTariffOptionId(), action + (d.activeAlerts().isEmpty() ? "" : "   " + d.activeAlerts().stream().map(x -> x.type().name()).toList())});
            data.fees.add(new Object[]{a.plate(), who, UiTheme.human(s.vehicle().kind()), f == null ? null : f.parkingTotal(),
                    f == null ? null : f.parkingFee(), f == null ? null : f.discount(), f == null ? null : f.monthlyCoverage(),
                    f == null ? null : f.overtimePenalty(), d.balance().currency(), d.balance().amountDue(),
                    f == null ? null : f.confirmedFines(), f == null ? null : f.directPayments(),
                    f == null ? null : f.deferredAmount(), f == null ? null : f.settlementCredit(),
                    s.leaveSpaceTime() == null || s.parkingStartTime() == null ? null :
                            java.time.Duration.between(s.parkingStartTime(), s.leaveSpaceTime()).toSeconds()});
        }
        for (var record : core.getOperationalRecords()) {
            if (record.sequence() <= run.after() || record.sequence() > run.through()) continue;
            if (record instanceof CoreRecord.ZoneChange z)
                data.capacity.add(new Object[]{z.at(), z.zoneId(), z.occupiedBasis() ? "Occupied" : "Committed",
                        z.capacity(), z.occupied(), z.committed(), z.total()});
            if (record instanceof CoreRecord.Incident i && plates.containsKey(i.sessionId()))
                data.events.add(i.at() + "   " + plates.get(i.sessionId()) + "   " + i.type() + "   " + i.detail());
            if (record instanceof CoreRecord.SecurityReport r && plates.containsKey(r.request().sessionId()))
                data.events.add(r.at() + "   " + plates.get(r.request().sessionId()) + "   Patrol Reports   " + r.request().note());
        }
        data.events.addAll(run.devices());
        return data;
    }

    static void show(Component owner, Data data) {
        show(owner, data, "Latest automatic run");
    }

    static void show(Component owner, Data data, String source) {
        var tabs = new JTabbedPane();
        tabs.addTab("Charges · " + data.fees.size(), grid(data.fees, new int[]{140,180,110,90,85,85,85,85,70,85,85,95,95,100,100},
                "Plate","User","Vehicle","Parking","Base","Discount","Monthly","Overtime","CCY","Due","Fines","Paid","Deferred","Settlement","Parked (s)"));
        tabs.addTab("Outcomes · " + data.outcomes.size(), grid(data.outcomes, new int[]{145,130,245,115,115,95,480},
                "Plate","Status","Case","Needs","Bay","Tariff","Next step / reason"));
        tabs.addTab("Zone changes · " + data.capacity.size(), grid(data.capacity, new int[]{270,85,140,145,105,110,80},
                "Time (UTC)","Zone","Basis","State","Occupied","Committed","Total"));
        var events = new JTextArea(data.events.isEmpty() ? "No linked incidents, patrol reports or scheduled device changes."
                : String.join("\n\n", data.events));
        events.setEditable(false);
        events.setLineWrap(true);
        events.setWrapStyleWord(true);
        events.setCaretPosition(0);
        tabs.addTab("Incidents & devices", new JScrollPane(events));
        var panel = new JPanel(new BorderLayout(0, 8));
        panel.add(new JLabel("<html>" + source + " · current balances at opening. Blank charges are not finalized. Refusals appear in Outcomes.<br>"
                + "Parking = base − discount − monthly coverage + overtime. Fines are separate. Zone changes include all airport activity during the run.</html>"), BorderLayout.NORTH);
        panel.add(tabs);
        var screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        panel.setPreferredSize(new Dimension(Math.min(1250, screen.width - 140), Math.min(590, screen.height - 200)));
        JOptionPane.showMessageDialog(owner, panel, "Compare results", JOptionPane.PLAIN_MESSAGE);
    }

    static JComponent grid(List<Object[]> rows, int[] widths, String... headers) {
        var model = new DefaultTableModel(rows.toArray(Object[][]::new), headers) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
            @Override public Class<?> getColumnClass(int col) {
                for (var row : rows) if (row[col] instanceof Number n) return n.getClass();
                return Object.class;
            }
        };
        var table = new JTable(model);
        UiTheme.table(table);
        // Keep the Number classes for numeric sorting, but share the text renderer's left inset.
        table.setDefaultRenderer(Number.class, table.getDefaultRenderer(Object.class));
        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        var metrics = table.getFontMetrics(table.getTableHeader().getFont().deriveFont(Font.BOLD, 14f));
        for (int i = 0; i < widths.length; i++) {
            int width = Math.max(widths[i], metrics.stringWidth(headers[i]) + 38);
            for (var row : rows) width = Math.max(width, Math.min(500,
                    table.getFontMetrics(table.getFont()).stringWidth(Objects.toString(row[i], "")) + 24));
            table.getColumnModel().getColumn(i).setPreferredWidth(width);
        }
        var detail = new JTextArea(3, 36);
        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        table.getSelectionModel().addListSelectionListener(e -> {
            int index = table.getSelectedRow();
            if (index < 0) return;
            var line = new StringJoiner("    ·    ");
            for (int i = 0; i < headers.length; i++)
                line.add(headers[i] + "  " + Objects.toString(model.getValueAt(table.convertRowIndexToModel(index), i), "—"));
            detail.setText(line.toString());
            detail.setCaretPosition(0);
        });
        var panel = new JPanel(new BorderLayout());
        panel.add(UiTheme.tableScroll(table, "No matching records", "Only actual events in this run appear here."));
        panel.add(new JScrollPane(detail), BorderLayout.SOUTH);
        if (!rows.isEmpty()) table.setRowSelectionInterval(0, 0);
        return panel;
    }
}
