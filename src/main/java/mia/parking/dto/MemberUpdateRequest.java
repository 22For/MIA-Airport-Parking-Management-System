/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.*;
import mia.parking.contract.Nullable;
import mia.parking.domain.*;

/** Trusted operator input. expectedVersion=0 creates a new account; updates require the displayed version. */
public record MemberUpdateRequest(UUID requestId, String membershipNumber, @Nullable RegisteredUser user,
        MemberCategory category, Instant validFrom, Instant validUntil, boolean enabled, long expectedVersion) {
    public MemberUpdateRequest {
        Objects.requireNonNull(requestId);
        if (expectedVersion < 0) throw new IllegalArgumentException("Negative expected member version");
        new MemberAccountView(membershipNumber, user, category, validFrom, validUntil, enabled, 1, null, null, null);
    }
}
