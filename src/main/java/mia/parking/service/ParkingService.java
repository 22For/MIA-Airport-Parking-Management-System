/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.service;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.contract.*;
import mia.parking.dto.*;
import mia.parking.device.*;
import mia.parking.gui.*;
import mia.parking.service.*;

public interface ParkingService {
 /** Name of the loaded airport, if supplied by its configuration. */
 default Optional<String> airportName() { return Optional.empty(); }
 /** Durable active/resolved incidents; legacy GUI previews have no incidents. */
 default List<AlertView> getAlerts() { return List.of(); }
 /** Configured Gate IDs for device binding; legacy services without a catalog return an empty list. */
 default List<String> getGateIds() { return List.of(); }
 /** Empty for legacy services without pricing; configured Core returns its immutable catalog. */
 default Optional<PricingCatalogView> pricingCatalog() { return Optional.empty(); }
 /** Legacy GUI fixtures can derive tabs from bays; Core also includes configured empty zones. */
 default List<ZoneView> getZones() {
     return dashboard().spaces().stream().map(s -> new ZoneView(s.zone(), s.floor())).distinct().toList();
 }
 /** An empty or unknown zone has no bays. */
 default List<SpaceView> getParkingSpaces(String zoneId) {
     Objects.requireNonNull(zoneId);
     return dashboard().spaces().stream().filter(s -> zoneId.equals(s.zone())).toList();
 }
 default List<DeviceView> getDevices() { return List.of(); }
 /** Configured destinations for the GUI selector; legacy mock services may override. */
 default List<Hall> halls() { return dashboard().spaces().stream().map(SpaceView::hall).distinct().toList(); }
 EntryResult enter(EntryRequest request);
 Optional<SessionView> findSession(UUID sessionId);
 DashboardView dashboard();
 PaymentResult pay(PaymentRequest request);
 /** Charge the visit identified by this lane's latest plate reading. Opening the gate requires a separate requestExit. */
 default PaymentResult payAtExit(PaymentRequest request, String gateId) {
     throw new ParkingException(ErrorCode.INVALID_STATE, "Exit payment is unavailable");
 }
 default SessionView readExitPlate(String gateId, String plate, String country) {
     throw new ParkingException(ErrorCode.INVALID_STATE, "Exit reader is unavailable");
 }
 default void requestExit(UUID sessionId, String gateId) {
     throw new ParkingException(ErrorCode.INVALID_STATE, "Exit authorization is unavailable in this implementation");
 }
 /** Immutable payment attempts, including declines; old fixtures have no payment history. */
 default List<Payment> getPayments(UUID sessionId) { return List.of(); }
 /** Disable prevents new assignment; never evicts an existing session. */
 void setSpaceOperation(String spaceId, OperationalStatus operation);
 Subscription subscribe(ParkingViewListener listener);
}
