/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.payment;

import mia.parking.dto.PaymentRequest;

/** Classroom decision only: no bank call, card details or real money movement. */
@FunctionalInterface
public interface CardPaymentSimulator {
    boolean approve(PaymentRequest request);

    static CardPaymentSimulator approving() { return request -> true; }
}
