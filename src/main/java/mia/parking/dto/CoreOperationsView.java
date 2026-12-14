/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.contract.Nullable;

/** Additional queries for C; legacy SpaceView and SessionView constructors remain unchanged. */
public final class CoreOperationsView {
    private CoreOperationsView() {}
    public record ZoneCapacity(String zoneId, int total, int occupied, int reserved, int disabled,
            int committed, CoreRecord.Capacity capacity) {}
    public record SpacePolicy(String spaceId, BayUse use, Set<VehicleKind> vehicles) {
        public SpacePolicy { vehicles = Set.copyOf(vehicles); }
    }
    public record IncidentStatus(CoreRecord.Incident incident, int version, boolean cleared,
            boolean fineConfirmed, BigDecimal fine, boolean fineWaived, boolean exitReviewPending, boolean departed) {
        public IncidentStatus(CoreRecord.Incident incident, int version, boolean cleared, boolean fineConfirmed, BigDecimal fine) {
            this(incident, version, cleared, fineConfirmed, fine, false, false, false);
        }
    }
    public record InvoiceStatus(CoreRecord.Invoice invoice, boolean paid, int attempts) {}
    public record GateTraffic(String gateId, long entered, long exited) {}
    public record OccupancyPoint(Instant at, int occupied, int reserved, int total) {}
    public record HallTraffic(String hallId, LocalDate utcDate, long entries) {}
    public record MonthlyHallTraffic(String hallId, YearMonth utcMonth, long entries) {}
    public record VisitDetails(ParkingSession session, EntryRequest originalRequest, @Nullable String entranceGateId,
            @Nullable Instant entrancePassedAt, @Nullable String exitGateId, BigDecimal confirmedFines, BigDecimal deferredAmount) {}
    public record Statistics(Instant from, Instant to, List<OccupancyPoint> occupancy,
            List<HallTraffic> dailyHallTraffic, List<MonthlyHallTraffic> monthlyHallTraffic, long entranceTravelSamples, @Nullable Duration averageEntranceToBay,
            long exitTravelSamples, @Nullable Duration averageBayToExit) {
        public Statistics { occupancy = List.copyOf(occupancy); dailyHallTraffic = List.copyOf(dailyHallTraffic); monthlyHallTraffic = List.copyOf(monthlyHallTraffic); }
    }
}
