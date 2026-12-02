/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.Objects;
import mia.parking.domain.Hall;

/** Replaceable airport flight catalog, loaded at installation and saved in the deployment. */
public record FlightView(String flightNumber, String airline, Hall hall, Instant scheduledAt, boolean departure) {
    public FlightView {
        if (Objects.requireNonNull(flightNumber).isBlank() || Objects.requireNonNull(airline).isBlank())
            throw new IllegalArgumentException("Flight and airline must be nonblank");
        Objects.requireNonNull(hall); Objects.requireNonNull(scheduledAt);
    }
}
