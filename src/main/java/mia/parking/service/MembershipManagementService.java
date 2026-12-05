/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.service;

import java.util.*;
import mia.parking.dto.*;

/** Operator-facing management, separate from customer entry and eligibility lookup. No bank details are accepted. */
public interface MembershipManagementService {
    List<MemberAccountView> getMembers();
    Optional<MemberAccountView> findMember(String membershipNumber);
    MemberAccountView updateMember(MemberUpdateRequest request);
    List<MonthlyPlanView> monthlyPlans();
    SubscriptionPurchaseResult purchaseOrRenew(SubscriptionPurchaseRequest request);
    List<SubscriptionPurchaseResult> getSubscriptionPurchases(String membershipNumber);
}
