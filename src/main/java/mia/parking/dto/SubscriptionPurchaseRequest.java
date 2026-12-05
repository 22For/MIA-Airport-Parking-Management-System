/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.math.BigDecimal;
import java.util.*;
import mia.parking.domain.PaymentMethod;

/** One month per successful request. The displayed member version and configured amount guard stale/concurrent purchases. */
public record SubscriptionPurchaseRequest(UUID requestId, String membershipNumber, String planId,
        long expectedMemberVersion, BigDecimal amount, Currency currency, PaymentMethod method) {
    public SubscriptionPurchaseRequest {
        Objects.requireNonNull(requestId); Objects.requireNonNull(amount); Objects.requireNonNull(currency); Objects.requireNonNull(method);
        if (membershipNumber == null || membershipNumber.isBlank() || !membershipNumber.equals(membershipNumber.strip())
                || planId == null || planId.isBlank() || !planId.equals(planId.strip()) || expectedMemberVersion <= 0 || amount.signum() < 0)
            throw new IllegalArgumentException("Invalid subscription purchase");
    }
}
