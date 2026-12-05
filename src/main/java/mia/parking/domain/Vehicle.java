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
/** Vehicle identity; does not imply registration. */
public record Vehicle(String plateNumber, String countryCode, VehicleKind kind) {
 public Vehicle(String plateNumber, String countryCode) { this(plateNumber, countryCode, VehicleKind.CAR); }
 public Vehicle {
  if (kind == null) kind = VehicleKind.CAR; // Legacy persisted vehicles had no category.
  Objects.requireNonNull(plateNumber, "plateNumber");
  if (plateNumber.isBlank()) throw new IllegalArgumentException("plateNumber is blank");
  Objects.requireNonNull(countryCode, "countryCode");
  if (countryCode.isBlank()) throw new IllegalArgumentException("countryCode is blank");
 
 }
}
