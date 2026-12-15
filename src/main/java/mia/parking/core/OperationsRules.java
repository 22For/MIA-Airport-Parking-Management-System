/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;

/** Optional airport.operations section. Old layouts retain their existing all-purpose bays. */
public record OperationsRules(int warningPercent, int stopPercent, Duration longStayThreshold,
        Duration urgentDepartureWindow, Duration dispersionWindow, int drivingMetresPerSecond,
        Duration arrivalBuffer, boolean automaticMemberSettlement, Map<String, BayRule> groups,
        List<FlightView> flights, Map<String, BigDecimal> fines) {
    public record BayRule(BayUse use, Set<VehicleKind> vehicles) {
        public BayRule { Objects.requireNonNull(use); vehicles = Set.copyOf(vehicles);
            if (vehicles.isEmpty()) throw new IllegalArgumentException("A group needs at least one vehicle category"); }
    }
    public record Destination(Hall hall, String flightNumber, String airline, boolean urgent, boolean preferFar) {}
    public OperationsRules {
        if (warningPercent <= 0 || warningPercent >= stopPercent || stopPercent > 100 || drivingMetresPerSecond <= 0)
            throw new IllegalArgumentException("Invalid capacity thresholds or driving speed");
        for (Duration d : List.of(longStayThreshold, urgentDepartureWindow, dispersionWindow, arrivalBuffer))
            if (d.isNegative() || d.isZero()) throw new IllegalArgumentException("Durations must be positive");
        groups = Map.copyOf(groups); flights = List.copyOf(flights); fines = Map.copyOf(fines);
        var ids = new HashSet<String>();
        for (FlightView flight : flights) if (!ids.add(flight.flightNumber())) throw new IllegalArgumentException("Duplicate flight");
        for (var e : fines.entrySet()) {
            if (!Set.of("WRONG_BAY", "ACCESSIBILITY_MISUSE", "LATE_EXIT").contains(e.getKey()) || e.getValue().signum() < 0
                    || e.getValue().stripTrailingZeros().scale() > 2) throw new IllegalArgumentException("Invalid fine rule");
        }
    }
    public static OperationsRules legacy() {
        return new OperationsRules(80, 90, Duration.ofDays(3), Duration.ofHours(2), Duration.ofMinutes(2),
                5, Duration.ofMinutes(2), false, Map.of(), List.of(), Map.of());
    }

    OperationsRules withFlights(List<FlightView> timetable) {
        return new OperationsRules(warningPercent, stopPercent, longStayThreshold, urgentDepartureWindow,
                dispersionWindow, drivingMetresPerSecond, arrivalBuffer, automaticMemberSettlement, groups, timetable, fines);
    }

    public CoreRecord.Capacity capacityFor(int total, int used) {
        if (total > 0 && used * 100L >= (long) total * stopPercent) return CoreRecord.Capacity.SUSPENDED;
        if (total > 0 && used * 100L >= (long) total * warningPercent) return CoreRecord.Capacity.WARNING;
        return CoreRecord.Capacity.NORMAL;
    }
    public BayRule rule(String group) { return groups.getOrDefault(group,
            new BayRule(BayUse.GENERAL, Set.of(VehicleKind.CAR, VehicleKind.MOTORCYCLE))); }
    public void validate(AirportLayout layout) {
        Set<String> configured = new HashSet<>(); layout.bays().forEach(b -> configured.add(b.group().groupId()));
        if (!configured.containsAll(groups.keySet()) || (!groups.isEmpty() && !groups.keySet().equals(configured)))
            throw new IllegalArgumentException("operations.groups must describe every configured group, or be empty for legacy layouts");
        if (flights.stream().anyMatch(f -> !layout.halls().contains(f.hall()))) throw new IllegalArgumentException("Unknown flight hall");
    }
    public Destination destination(EntryRequest request, AirportLayout layout, Instant at) {
        return destination(request, layout, at, flights);
    }
    public Destination destination(EntryRequest request, AirportLayout layout, Instant at, List<FlightView> flights) {
        FlightView flight = flights.stream().filter(f -> f.flightNumber().equals(request.flightNumber())).findFirst().orElse(null);
        if (flight == null && request.flightNumber() != null && !flights.isEmpty())
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown flight in this airport catalog");
        if (flight == null && request.hall() == null && request.airline() != null) {
            flight = flights.stream().filter(f -> f.airline().equals(request.airline()) && !f.scheduledAt().isBefore(at))
                    .min(Comparator.comparing(FlightView::scheduledAt).thenComparing(FlightView::flightNumber)).orElse(null);
            if (flight == null) throw new ParkingException(ErrorCode.INVALID_REQUEST,
                    "No upcoming flight for " + request.airline() + " at the simulation time. Select a hall or update the Flight Timetable.");
        }
        Hall hall = flight != null ? flight.hall() : request.hall();
        if (hall == null || !layout.halls().contains(hall)) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Destination cannot be resolved");
        if (flight != null && ((request.hall() != null && !request.hall().equals(flight.hall()))
                || (request.airline() != null && !request.airline().equals(flight.airline()))))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Flight, hall and airline disagree");
        boolean urgent = flight != null && flight.departure() && !flight.scheduledAt().isBefore(at)
                && !flight.scheduledAt().isAfter(at.plus(urgentDepartureWindow));
        return new Destination(hall, flight == null ? request.flightNumber() : flight.flightNumber(),
                flight == null ? request.airline() : flight.airline(), urgent, flight != null && !urgent);
    }
    public Duration arrivalWindow(AirportLayout.Bay bay, String entrance, Duration fallback) {
        if (entrance == null) return fallback;
        Integer distance = bay.group().distancesToGates().get(entrance);
        if (distance == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown entrance Gate ID");
        return arrivalBuffer.plusSeconds(((long) distance + drivingMetresPerSecond - 1) / drivingMetresPerSecond);
    }
}
