/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.*;
import mia.parking.contract.Nullable;
import mia.parking.domain.*;

/** Verified operator-managed account; a transport account needs a paid monthly interval before priced entry. */
public record MemberAccountView(String membershipNumber, @Nullable RegisteredUser user, MemberCategory category,
        Instant validFrom, Instant validUntil, boolean enabled, long version,
        @Nullable String monthlyPlanId, @Nullable Instant monthlyStart, @Nullable Instant monthlyEnd) {
    public MemberAccountView {
        Objects.requireNonNull(category); Objects.requireNonNull(validFrom); Objects.requireNonNull(validUntil);
        if (membershipNumber == null || membershipNumber.isBlank() || !membershipNumber.equals(membershipNumber.strip()))
            throw new IllegalArgumentException("Invalid membership number");
        if (!validFrom.isBefore(validUntil) || version <= 0) throw new IllegalArgumentException("Invalid member validity/version");
        if (user != null && !membershipNumber.equals(user.membershipNumber()))
            throw new IllegalArgumentException("Member/user number mismatch");
        if (monthlyPlanId == null ? monthlyStart != null || monthlyEnd != null
                : monthlyPlanId.isBlank() || !monthlyPlanId.equals(monthlyPlanId.strip()) || monthlyStart == null || monthlyEnd == null)
            throw new IllegalArgumentException("Incomplete monthly interval");
        if (monthlyPlanId != null && (category != MemberCategory.PROFESSIONAL_TRANSPORT || !monthlyStart.isBefore(monthlyEnd)))
            throw new IllegalArgumentException("Invalid monthly entitlement");
    }
    public boolean validAt(Instant at) { return enabled && !at.isBefore(validFrom) && at.isBefore(validUntil); }
}
