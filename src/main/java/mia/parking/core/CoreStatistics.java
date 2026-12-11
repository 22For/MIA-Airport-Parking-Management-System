/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.time.*;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.dto.*;

/** UTC, half-open reporting windows. Missing actual entrance observations are excluded from travel averages. */
final class CoreStatistics {
    private CoreStatistics() {}
    static CoreOperationsView.Statistics calculate(Instant from, Instant to, Duration step, Instant now,
            AirportLayout layout, Collection<ParkingSession> sessions, CoreJournal journal, Collection<AlertView> alerts) {
        return calculate(from, to, step, now, layout, sessions, journal, alerts, null);
    }
    static CoreOperationsView.Statistics calculate(Instant from, Instant to, Duration step, Instant now,
            AirportLayout layout, Collection<ParkingSession> sessions, CoreJournal journal, Collection<AlertView> alerts, String zoneId) {
        Objects.requireNonNull(from); Objects.requireNonNull(to); Objects.requireNonNull(step);
        if (!to.isAfter(from) || to.isAfter(now) && !Duration.between(now, to).equals(Duration.ofNanos(1))
                || step.isNegative() || step.isZero()) throw new IllegalArgumentException("Invalid statistics range or interval");
        // Ceil(span / step), including a final partial interval; do not overflow for a very small step.
        try {
            if (Duration.between(from, to).minusNanos(1).dividedBy(step) >= 10000)
                throw new IllegalArgumentException("Maximum 10000 samples");
        } catch (ArithmeticException overflow) { throw new IllegalArgumentException("Maximum 10000 samples", overflow); }
        Set<String> bays = new HashSet<>();
        layout.bays().stream().filter(b -> zoneId == null || b.space().zone().equals(zoneId))
                .forEach(b -> bays.add(b.space().spaceId()));
        var scopedSessions = sessions.stream().filter(s -> bays.contains(s.spaceId())).toList();
        Map<UUID, Instant> cancelledAt = new HashMap<>(), clearedAt = new HashMap<>();
        alerts.stream().filter(a -> a.type() == AlertView.Type.ARRIVAL_TIMEOUT).forEach(a ->
                cancelledAt.merge(a.sessionId(), a.raisedAt(), (a1, a2) -> a1.isBefore(a2) ? a1 : a2));
        journal.of(CoreRecord.Decision.class).stream().filter(d -> d.action() == CoreRecord.Action.CLEAR).forEach(d ->
                clearedAt.merge(d.incidentId(), d.at(), (a, b) -> a.isBefore(b) ? a : b));
        var physical = journal.of(CoreRecord.Incident.class).stream()
                .filter(i -> CoreJournal.physical(i.type()) && bays.contains(i.spaceId())).toList();
        List<CoreOperationsView.OccupancyPoint> points = new ArrayList<>();
        for (Instant at = from; at.isBefore(to); ) {
            Set<String> occupied = new HashSet<>(), reserved = new HashSet<>();
            for (ParkingSession visit : scopedSessions) {
                if (visit.parkingStartTime() != null && !at.isBefore(visit.parkingStartTime())
                        && (visit.leaveSpaceTime() == null || at.isBefore(visit.leaveSpaceTime()))) occupied.add(visit.spaceId());
                Instant end = visit.parkingStartTime();
                if (end == null) end = cancelledAt.get(visit.sessionId());
                if (!at.isBefore(visit.entryTime()) && (end == null || at.isBefore(end))) reserved.add(visit.spaceId());
            }
            for (var incident : physical) {
                if (at.isBefore(incident.at())) continue;
                Instant clear = clearedAt.get(incident.id());
                if (clear == null || at.isBefore(clear)) occupied.add(incident.spaceId());
            }
            reserved.removeAll(occupied);
            points.add(new CoreOperationsView.OccupancyPoint(at, occupied.size(), reserved.size(), bays.size()));
            if (Duration.between(at, to).compareTo(step) <= 0) break;
            at = at.plus(step);
        }
        Map<UUID, ParkingSession> visits = new HashMap<>(); scopedSessions.forEach(s -> visits.put(s.sessionId(), s));
        Map<String, Long> counts = new TreeMap<>(); Duration entrance = Duration.ZERO, exit = Duration.ZERO; long n = 0, m = 0;
        for (var crossing : journal.of(CoreRecord.Traffic.class)) {
            if (!crossing.passed() || crossing.sessionId() == null) continue;
            ParkingSession visit = visits.get(crossing.sessionId());
            if (visit == null) continue;
            if (within(crossing.occurredAt(), from, to)) {
                String key = visit.hall().id() + "\u0000" + crossing.occurredAt().atZone(ZoneOffset.UTC).toLocalDate();
                counts.merge(key, 1L, Long::sum);
            }
            if (visit.parkingStartTime() != null && within(visit.parkingStartTime(), from, to)
                    && !visit.parkingStartTime().isBefore(crossing.occurredAt())) {
                entrance = entrance.plus(Duration.between(crossing.occurredAt(), visit.parkingStartTime())); n++;
            }
        }
        for (var visit : scopedSessions) if (visit.exitTime() != null && visit.leaveSpaceTime() != null && within(visit.exitTime(), from, to)) {
            exit = exit.plus(Duration.between(visit.leaveSpaceTime(), visit.exitTime())); m++;
        }
        var traffic = counts.entrySet().stream().map(e -> {
            String[] parts = e.getKey().split("\u0000"); return new CoreOperationsView.HallTraffic(parts[0], LocalDate.parse(parts[1]), e.getValue());
        }).toList();
        Map<String, Long> monthCounts = new TreeMap<>();
        traffic.forEach(t -> monthCounts.merge(t.hallId() + "\u0000" + YearMonth.from(t.utcDate()), t.entries(), Long::sum));
        var months = monthCounts.entrySet().stream().map(e -> {
            String[] parts = e.getKey().split("\u0000"); return new CoreOperationsView.MonthlyHallTraffic(parts[0], YearMonth.parse(parts[1]), e.getValue());
        }).toList();
        return new CoreOperationsView.Statistics(from, to, points, traffic, months, n, n == 0 ? null : entrance.dividedBy(n), m, m == 0 ? null : exit.dividedBy(m));
    }
    private static boolean within(Instant at, Instant from, Instant to) { return !at.isBefore(from) && at.isBefore(to); }
}
