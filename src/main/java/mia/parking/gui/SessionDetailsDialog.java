/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.util.UUID;
import javax.swing.*;
import mia.parking.dto.OperationsDetailsView;
import mia.parking.service.*;

/** Displays the Core's read-only charge reconciliation and actual gate evidence. */
final class SessionDetailsDialog {
    private SessionDetailsDialog() {}
    static void open(Component parent, ParkingService service, GuiTasks tasks, UUID id) {
        if (!(service instanceof CoreOperationsService core)) return;
        tasks.submit(() -> core.getSessionDetails(id), details -> {
            JEditorPane text = new JEditorPane("text/html", render(details)); text.setEditable(false); text.setCaretPosition(0);
            JScrollPane scroll = new JScrollPane(text); scroll.setPreferredSize(new Dimension(690, 500));
            JOptionPane.showMessageDialog(parent, scroll, "Session · " + details.balance().plateNumber(), JOptionPane.PLAIN_MESSAGE);
        }, ex -> JOptionPane.showMessageDialog(parent, "Details unavailable: " + ex.getMessage(), "Session details", JOptionPane.ERROR_MESSAGE));
    }
    static String render(OperationsDetailsView.SessionDetails d) {
        var visit = d.visit(); var s = visit.session(); StringBuilder b = new StringBuilder("<html><body style='font-family:Segoe UI;font-size:11px;color:#1E293B;margin:12px'>");
        b.append("<h2>").append(UiTheme.html(d.balance().plateNumber())).append(" · ").append(UiTheme.human(s.status())).append("</h2><table cellspacing='7'>");
        row(b,"Assigned bay",s.spaceId()); row(b,"Hall / flight / airline",s.hall()+" / "+value(s.flightNumber())+" / "+value(s.airline()));
        row(b,"Registered (UTC)",s.entryTime()); row(b,"Actual entrance gate",visit.entranceGateId()); row(b,"Actual entrance crossing (UTC)",visit.entrancePassedAt());
        row(b,"Parked at (UTC)",s.parkingStartTime()); row(b,"Left bay (UTC)",s.leaveSpaceTime());
        row(b,"Effective exit deadline (UTC)",d.effectiveExitDeadline()); row(b,"Actual exit gate",visit.exitGateId()); row(b,"Actual exit crossing (UTC)",s.exitTime());
        row(b,"Bound tariff",value(s.pricingSchemeId())+" / "+value(s.selectedTariffOptionId()));
        var member=d.membershipAtEntry(); row(b,"Eligibility accepted at entry",member==null?"Visitor (no membership entitlement)":member.membershipNumber()+" · "+UiTheme.human(member.category()));
        if(member!=null) { row(b,"Eligibility interval [start, end)",member.validFrom()+" → "+member.validUntil()); row(b,"Monthly plan",member.subscriptionPlanId()); }
        b.append("</table><h3>Charge reconciliation</h3><table cellspacing='7'>"); var c=d.charge();
        if(c==null) row(b,"Charge details","Unavailable: no pricing configuration"); else {
            String currency=c.currency()+" "; row(b,"Parking fee",currency+c.parkingFee()); row(b,"Discount (deducted)",currency+c.discount());
            row(b,"Monthly coverage (deducted)",currency+c.monthlyCoverage()); row(b,"Overtime penalty",currency+c.overtimePenalty());
            row(b,"Parking total",currency+c.parkingTotal()); row(b,"Confirmed fines",currency+c.confirmedFines()); row(b,"Direct payments",currency+c.directPayments());
            row(b,"Settlement / billing credit",currency+c.settlementCredit()); row(b,"Still deferred to member billing",currency+c.deferredAmount()); row(b,"Unpaid balance",currency+c.amountDue());
            for(String notice:c.notices())row(b,"Pricing note",notice);
        }
        b.append("</table><p>Billing credit may include deferred employee charges; it is not cash received.<br>A released bay is available even while its former visit awaits physical exit.</p>");
        rowSummary(b,"Active alerts",d.activeAlerts().size()); rowSummary(b,"Open incidents",d.openIncidents().size());
        b.append("<p>Snapshot: ").append(d.asOf()).append("</p></body></html>"); return b.toString();
    }
    private static String value(Object v) { return v==null?"—":v.toString(); }
    private static void row(StringBuilder b,String label,Object value) { b.append("<tr><td style='color:#64748B'>").append(UiTheme.html(label)).append("</td><td>").append(UiTheme.html(value(value))).append("</td></tr>"); }
    private static void rowSummary(StringBuilder b,String label,int count) { b.append("<p>").append(label).append(": ").append(count).append("</p>"); }
}
