/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.*;
import mia.parking.contract.Nullable;

/** Durable incident. A resolved condition remains in history; resolution is not proof of a vehicle exit. */
public record AlertView(UUID alertId, Type type, Instant raisedAt, @Nullable Instant resolvedAt,
        @Nullable UUID sessionId, @Nullable String spaceId, @Nullable String deviceId, String message) {
    public enum Type { ARRIVAL_TIMEOUT, PARKING_OVERTIME, EXIT_TIMEOUT, DEVICE_FAULT, GATE_FAILURE }
    public AlertView {
        Objects.requireNonNull(alertId); Objects.requireNonNull(type); Objects.requireNonNull(raisedAt);
        if (message == null || message.isBlank()) throw new IllegalArgumentException("Alert message is required");
        if (resolvedAt != null && resolvedAt.isBefore(raisedAt)) throw new IllegalArgumentException("Alert resolution precedes detection");
        if (spaceId != null && spaceId.isBlank() || deviceId != null && deviceId.isBlank())
            throw new IllegalArgumentException("Blank alert location/device");
        if (type == Type.DEVICE_FAULT ? deviceId == null || sessionId != null : sessionId == null)
            throw new IllegalArgumentException("Alert has no matching source");
        if ((type == Type.ARRIVAL_TIMEOUT || type == Type.PARKING_OVERTIME) && spaceId == null
                || type == Type.GATE_FAILURE && deviceId == null)
            throw new IllegalArgumentException("Alert source is incomplete");
    }
    public boolean active() { return resolvedAt == null; }
}
