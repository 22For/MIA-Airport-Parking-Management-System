/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import java.time.Instant;
import java.util.*;
import mia.parking.core.persistence.ParkingSnapshot;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.DeviceEventType;
import mia.parking.domain.PaymentStatus;
import mia.parking.dto.CoreRecord;

/** The same sensor evidence is used for live charges and for replaying a receipt at its original sequence. */
public final class ObservedParking {
    private record Departure(UUID visit, String bay, String sensor, Instant at) {}
    public record Stay(UUID visit, long sequence, ParkingTime.Interval time) {}
    private final Set<UUID> enabled = new HashSet<>();
    private final Map<UUID, List<Stay>> byVisit = new HashMap<>();
    private final Map<UUID, NavigableSet<Long>> settlements = new HashMap<>();
    private final Map<UUID, Long> exits = new HashMap<>();

    public void enable(UUID visit) { enabled.add(visit); }
    public boolean enabled(UUID visit) { return enabled.contains(visit); }

    public void recordSettlement(UUID visit, long sequence) {
        if (enabled(visit)) settlements.computeIfAbsent(visit, ignored -> new TreeSet<>()).add(sequence);
    }

    public void recordExit(UUID visit, long sequence) {
        if (enabled(visit)) exits.put(visit, sequence);
    }

    public Stay confirmed(CoreRecord.Incident incident, DeviceEvent arrival, DeviceEvent departure, long sequence) {
        if (incident.type() != CoreRecord.IncidentType.WRONG_BAY || !enabled(incident.sessionId())
                || arrival == null || departure == null || !departure.occurredAt().isAfter(incident.at())) return null;
        if (arrival.vehicle() == null && departure.vehicle() == null) return null;
        if (arrival.vehicle() != null && !arrival.vehicle().equals(incident.vehicle())
                || departure.vehicle() != null && !departure.vehicle().equals(incident.vehicle()))
            throw new IllegalArgumentException("Vehicle differs between the wrong-bay evidence and the incident");
        return new Stay(incident.sessionId(), sequence, new ParkingTime.Interval(incident.at(), departure.occurredAt()));
    }

    public void add(Stay stay) {
        if (stay != null) byVisit.computeIfAbsent(stay.visit(), ignored -> new ArrayList<>()).add(stay);
    }

    public List<ParkingTime.Interval> intervals(UUID visit, Instant asOf, long beforeSequence) {
        var stays = byVisit.get(visit);
        if (stays == null) return List.of();
        long cutoff = Math.min(beforeSequence, exits.getOrDefault(visit, Long.MAX_VALUE));
        return stays.stream().filter(s -> s.sequence() < cutoff && !s.time().to().isAfter(asOf))
                .map(this::interval).toList();
    }

    public ParkingTime.Interval interval(Stay stay) {
        var receipts = settlements.get(stay.visit());
        Long prior = receipts == null ? null : receipts.lower(stay.sequence());
        return new ParkingTime.Interval(stay.time().from(), stay.time().to(), prior == null ? 0L : prior);
    }

    public static ObservedParking restore(ParkingSnapshot snapshot) {
        var result = new ObservedParking();
        for (var entry : snapshot.entries()) if (entry.billObservedParking()) result.enable(entry.result().sessionId());
        for (var paid : snapshot.payments()) if (paid.payment().status() == PaymentStatus.PAID)
            result.recordSettlement(paid.payment().sessionId(), paid.sequence());
        for (var exit : snapshot.exits()) result.recordExit(exit.sessionId(), exit.sequence());
        Map<UUID, CoreRecord.Incident> incidents = new HashMap<>();
        for (var record : snapshot.operations().journal()) {
            if (record instanceof CoreRecord.Accrual a) result.recordSettlement(a.sessionId(), a.sequence());
            if (record instanceof CoreRecord.Incident i && i.type() == CoreRecord.IncidentType.WRONG_BAY
                    && result.enabled(i.sessionId())) incidents.put(i.id(), i);
        }
        if (incidents.isEmpty()) return result;
        Map<UUID, DeviceEvent> arrivals = new HashMap<>();
        Map<Departure, DeviceEvent> departures = new HashMap<>();
        for (var event : snapshot.events()) {
            if (event.type() == DeviceEventType.SPACE_ARRIVED) arrivals.put(event.eventId(), event);
            if (event.type() == DeviceEventType.SPACE_LEFT) {
                var key = new Departure(event.sessionId(), event.spaceId(), event.deviceId(), event.occurredAt());
                departures.merge(key, event, (first, next) -> first.vehicle() != null ? first : next);
            }
        }
        for (var record : snapshot.operations().journal()) {
            if (!(record instanceof CoreRecord.Decision d) || d.action() != CoreRecord.Action.CLEAR
                    || !d.operator().startsWith("SENSOR:")) continue;
            var i = incidents.get(d.incidentId());
            if (i == null) continue;
            var key = new Departure(i.sessionId(), i.spaceId(), d.operator().substring("SENSOR:".length()), d.at());
            result.add(result.confirmed(i, arrivals.get(i.eventId()), departures.get(key), d.sequence()));
        }
        return result;
    }
}
