/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.payment;

import mia.parking.dto.SubscriptionPurchaseRequest;

/** Local classroom decision only; never perform external financial transactions. */
@FunctionalInterface
public interface SubscriptionPaymentSimulator {
    boolean approve(SubscriptionPurchaseRequest request);
    static SubscriptionPaymentSimulator approving() { return request -> true; }
}
