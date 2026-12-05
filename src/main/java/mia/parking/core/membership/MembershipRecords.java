/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.membership;

import java.time.Instant;
import java.util.Objects;
import mia.parking.dto.*;

/** Durable request/result evidence; sequence is independent of database revision and parking-payment audit order. */
public final class MembershipRecords {
    private MembershipRecords() {}
    public record Update(MemberUpdateRequest request, MemberAccountView result, Instant occurredAt, long sequence) {
        public Update {
            Objects.requireNonNull(request); Objects.requireNonNull(result); Objects.requireNonNull(occurredAt);
            if (sequence <= 0) throw new IllegalArgumentException("Invalid member audit sequence");
        }
    }
    public record Purchase(SubscriptionPurchaseRequest request, SubscriptionPurchaseResult result, Instant occurredAt, long sequence) {
        public Purchase {
            Objects.requireNonNull(request); Objects.requireNonNull(result); Objects.requireNonNull(occurredAt);
            if (sequence <= 0) throw new IllegalArgumentException("Invalid member audit sequence");
        }
    }
}
