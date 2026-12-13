/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;

/** Uses the application's Core; subscriber terms propose dates and Core validates eligibility. */
final class MemberManagementPanel extends JPanel {
    private final MembershipManagementService core;
    private final GuiTasks tasks;
    private final Clock clock;
    private final DefaultTableModel members = model("Member", "Name", "Category", "Enabled", "Valid from (UTC)", "Valid until (UTC)", "Monthly end (UTC)");
    private final DefaultTableModel purchases = model("Request", "Plan", "Status", "Amount", "From (UTC)", "Until (UTC)", "Receipt");
    private final JTable table = new JTable(members);
    private final JTextField number = new JTextField(), name = new JTextField();
    private final UtcDateTimePicker from, until;
    private final JComboBox<MemberCategory> category = new JComboBox<>(MemberCategory.values());
    private enum Term {
        CUSTOM("Custom dates", 0), MONTH("Monthly", 1), QUARTER("Quarterly", 3), YEAR("Annual", 12);
        final String label;
        final int months;
        Term(String label, int months) { this.label = label; this.months = months; }
        @Override public String toString() { return label; }
        Instant end(Instant start) { return start.atOffset(ZoneOffset.UTC).plusMonths(months).toInstant(); }
    }
    private final JComboBox<Term> term = new JComboBox<>(Term.values());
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
        this(service, tasks, Clock.systemUTC());
    }
    MemberManagementPanel(ParkingService service, GuiTasks tasks, Clock clock) {
        super(new BorderLayout(8, 8));
        core = service instanceof MembershipManagementService value ? value : null;
        this.tasks = tasks; this.clock = Objects.requireNonNull(clock);
        Instant start = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        from = new UtcDateTimePicker("Valid from", start);
        until = new UtcDateTimePicker("Valid until", start.atOffset(ZoneOffset.UTC).plusYears(1).toInstant());
        setBackground(Color.WHITE);
        JPanel form = new JPanel(new GridBagLayout()); form.setOpaque(false);
        addRow(form, 0, new JLabel("Member number"), number);
        addRow(form, 1, new JLabel("Display name"), name);
        addRow(form, 2, new JLabel("Category"), category);
        addRow(form, 3, new JLabel("Subscriber plan"), term);
        term.setSelectedItem(Term.YEAR);
        term.addActionListener(e -> updateTerm());
        category.addActionListener(e -> {
            term.setSelectedItem(Term.CUSTOM);
            controls();
        });
        from.onEdit(this::updateTerm);
        addRow(form, 4, new JLabel("Valid from (UTC)"), from);
        addRow(form, 5, new JLabel("Valid until (UTC)"), until);
        until.setToolTipText("Membership expires at the selected time; that instant is not included.");
        addRow(form, 6, enabled, save);
        addRow(form, 7, new JLabel("Monthly plan"), plans);
        addRow(form, 8, create, buy);
        UiTheme.button(save, true); UiTheme.button(create, false); UiTheme.button(buy, false);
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
        JPanel editor = UiTheme.card("Member eligibility", "Choose a date and time (UTC). New members default to simulation time and one year of validity.");
        JPanel formTop = new JPanel(new BorderLayout()); formTop.setOpaque(false); formTop.add(form, BorderLayout.NORTH); editor.add(formTop);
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
        create.addActionListener(e -> newMember());
        save.addActionListener(e -> saveMember());
        buy.addActionListener(e -> purchase());
        controls();
        if (core == null) message.setText("Membership management requires Core.");
        else refreshData();
    }
    private static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) { @Override public boolean isCellEditable(int r,int c) { return false; } };
    }
    private static void addRow(JPanel form, int row, Component label, Component field) {
        GridBagConstraints c = new GridBagConstraints(); c.gridy = row; c.gridx = 0;
        c.anchor = GridBagConstraints.WEST; c.insets = new Insets(5, 0, 5, 16); form.add(label, c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.insets = new Insets(5, 0, 5, 0); form.add(field, c);
    }
    private void updateTerm() {
        Term plan = (Term) term.getSelectedItem();
        if (plan != Term.CUSTOM) until.setInstant(plan.end(from.getInstant()));
        controls();
    }

    private void newMember() {
        selected = null; table.clearSelection(); number.setEditable(true); number.setText(""); name.setText("");
        category.setSelectedItem(MemberCategory.SUBSCRIBER); enabled.setSelected(true);
        Instant start = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        from.setInstant(start); until.setInstant(start.atOffset(ZoneOffset.UTC).plusYears(1).toInstant());
        term.setSelectedItem(Term.YEAR);
        purchases.setRowCount(0); message.setForeground(UiTheme.MUTED); message.setText("New member - complete the details, then Save member.");
        controls(); number.requestFocusInWindow();
    }
    private void controls() {
        boolean available = core != null && !busy;
        save.setEnabled(available && pendingPurchase == null);
        buy.setEnabled(available && pendingUpdate == null && selected != null
                && selected.category() == MemberCategory.PROFESSIONAL_TRANSPORT
                && category.getSelectedItem() == MemberCategory.PROFESSIONAL_TRANSPORT && plans.getSelectedItem() != null);
        reload.setEnabled(available); create.setEnabled(available && pendingPurchase == null && pendingUpdate == null);
        table.setEnabled(available && pendingPurchase == null && pendingUpdate == null);
        for (Component c : new Component[]{number,name,from,until,category,enabled,plans})
            c.setEnabled(available && pendingPurchase == null && pendingUpdate == null);
        plans.setEnabled(category.isEnabled() && category.getSelectedItem() == MemberCategory.PROFESSIONAL_TRANSPORT);
        term.setEnabled(category.isEnabled() && category.getSelectedItem() == MemberCategory.SUBSCRIBER);
        until.setEnabled(category.isEnabled() && term.getSelectedItem() == Term.CUSTOM);
    }
    private void showMember(MemberAccountView m) {
        selected = m; number.setText(m.membershipNumber()); number.setEditable(false);
        name.setText(m.user() == null ? "" : m.user().displayName()); category.setSelectedItem(m.category());
        from.setInstant(m.validFrom()); until.setInstant(m.validUntil()); enabled.setSelected(m.enabled());
        if (m.category() == MemberCategory.SUBSCRIBER)
            for (Term plan : Term.values())
                if (plan != Term.CUSTOM && plan.end(m.validFrom()).equals(m.validUntil())) term.setSelectedItem(plan);
        controls();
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
                if (id.isEmpty()) throw new IllegalArgumentException("Enter a member number before saving.");
                Instant starts = from.getInstant(), ends = until.getInstant();
                if (!ends.isAfter(starts)) throw new IllegalArgumentException("Valid until must be later than Valid from.");
                RegisteredUser user = name.getText().isBlank() ? null : new RegisteredUser(
                    selected != null && selected.user()!=null ? selected.user().userId() : UUID.randomUUID(), name.getText().strip(), id);
                pendingUpdate = new MemberUpdateRequest(UUID.randomUUID(),id,user,(MemberCategory)category.getSelectedItem(),
                    starts,ends,enabled.isSelected(),selected==null?0:selected.version());
            }
            var request = pendingUpdate; busy = true; controls();
            tasks.submit(() -> core.updateMember(request), result -> {
                pendingUpdate = null; busy = false; showMember(result); message.setForeground(UiTheme.INK); message.setText("Member saved · version " + result.version()); refreshData();
            }, this::commandFailed);
        } catch (RuntimeException ex) { message.setForeground(UiTheme.RED); message.setText(ex.getMessage()); }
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

