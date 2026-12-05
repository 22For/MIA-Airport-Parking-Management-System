/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.*;

/** Trusted control-centre command; the GUI must obtain operator confirmation before dispatch. */
public record IncidentResolutionRequest(UUID requestId, UUID incidentId, int expectedVersion,
        CoreRecord.Action action, String operator, String note, @mia.parking.contract.Nullable Instant exitPermitUntil) {
    public IncidentResolutionRequest {
        Objects.requireNonNull(requestId); Objects.requireNonNull(incidentId); Objects.requireNonNull(action);
        if (expectedVersion < 0 || Objects.requireNonNull(operator).isBlank() || Objects.requireNonNull(note).isBlank())
            throw new IllegalArgumentException("Version and an operator/reason are required");
        if ((action == CoreRecord.Action.EXTEND_EXIT) != (exitPermitUntil != null))
            throw new IllegalArgumentException("Only EXTEND_EXIT requires an expiry");
    }
}
