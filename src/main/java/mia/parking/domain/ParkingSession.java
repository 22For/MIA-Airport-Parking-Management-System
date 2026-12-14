/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.domain;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.contract.*;
/** Core snapshot; lifecycle and timestamp consistency validated by Core. */
public record ParkingSession(UUID sessionId, Vehicle vehicle, @Nullable UUID registeredUserId, @Nullable String membershipNumber, @Nullable String flightNumber, Hall hall, @Nullable String airline, Duration plannedDuration, boolean chargingRequired, boolean accessibilityRequired, String spaceId, SessionStatus status, Instant entryTime, Instant arrivalDeadline, @Nullable Instant parkingStartTime, @Nullable Instant leaveSpaceTime, @Nullable Instant exitDeadline, @Nullable Instant exitTime, @Nullable String pricingSchemeId, @Nullable String selectedTariffOptionId, @Nullable String exitRouteGate) {
 public ParkingSession(UUID sessionId, Vehicle vehicle, UUID registeredUserId, String membershipNumber,
         String flightNumber, Hall hall, String airline, Duration plannedDuration, boolean chargingRequired,
         boolean accessibilityRequired, String spaceId, SessionStatus status, Instant entryTime, Instant arrivalDeadline,
         Instant parkingStartTime, Instant leaveSpaceTime, Instant exitDeadline, Instant exitTime,
         String pricingSchemeId, String selectedTariffOptionId) {
  this(sessionId, vehicle, registeredUserId, membershipNumber, flightNumber, hall, airline, plannedDuration,
          chargingRequired, accessibilityRequired, spaceId, status, entryTime, arrivalDeadline, parkingStartTime,
          leaveSpaceTime, exitDeadline, exitTime, pricingSchemeId, selectedTariffOptionId, null);
 }
 /** Older fixtures have no tariff binding; configured pricing requires both IDs. */
 public ParkingSession(UUID sessionId, Vehicle vehicle, UUID registeredUserId, String membershipNumber,
         String flightNumber, Hall hall, String airline, Duration plannedDuration, boolean chargingRequired,
         boolean accessibilityRequired, String spaceId, SessionStatus status, Instant entryTime,
         Instant arrivalDeadline, Instant parkingStartTime, Instant leaveSpaceTime, Instant exitDeadline, Instant exitTime) {
  this(sessionId, vehicle, registeredUserId, membershipNumber, flightNumber, hall, airline, plannedDuration,
          chargingRequired, accessibilityRequired, spaceId, status, entryTime, arrivalDeadline,
          parkingStartTime, leaveSpaceTime, exitDeadline, exitTime, null, null);
 }
 public ParkingSession {
  Objects.requireNonNull(sessionId, "sessionId");
  Objects.requireNonNull(vehicle, "vehicle");
  if (flightNumber != null && flightNumber.isBlank()) throw new IllegalArgumentException("flightNumber is blank");
  Objects.requireNonNull(hall, "hall");
  if (airline != null && airline.isBlank()) throw new IllegalArgumentException("airline is blank");
  Objects.requireNonNull(plannedDuration, "plannedDuration");
  Objects.requireNonNull(spaceId, "spaceId");
  if (spaceId.isBlank()) throw new IllegalArgumentException("spaceId is blank");
  Objects.requireNonNull(status, "status");
  Objects.requireNonNull(entryTime, "entryTime");
  Objects.requireNonNull(arrivalDeadline, "arrivalDeadline");
  if ((pricingSchemeId == null) != (selectedTariffOptionId == null))
   throw new IllegalArgumentException("pricing scheme and option must be supplied together");
  if (pricingSchemeId != null && (pricingSchemeId.isBlank() || selectedTariffOptionId.isBlank()))
   throw new IllegalArgumentException("pricing identifiers are blank");
 
 }
}
