/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import mia.parking.contract.Nullable;
import mia.parking.domain.PaymentStatus;

/** Amount is the simulated money collected (zero on decline). This is separate from a parking-visit Payment. */
public record SubscriptionPurchaseResult(UUID requestId, UUID transactionId, String membershipNumber, String planId,
        PaymentStatus status, BigDecimal amount, Currency currency, @Nullable Instant periodStart,
        @Nullable Instant periodEnd, @Nullable String receipt, long memberVersion) {
    public SubscriptionPurchaseResult {
        Objects.requireNonNull(requestId); Objects.requireNonNull(transactionId); Objects.requireNonNull(status);
        Objects.requireNonNull(amount); Objects.requireNonNull(currency);
        if (membershipNumber == null || membershipNumber.isBlank() || planId == null || planId.isBlank()
                || amount.signum() < 0 || memberVersion <= 0 || status == PaymentStatus.UNPAID)
            throw new IllegalArgumentException("Invalid subscription result");
        if (status == PaymentStatus.PAID ? periodStart == null || periodEnd == null || !periodStart.isBefore(periodEnd)
                || receipt == null || !receipt.startsWith("SIMULATED-MONTHLY/")
                : periodStart != null || periodEnd != null || receipt != null || amount.signum() != 0)
            throw new IllegalArgumentException("Subscription result does not match its outcome");
    }
}
