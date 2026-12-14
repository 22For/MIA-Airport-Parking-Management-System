/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.nio.file.Path;
import java.time.*;
import java.util.UUID;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.core.EntryParkingService;
import mia.parking.core.SimulationClock;
import mia.parking.domain.*;
import mia.parking.dto.*;

/** A separate memory-only deployment. Never seed accounts in an operator's database. */
final class MemberShowcase {
    private MemberShowcase() {}

    static DashboardApplication open() throws Exception {
        var config = Path.of("files/config");
        var files = new DashboardApplication.Files(config.resolve("airport-10000.json"),
                config.resolve("pricing-operations.json"), config.resolve("traffic-members.json"));
        var clock = new SimulationClock(Clock.systemUTC(), Instant.now(), 60);
        var app = DashboardApplication.open(files, clock, null, Path.of("files/backups"));
        try {
            var start = clock.instant();
            for (var category : MemberCategory.values()) {
                var number = "DEMO-" + category;
                app.core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), number, null, category,
                        start.minusSeconds(10), start.plus(Duration.ofDays(366)), true, 0));
                if (category == MemberCategory.PROFESSIONAL_TRANSPORT) {
                    var plan = app.core.monthlyPlans().getFirst();
                    app.core.purchaseOrRenew(new SubscriptionPurchaseRequest(UUID.randomUUID(), number,
                            plan.id(), 1, plan.price(), plan.currency(), PaymentMethod.CARD));
                }
            }
            return app;
        } catch (Exception error) {
            app.close();
            throw error;
        }
    }

    static void launch(JButton button) {
        button.setEnabled(false);
        button.setText("Opening…");
        new SwingWorker<DashboardApplication, Void>() {
            @Override protected DashboardApplication doInBackground() throws Exception { return open(); }
            @Override protected void done() {
                button.setEnabled(true);
                button.setText("Five users demo");
                try {
                    ParkingDashboardApp.show(get(), true);
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(button, ex.getCause() == null ? ex.getMessage() : ex.getCause().getMessage(),
                            "Could not open the demo", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    static DefaultTableModel fees(EntryParkingService core, Instant now) {
        var model = new DefaultTableModel(new Object[]{"Vehicle", "User at entry", "Status", "Currency",
                "Base", "Discount", "Plan credit", "Overtime", "Parking total"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        for (var item : core.getVisitHistory(Instant.EPOCH, now.plusSeconds(1))) {
            var s = item.session();
            var details = core.getSessionDetails(s.sessionId());
            var m = details.membershipAtEntry();
            var fee = details.charge();
            boolean billed = fee != null && s.leaveSpaceTime() != null;
            model.addRow(new Object[]{s.vehicle().plateNumber(), m == null ? "Visitor" : UiTheme.human(m.category()),
                    UiTheme.human(s.status()), details.balance().currency(), billed ? fee.parkingFee() : "—",
                    billed ? fee.discount() : "—", billed ? fee.monthlyCoverage() : "—",
                    billed ? fee.overtimePenalty() : "—", billed ? fee.parkingTotal() : "—"});
        }
        return model;
    }

    static void compare(Component owner, DashboardApplication app, GuiTasks tasks) {
        tasks.submit(() -> fees(app.core, app.clock.instant()), model -> {
            var table = new JTable(model);
            table.setRowHeight(32);
            table.setAutoCreateRowSorter(true);
            table.getColumnModel().getColumn(0).setPreferredWidth(165);
            table.getColumnModel().getColumn(1).setPreferredWidth(200);
            table.setPreferredScrollableViewportSize(new Dimension(990, 175));
            JOptionPane.showMessageDialog(owner, new Object[]{
                    "All visits in this demo window · Dashes mean parking has not ended.",
                    new JScrollPane(table), "Parking total includes discounts and plan credit. The monthly purchase is billed separately."},
                    "Five users · Parking fees", JOptionPane.PLAIN_MESSAGE);
        }, ex -> JOptionPane.showMessageDialog(owner, ex.getMessage()));
    }
}
