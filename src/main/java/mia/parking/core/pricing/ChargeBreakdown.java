/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import java.math.BigDecimal;
import java.util.List;
import mia.parking.domain.MemberCategory;

/** Core-owned explanation; SessionView.amountDue remains the shared GUI balance contract. */
public record ChargeBreakdown(BigDecimal parkingFee, BigDecimal discount, BigDecimal monthlyCoverage,
        BigDecimal overtimePenalty, BigDecimal total, List<String> notices) {
    public ChargeBreakdown { notices = List.copyOf(notices); }

    /** Subscribers are debited immediately. Staff defer the discounted parking fee only. */
    public BigDecimal memberSettlement(MemberCategory category) {
        return category == MemberCategory.SUBSCRIBER ? total : total.subtract(overtimePenalty);
    }
}
