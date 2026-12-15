/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import mia.parking.domain.ParkingSession;

/** Parking time is the union of observed occupancy intervals. Gaps are driving or unobserved time. */
public record ParkingTime(Instant lastDeparture, Duration duration, List<Portion> portions) {
    public record Interval(Instant from, Instant to, long afterSettlement) {
        public Interval(Instant from, Instant to) { this(from, to, 0); }
        public Interval {
            if (to.isBefore(from)) throw new IllegalArgumentException("Departure precedes arrival");
        }
    }

    public record Portion(Instant start, Duration duration) {}
    private record Boundary(Instant at, long settlement, int change) {}

    static ParkingTime measured(ParkingSession visit, Instant asOf, List<Interval> wrongBays) {
        var intervals = new ArrayList<>(wrongBays);
        if (visit.parkingStartTime() != null) {
            Instant end = visit.leaveSpaceTime() == null ? asOf : visit.leaveSpaceTime();
            intervals.add(new Interval(visit.parkingStartTime(), end));
        }
        if (intervals.isEmpty()) return null;
        if (intervals.size() == 1) {
            var only = intervals.getFirst();
            var duration = Duration.between(only.from(), only.to());
            return new ParkingTime(only.to(), duration, List.of(new Portion(only.from(), duration)));
        }
        // Count overlapping observations once. Already settled time owns any overlap with later evidence.
        var boundaries = new ArrayList<Boundary>();
        for (var span : intervals) {
            boundaries.add(new Boundary(span.from(), span.afterSettlement(), 1));
            boundaries.add(new Boundary(span.to(), span.afterSettlement(), -1));
        }
        boundaries.sort(Comparator.comparing(Boundary::at));
        var active = new TreeMap<Long, Integer>();
        var portions = new TreeMap<Long, Portion>();
        var first = intervals.stream().min(Comparator.comparingLong(Interval::afterSettlement)
                .thenComparing(Interval::from)).orElseThrow();
        portions.put(first.afterSettlement(), new Portion(first.from(), Duration.ZERO));
        Instant previous = boundaries.getFirst().at();
        Duration total = Duration.ZERO;
        for (var point : boundaries) {
            if (point.at().isAfter(previous) && !active.isEmpty()) {
                var elapsed = Duration.between(previous, point.at());
                total = total.plus(elapsed);
                portions.merge(active.firstKey(), new Portion(previous, elapsed),
                        (old, next) -> new Portion(old.start(), old.duration().plus(next.duration())));
            }
            int count = active.merge(point.settlement(), point.change(), Integer::sum);
            if (count == 0) active.remove(point.settlement());
            previous = point.at();
        }
        return new ParkingTime(previous, total, List.copyOf(portions.values()));
    }

    public static Instant lastDeparture(ParkingSession visit, List<Interval> wrongBays) {
        Instant end = visit.leaveSpaceTime();
        for (var interval : wrongBays)
            if (end == null || interval.to().isAfter(end)) end = interval.to();
        return end;
    }
}
