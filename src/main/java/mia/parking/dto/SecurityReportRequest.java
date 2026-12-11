/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import mia.parking.contract.Nullable;

/** Human observation, distinct from a sensor observation and from an approved fine. */
public record SecurityReportRequest(UUID requestId, Instant observedAt, String operator,
        @Nullable UUID sessionId, @Nullable String spaceId, Type type, String note) {
    public enum Type { GENERAL, WRONG_BAY, ACCESSIBILITY_MISUSE }
    public SecurityReportRequest {
        Objects.requireNonNull(requestId); Objects.requireNonNull(observedAt); Objects.requireNonNull(type);
        operator = Objects.requireNonNull(operator).strip(); note = Objects.requireNonNull(note).strip();
        if (operator.isBlank() || operator.startsWith("SENSOR:") || note.isBlank())
            throw new IllegalArgumentException("Supply a patrol officer and an observation; SENSOR identities are reserved");
        if (spaceId != null) { spaceId = spaceId.strip(); if (spaceId.isBlank()) throw new IllegalArgumentException("Blank space ID"); }
        if (sessionId == null && spaceId == null) throw new IllegalArgumentException("Link the report to a session or a space");
    }
}
