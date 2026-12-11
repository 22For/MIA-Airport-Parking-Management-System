/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.time.*;
import java.nio.file.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import mia.parking.core.EntryParkingService;
import mia.parking.core.SimulationClock;
import mia.parking.core.persistence.JdbcCoreStore;
import mia.parking.dto.*;

/** Sample timetable setup and explicit maintenance for an installed database. */
public final class FlightScheduleDemo {
    private FlightScheduleDemo() {}

    public static List<FlightView> upcomingSample(List<FlightView> flights, Instant now) {
        var earliest = flights.stream().map(FlightView::scheduledAt).min(Comparator.naturalOrder())
                .orElseThrow(() -> new IllegalArgumentException("No installed flights; use apply with an explicit timetable"));
        Duration shift = Duration.between(earliest, now.plusSeconds(3600));
        return flights.stream().map(f -> new FlightView(f.flightNumber(), f.airline(), f.hall(),
                f.scheduledAt().plus(shift), f.departure())).toList();
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || !(args[0].equals("show") && args.length == 1
                || args[0].equals("demo-now") && args.length == 1 || args[0].equals("apply") && args.length == 2))
            throw new IllegalArgumentException("Usage: FlightScheduleDemo show | demo-now | apply <update-request.json>; close other writers first");
        var store = JdbcCoreStore.fromEnvironment();
        var snapshot = store.load().orElseThrow(() -> new IllegalArgumentException("Initialize or import a deployment first")).snapshot();
        var clock = new SimulationClock(Clock.systemUTC(), snapshot.latestObservation(Instant.now()), 1);
        var core = EntryParkingService.recover(store, clock);
        if (args[0].equals("demo-now")) {
            var before = core.getFlightSchedule();
            core.updateFlightSchedule(new FlightScheduleUpdateRequest(UUID.randomUUID(), before.version(),
                    upcomingSample(before.flights(), clock.instant()),
                    "DEMO-SETUP", "Explicit demonstration: first flight is one hour from now; intervals preserved"));
        } else if (args[0].equals("apply")) {
            var mapper = new ObjectMapper().registerModule(new JavaTimeModule());
            core.updateFlightSchedule(mapper.readValue(Files.readString(Path.of(args[1])), FlightScheduleUpdateRequest.class));
        }
        var view = core.getFlightSchedule();
        System.out.println("Timetable version: " + view.version() + " | Updated: " + view.updatedAt());
        view.flights().forEach(f -> System.out.println(f.flightNumber() + " | " + f.airline() + " | " + f.hall().id()
                + " | " + f.scheduledAt() + " | " + (f.departure() ? "Departure" : "Arrival")));
        System.out.println("Existing visits, prices and the shared simulation clock were not rewritten.");
    }
}
