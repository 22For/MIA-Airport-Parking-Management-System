/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.Instant;
import java.util.List;
import mia.parking.contract.Nullable;

/** Version zero is the installed timetable; updatedAt is null until the first managed update. */
public record FlightScheduleView(long version, @Nullable Instant updatedAt, List<FlightView> flights) {
    public FlightScheduleView {
        if (version < 0 || (version > 0 && updatedAt == null)) throw new IllegalArgumentException("Invalid timetable version");
        flights = List.copyOf(flights);
    }
}
