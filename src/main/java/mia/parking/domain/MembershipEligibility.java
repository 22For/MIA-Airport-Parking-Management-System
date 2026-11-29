/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import mia.parking.contract.Nullable;

/** Verified entitlement. The validity interval is [validFrom, validUntil); transport means an already active paid plan. */
public record MembershipEligibility(@Nullable UUID userId, String membershipNumber, MemberCategory category,
        Instant validFrom, Instant validUntil, @Nullable String subscriptionPlanId) {
    public MembershipEligibility {
        Objects.requireNonNull(membershipNumber); Objects.requireNonNull(category);
        Objects.requireNonNull(validFrom); Objects.requireNonNull(validUntil);
        if (membershipNumber.isBlank() || !membershipNumber.equals(membershipNumber.strip()))
            throw new IllegalArgumentException("Invalid membership number");
        if (!validFrom.isBefore(validUntil)) throw new IllegalArgumentException("Invalid membership validity interval");
        if (category == MemberCategory.PROFESSIONAL_TRANSPORT) {
            if (subscriptionPlanId == null || subscriptionPlanId.isBlank() || !subscriptionPlanId.equals(subscriptionPlanId.strip()))
                throw new IllegalArgumentException("Transport eligibility requires an active subscription plan ID");
        } else if (subscriptionPlanId != null) throw new IllegalArgumentException("Only transport eligibility uses a monthly plan");
    }
    public boolean validAt(Instant at) { return !Objects.requireNonNull(at).isBefore(validFrom) && at.isBefore(validUntil); }
}
