/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.contract.*;
/** Input accepted by ParkingService. */
public record EntryRequest(UUID requestId, Vehicle vehicle, @Nullable String flightNumber, @Nullable Hall hall, @Nullable String airline, @Nullable Duration requestedDuration, @Nullable String membershipNumber, boolean chargingRequired, boolean accessibilityRequired, @Nullable String selectedTariffOptionId, @Nullable String entranceGateId) {
 public EntryRequest(UUID requestId, Vehicle vehicle, String flightNumber, Hall hall, String airline,
         Duration requestedDuration, String membershipNumber, boolean chargingRequired, boolean accessibilityRequired,
         String selectedTariffOptionId) {
  this(requestId, vehicle, flightNumber, hall, airline, requestedDuration, membershipNumber,
          chargingRequired, accessibilityRequired, selectedTariffOptionId, null);
 }
 /** Source-compatible constructor for existing device and GUI callers. */
 public EntryRequest(UUID requestId, Vehicle vehicle, String flightNumber, Hall hall, String airline,
         Duration requestedDuration, String membershipNumber, boolean chargingRequired, boolean accessibilityRequired) {
  this(requestId, vehicle, flightNumber, hall, airline, requestedDuration, membershipNumber,
          chargingRequired, accessibilityRequired, null);
 }
 public EntryRequest {
  Objects.requireNonNull(requestId, "requestId");
  Objects.requireNonNull(vehicle, "vehicle");
  if (flightNumber == null && hall == null && airline == null) throw new IllegalArgumentException("Supply a flight, hall or airline");
  if (flightNumber != null && flightNumber.isBlank()) throw new IllegalArgumentException("flightNumber is blank");
  if (airline != null && airline.isBlank()) throw new IllegalArgumentException("airline is blank");
  if (entranceGateId != null && entranceGateId.isBlank()) throw new IllegalArgumentException("entranceGateId is blank");
 if(requestedDuration != null && (requestedDuration.isNegative() || requestedDuration.isZero())) throw new IllegalArgumentException("duration must be positive");
 if (selectedTariffOptionId != null && selectedTariffOptionId.isBlank()) throw new IllegalArgumentException("selectedTariffOptionId is blank");
 }
}
