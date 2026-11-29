/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.util.*;
import mia.parking.core.AirportLayout;
import mia.parking.core.pricing.ConfiguredPricingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;

/** Reject inconsistent stored data instead of silently recovering an empty/free car park. */
public final class SnapshotValidator {
    private SnapshotValidator() {}

    public static void validate(ParkingSnapshot snapshot, AirportLayout layout, PricingConfig pricing) {
        var quote = new ConfiguredPricingService(pricing);
        Map<String, ParkingSpaceState> spaces = new HashMap<>();
        for (var space : snapshot.spaces()) require(spaces.put(space.spaceId(), space) == null, "Duplicate stored space");
        Set<String> expected = new HashSet<>();
        layout.bays().forEach(b -> expected.add(b.space().spaceId()));
        require(expected.equals(spaces.keySet()), "Stored spaces do not match the deployment layout");
        Map<UUID, ParkingSession> sessions = new HashMap<>();
        for (var session : snapshot.sessions()) {
            require(sessions.put(session.sessionId(), session) == null, "Duplicate stored session");
            require(spaces.containsKey(session.spaceId()), "Session references an unknown space");
            require(layout.halls().contains(session.hall()), "Session references an unknown hall");
            require(session.arrivalDeadline().equals(session.entryTime().plus(snapshot.arrivalWindow())), "Invalid arrival deadline");
            switch (session.status()) {
                case ASSIGNED -> require(session.parkingStartTime() == null && session.leaveSpaceTime() == null
                        && session.exitDeadline() == null && session.exitTime() == null, "Assigned session has parking timestamps");
                case PARKED, AWAITING_EXIT -> {
                    require(session.parkingStartTime() != null && !session.parkingStartTime().isBefore(session.entryTime())
                            && !session.parkingStartTime().isAfter(session.arrivalDeadline()), "Invalid parking start");
                    require(session.exitTime() == null, "Physical exit is not implemented in this persistence format");
                    if (session.status() == SessionStatus.PARKED)
                        require(session.leaveSpaceTime() == null && session.exitDeadline() == null, "Parked session has departure timestamps");
                    else require(session.leaveSpaceTime() != null && !session.leaveSpaceTime().isBefore(session.parkingStartTime())
                            && session.leaveSpaceTime().plus(snapshot.exitGrace()).equals(session.exitDeadline()), "Invalid departure timestamps");
                }
                default -> throw new PersistenceException("Unsupported saved session state: " + session.status());
            }
            quote.calculateCharge(session, session.parkingStartTime() == null ? session.entryTime() : session.parkingStartTime());
            if (session.status() != SessionStatus.AWAITING_EXIT) {
                var space = spaces.get(session.spaceId());
                require(session.sessionId().equals(space.sessionId()), "Session/space ownership mismatch");
                require(space.occupancy() == (session.status() == SessionStatus.ASSIGNED
                        ? OccupancyStatus.RESERVED : OccupancyStatus.OCCUPIED), "Session/space occupancy mismatch");
            }
        }
        for (var space : spaces.values()) {
            if (space.sessionId() == null) continue;
            var session = sessions.get(space.sessionId());
            require(session != null && session.spaceId().equals(space.spaceId())
                    && session.status() != SessionStatus.AWAITING_EXIT, "Stored space references an inactive/missing session");
        }
        Set<UUID> requestIds = new HashSet<>(), assignedSessions = new HashSet<>();
        for (var accepted : snapshot.entries()) {
            var request = accepted.request(); var result = accepted.result();
            require(requestIds.add(request.requestId()) && assignedSessions.add(result.sessionId()), "Duplicate accepted request/session");
            var session = sessions.get(result.sessionId());
            require(session != null && session.spaceId().equals(result.spaceId())
                    && session.arrivalDeadline().equals(result.arrivalDeadline())
                    && session.plannedDuration().equals(result.resolvedDuration()), "Accepted result/session mismatch");
            require(session.vehicle().equals(request.vehicle()) && session.hall().equals(request.hall())
                    && session.flightNumber().equals(request.flightNumber()) && session.airline().equals(request.airline())
                    && session.chargingRequired() == request.chargingRequired()
                    && session.accessibilityRequired() == request.accessibilityRequired()
                    && Objects.equals(session.membershipNumber(), request.membershipNumber())
                    && session.selectedTariffOptionId().equals(quote.resolveOption(request).id()), "Accepted request/session mismatch");
        }
        require(assignedSessions.equals(sessions.keySet()), "Missing accepted entry replay data");
        Set<UUID> eventIds = new HashSet<>(), arrived = new HashSet<>(), left = new HashSet<>();
        for (var event : snapshot.events()) {
            require(eventIds.add(event.eventId()), "Duplicate stored event");
            var session = sessions.get(event.sessionId());
            require(session != null && session.spaceId().equals(event.spaceId()), "Stored event/session mismatch");
            if (event.type() == DeviceEventType.SPACE_ARRIVED)
                require(arrived.add(session.sessionId()) && event.occurredAt().equals(session.parkingStartTime()), "Invalid arrival replay data");
            else if (event.type() == DeviceEventType.SPACE_LEFT)
                require(left.add(session.sessionId()) && event.occurredAt().equals(session.leaveSpaceTime()), "Invalid departure replay data");
            else throw new PersistenceException("Unsupported stored device event");
        }
        for (var session : sessions.values()) {
            require(arrived.contains(session.sessionId()) == (session.status() != SessionStatus.ASSIGNED), "Missing/extra arrival event");
            require(left.contains(session.sessionId()) == (session.status() == SessionStatus.AWAITING_EXIT), "Missing/extra departure event");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new PersistenceException(message);
    }
}
