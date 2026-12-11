/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import mia.parking.contract.Nullable;
import mia.parking.domain.MembershipEligibility;

/** Read-only projections captured under the Core lock. No GUI or device implementation dependency. */
public final class OperationsDetailsView {
    private OperationsDetailsView() {}

    /** A reservation owner is not evidence of physical occupancy. Several observed visits may need investigation. */
    public record BayDetails(Instant asOf, SpaceView space, CoreOperationsView.SpacePolicy policy,
            @Nullable CoreOperationsView.VisitDetails allocatedVisit, List<CoreOperationsView.VisitDetails> observedVisits,
            List<AlertView> activeAlerts, List<CoreOperationsView.IncidentStatus> openIncidents) {
        public BayDetails {
            observedVisits = List.copyOf(observedVisits);
            activeAlerts = List.copyOf(activeAlerts);
            openIncidents = List.copyOf(openIncidents);
        }
    }

    /** Membership is the evidence accepted at entry, not the member's subsequently edited profile.
     * effectiveExitDeadline includes security extensions; null means the visit has not reached its exit phase.
     * A null charge means this Core was constructed without a pricing configuration.
     */
    public record SessionDetails(Instant asOf, SessionView balance, CoreOperationsView.VisitDetails visit,
            @Nullable MembershipEligibility membershipAtEntry, @Nullable ChargeDetails charge,
            @Nullable Instant effectiveExitDeadline, List<AlertView> activeAlerts,
            List<CoreOperationsView.IncidentStatus> openIncidents) {
        public SessionDetails {
            activeAlerts = List.copyOf(activeAlerts);
            openIncidents = List.copyOf(openIncidents);
        }
    }

    /** parkingTotal = parkingFee - discount - monthlyCoverage + overtimePenalty.
     * amountDue = parkingTotal + confirmedFines - directPayments - settlementCredit.
     * settlementCredit includes employee billing deferrals and successful member settlements: it is not cash received.
     * deferredAmount is the still-unsettled employee/airline accrual, already included in settlementCredit.
     */
    public record ChargeDetails(Currency currency, BigDecimal parkingFee, BigDecimal discount,
            BigDecimal monthlyCoverage, BigDecimal overtimePenalty, BigDecimal parkingTotal,
            BigDecimal confirmedFines, BigDecimal directPayments, BigDecimal settlementCredit,
            BigDecimal deferredAmount, BigDecimal amountDue, List<String> notices) {
        public ChargeDetails { notices = List.copyOf(notices); }
    }
}
