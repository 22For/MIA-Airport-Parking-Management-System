/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.time.Instant;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Uses the application's Core; prices and entitlement dates are never calculated by the GUI. */
final class MemberManagementPanel extends JPanel {
    private final MembershipManagementService core;
    private final GuiTasks tasks;
    private final DefaultTableModel members = model("Member", "Name", "Category", "Enabled", "Valid from (UTC)", "Valid until (UTC)", "Monthly end (UTC)");
    private final DefaultTableModel purchases = model("Request", "Plan", "Status", "Amount", "From (UTC)", "Until (UTC)", "Receipt");
    private final JTable table = new JTable(members);
    private final JTextField number = new JTextField(), name = new JTextField(), from = new JTextField(), until = new JTextField();
    private final JComboBox<MemberCategory> category = new JComboBox<>(MemberCategory.values());
    private final JCheckBox enabled = new JCheckBox("Enabled", true);
    private final JComboBox<MonthlyPlanView> plans = new JComboBox<>();
    private final JButton save = new JButton("Save member"), buy = new JButton("Purchase / renew (simulated card)");
    private final JButton reload = new JButton("Refresh"), create = new JButton("New member");
    private final JLabel message = new JLabel(" ");
    private List<MemberAccountView> accounts = List.of();
    private MemberAccountView selected;
    private boolean busy;
    // Retain the exact request on transport failure so retry cannot buy a second month.
    private SubscriptionPurchaseRequest pendingPurchase;
    private MemberUpdateRequest pendingUpdate;

