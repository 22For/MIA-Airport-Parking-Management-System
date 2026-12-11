/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.UUID;

/** Live patrol dispatch linked to its committed alert or audit record. */
public record SecurityNotice(UUID sourceId, Instant raisedAt, String subject, String message) {}
