/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.util.*;

/** Replaces the current timetable atomically; existing visits keep their resolved destinations. */
public record FlightScheduleUpdateRequest(UUID requestId, long expectedVersion,
        List<FlightView> flights, String operator, String note) {
    public FlightScheduleUpdateRequest {
        Objects.requireNonNull(requestId); flights = List.copyOf(flights);
        operator = Objects.requireNonNull(operator).strip(); note = Objects.requireNonNull(note).strip();
        if (expectedVersion < 0 || expectedVersion == Long.MAX_VALUE) throw new IllegalArgumentException("Invalid timetable version");
        if (operator.isBlank() || note.isBlank()) throw new IllegalArgumentException("Supply an operator and a reason");
        Set<String> numbers = new HashSet<>();
        for (var flight : flights) if (!numbers.add(flight.flightNumber())) throw new IllegalArgumentException("Duplicate flight number");
    }
}