    MemberManagementPanel(ParkingService service, GuiTasks tasks) {
        super(new BorderLayout(8, 8));
        core = service instanceof MembershipManagementService value ? value : null;
        this.tasks = tasks;
        setBackground(Color.WHITE);
        JPanel form = new JPanel(new GridLayout(0, 2, 8, 6));
        form.add(new JLabel("Member number")); form.add(number);
        form.add(new JLabel("Display name")); form.add(name);
        form.add(new JLabel("Category")); form.add(category);
        form.add(new JLabel("Valid from (UTC)")); form.add(from);
        form.add(new JLabel("Valid until (UTC)")); form.add(until);
        from.setToolTipText("ISO UTC, e.g. 2026-12-01T00:00:00Z"); until.setToolTipText("ISO UTC; this instant is excluded from eligibility");
        form.add(enabled); form.add(save);
        form.add(new JLabel("Monthly plan / price / period")); form.add(plans);
        form.add(create); form.add(buy);
        plans.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                return super.getListCellRendererComponent(l, v instanceof MonthlyPlanView p
                    ? p.id() + " · " + p.price() + " " + p.currency() + " · " + UiTheme.human(p.period()) : v, i, s, f);
            }
        });
        table.setAutoCreateRowSorter(true); table.setRowHeight(28);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || busy || table.getSelectedRow() < 0) return;
            showMember(accounts.get(table.convertRowIndexToModel(table.getSelectedRow())));
            loadPurchases();
        });
        JPanel top = new JPanel(new BorderLayout()); top.add(reload, BorderLayout.WEST); top.add(message);
        JPanel body = new JPanel(new BorderLayout(0, 12));
        JScrollPane memberScroll = UiTheme.tableScroll(table, "No members registered", "Use New member below to create a member profile."); memberScroll.setPreferredSize(new Dimension(700,180));
        JPanel editor = UiTheme.card("Member eligibility", "Times use ISO UTC, e.g. 2026-12-01T00:00:00Z"); editor.add(form);
        JSplitPane directory = new JSplitPane(JSplitPane.VERTICAL_SPLIT, memberScroll, new JScrollPane(editor));
        directory.setResizeWeight(.35); directory.setDividerLocation(190); directory.setBorder(null); body.add(directory);
        JTable purchaseTable = new JTable(purchases); purchaseTable.setRowHeight(28);
        JScrollPane purchaseScroll = UiTheme.tableScroll(purchaseTable, "No purchases for the selected member", "Select a member to view monthly-plan purchase and renewal records."); purchaseScroll.setPreferredSize(new Dimension(700,180));
        JTabbedPane pages = new JTabbedPane(); pages.addTab("Member directory", body); pages.addTab("Purchase history", purchaseScroll);
        add(top, BorderLayout.NORTH); add(pages);
        UiTheme.table(table); UiTheme.table(purchaseTable);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF); purchaseTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (JTable t : new JTable[]{table, purchaseTable}) for (int i=0;i<t.getColumnCount();i++) t.getColumnModel().getColumn(i).setPreferredWidth(170);
        reload.addActionListener(e -> refreshData());
        create.addActionListener(e -> { selected = null; table.clearSelection(); number.setEditable(true); number.setText(""); name.setText(""); from.setText(""); until.setText(""); purchases.setRowCount(0); });
        save.addActionListener(e -> saveMember());
        buy.addActionListener(e -> purchase());
        controls();
        if (core == null) message.setText("Membership management requires Core.");
        else refreshData();
    }
    private static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) { @Override public boolean isCellEditable(int r,int c) { return false; } };
    }
    private void controls() {
        boolean available = core != null && !busy;
        save.setEnabled(available && pendingPurchase == null);
        buy.setEnabled(available && pendingUpdate == null && selected != null && plans.getSelectedItem() != null);
        reload.setEnabled(available); create.setEnabled(available && pendingPurchase == null && pendingUpdate == null);
        table.setEnabled(available && pendingPurchase == null && pendingUpdate == null);
        for (Component c : new Component[]{number,name,from,until,category,enabled,plans})
            c.setEnabled(available && pendingPurchase == null && pendingUpdate == null);
    }
    private void showMember(MemberAccountView m) {
        selected = m; number.setText(m.membershipNumber()); number.setEditable(false);
        name.setText(m.user() == null ? "" : m.user().displayName()); category.setSelectedItem(m.category());
        from.setText(m.validFrom().toString()); until.setText(m.validUntil().toString()); enabled.setSelected(m.enabled()); controls();
    }
    void refreshData() {
        if (core == null || busy) return;
        busy = true; controls();
        tasks.submit(() -> new Object[]{core.getMembers(), core.monthlyPlans()}, data -> {
            busy = false;
            @SuppressWarnings("unchecked") List<MemberAccountView> loaded = (List<MemberAccountView>) data[0];
            accounts = loaded; members.setRowCount(0);
            for (var m : accounts) members.addRow(new Object[]{m.membershipNumber(),m.user()==null?"":m.user().displayName(),m.category(),m.enabled(),m.validFrom(),m.validUntil(),m.monthlyEnd()});
            plans.removeAllItems();
            @SuppressWarnings("unchecked") List<MonthlyPlanView> loadedPlans = (List<MonthlyPlanView>) data[1];
            loadedPlans.forEach(plans::addItem);
            if (selected != null) accounts.stream().filter(m -> m.membershipNumber().equals(selected.membershipNumber())).findFirst().ifPresent(this::showMember);
            controls(); loadPurchases();
        }, this::failed);
    }
    private void loadPurchases() {
        if (selected == null || busy) return;
        String id = selected.membershipNumber(); busy = true; controls();
        tasks.submit(() -> core.getSubscriptionPurchases(id), rows -> {
            busy = false; purchases.setRowCount(0);
            for (var p : rows) purchases.addRow(new Object[]{p.requestId(),p.planId(),p.status(),p.amount()+" "+p.currency(),p.periodStart(),p.periodEnd(),p.receipt()});
            controls();
        }, this::failed);
    }
    private void saveMember() {
        if (busy) return;
        try {
            if (pendingUpdate == null) {
                String id = number.getText().strip();
                RegisteredUser user = name.getText().isBlank() ? null : new RegisteredUser(
                    selected != null && selected.user()!=null ? selected.user().userId() : UUID.randomUUID(), name.getText().strip(), id);
                pendingUpdate = new MemberUpdateRequest(UUID.randomUUID(),id,user,(MemberCategory)category.getSelectedItem(),
                    Instant.parse(from.getText().strip()),Instant.parse(until.getText().strip()),enabled.isSelected(),selected==null?0:selected.version());
            }
            var request = pendingUpdate; busy = true; controls();
            tasks.submit(() -> core.updateMember(request), result -> {
                pendingUpdate = null; busy = false; showMember(result); message.setText("Member saved · version " + result.version()); refreshData();
            }, this::commandFailed);
        } catch (RuntimeException ex) { message.setText(ex.getMessage()); }
    }
    private void purchase() {
        if (busy || selected == null) return;
        if (pendingPurchase == null) {
            var plan = (MonthlyPlanView) plans.getSelectedItem(); if (plan == null) return;
            if (JOptionPane.showConfirmDialog(this,"Purchase / renew " + plan.id() + " for " + plan.price() + " " + plan.currency()
                    + "?\nCore determines eligibility and dates.", "Confirm simulated purchase",JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            pendingPurchase = new SubscriptionPurchaseRequest(UUID.randomUUID(),selected.membershipNumber(),plan.id(),selected.version(),plan.price(),plan.currency(),PaymentMethod.CARD);
        }
        submitPurchase(pendingPurchase);
    }
    void submitPurchase(SubscriptionPurchaseRequest request) {
        if (busy) return;
        pendingPurchase = request; busy = true; controls();
        tasks.submit(() -> core.purchaseOrRenew(request), result -> {
            pendingPurchase = null; busy = false;
            message.setText("Purchase " + result.status() + " · " + result.amount() + " " + result.currency() + " · " + result.periodEnd());
            refreshData();
        }, this::commandFailed);
    }
    private void commandFailed(Exception ex) {
        if (ex instanceof mia.parking.service.ParkingException) { pendingPurchase = null; pendingUpdate = null; }
        failed(ex);
        if (pendingPurchase != null || pendingUpdate != null) message.setText("Outcome unknown. Retry the same action/request: " + ex.getMessage());
        else refreshData();
    }
    private void failed(Exception ex) { busy = false; message.setText(ex.getMessage()); controls(); }
}

