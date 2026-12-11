/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.util.*;
import javax.swing.*;
import javax.swing.table.*;
import mia.parking.dto.CoreRecord;
import mia.parking.service.*;

/** Read-only persisted operational evidence, separate from the bounded live device feed. */
final class AuditTrailPanel extends JPanel {
    private final CoreOperationsService core;
    private final GuiTasks tasks;
    private final DefaultTableModel model = new DefaultTableModel(new String[]{"Recorded (UTC)", "Type", "Reference", "Details"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JLabel message = new JLabel("Recorded operations");
    private boolean loading;
    AuditTrailPanel(ParkingService service, GuiTasks tasks) {
        super(new BorderLayout(8, 8)); this.tasks=tasks; core=service instanceof CoreOperationsService c?c:null;
        JTable table=new JTable(model); UiTheme.table(table); table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        int[] widths={190,150,280,560}; for(int i=0;i<widths.length;i++)table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        var sorter=new TableRowSorter<>(model); table.setRowSorter(sorter);
        JTextField search=new JTextField(24); JButton find=UiTheme.button("Search",false), reload=UiTheme.button("Refresh",false);
        Runnable filter=()->sorter.setRowFilter(search.getText().isBlank()?null:RowFilter.regexFilter("(?i)"+java.util.regex.Pattern.quote(search.getText().strip())));
        find.addActionListener(e->filter.run()); search.addActionListener(e->filter.run()); reload.addActionListener(e->refreshData());
        JPanel controls=new JPanel(new UiTheme.WrapLayout(8,4)); controls.add(search);controls.add(find);controls.add(reload); controls.add(message);
        add(controls,BorderLayout.NORTH);add(UiTheme.tableScroll(table, "No recorded operations", "Parking and security actions will appear in this history."));
    }
    void refreshData() {
        if(core==null||loading)return; loading=true;
        tasks.submit(core::getOperationalRecords, rows->{loading=false;model.setRowCount(0);
            rows.stream().sorted(Comparator.comparingLong(CoreRecord::sequence).reversed()).forEach(r->model.addRow(new Object[]{r.at(),UiTheme.human(r.getClass().getSimpleName()),r.id(),describe(r)}));
            message.setText(rows.size()+" recorded operations");
        },ex->{loading=false;message.setText("Could not load records: "+ex.getMessage());});
    }
    private static String describe(CoreRecord record) {
        return switch(record) {
            case CoreRecord.Traffic r -> "Gate "+r.gateId()+" · "+(r.passed()?"Passed":"Detected")+" · "+(r.authorized()?"Authorized":"Unauthorized")+" · observed "+r.occurredAt()+" · session "+r.sessionId();
            case CoreRecord.Incident r -> UiTheme.human(r.type())+" · "+r.detail();
            case CoreRecord.Decision r -> UiTheme.human(r.action())+" · "+r.operator()+": "+r.note();
            case CoreRecord.Accrual r -> "Member "+r.membershipNumber()+" · "+r.currency()+" "+r.amount()+" · due "+r.dueAt();
            case CoreRecord.Invoice r -> "Member "+r.membershipNumber()+" · "+r.currency()+" "+r.amount();
            case CoreRecord.Settlement r -> (r.approved()?"Approved":"Declined")+" · "+r.currency()+" "+r.amount()+" · invoice "+r.invoiceId();
            case CoreRecord.ZoneChange r -> "Zone "+r.zoneId()+" · "+UiTheme.human(r.capacity())+" · "+r.occupied()+" occupied / "+r.committed()+" committed / "+r.total()+" total"
                    + (r.occupiedBasis() ? " · Occupancy threshold" : " · Historical commitment threshold");
            case CoreRecord.SecurityReport r -> "Patrol · " + r.request().operator() + " · "
                    + UiTheme.human(r.request().type()) + " · observed " + r.request().observedAt()
                    + " · " + r.request().note() + " · incident " + r.incidentId();
            case CoreRecord.FlightSchedule r -> "Timetable v" + r.view().version() + " · "
                    + r.view().flights().size() + " flights · " + r.request().operator() + " · " + r.request().note();
        };
    }
}
