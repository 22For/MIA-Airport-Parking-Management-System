/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.service;

import java.time.*;
import java.util.*;
import mia.parking.dto.*;

/** Additive A/B/C contract: obtain it from the same EntryParkingService instance as ParkingService. */
public interface CoreOperationsService {
    /** Recent dispatches reconstructed from committed alerts and operations, newest first. */
    default List<SecurityNotice> patrolHistory() { return List.of(); }
    List<FlightView> getFlights();
    default FlightScheduleView getFlightSchedule() {
        throw new UnsupportedOperationException("Managed flight schedules are unavailable");
    }
    default FlightScheduleView updateFlightSchedule(FlightScheduleUpdateRequest request) {
        throw new UnsupportedOperationException("Managed flight schedules are unavailable");
    }
    default CoreRecord.SecurityReport reportSecurityObservation(SecurityReportRequest request) {
        throw new UnsupportedOperationException("Patrol reports are unavailable");
    }
    default List<CoreRecord.SecurityReport> getSecurityReports() {
        throw new UnsupportedOperationException("Patrol reports are unavailable");
    }
    List<CoreOperationsView.SpacePolicy> getSpacePolicies();
    List<CoreOperationsView.ZoneCapacity> getZoneCapacity();
    List<CoreOperationsView.IncidentStatus> getIncidents();
    CoreRecord.Decision resolveIncident(IncidentResolutionRequest request);
    List<CoreOperationsView.InvoiceStatus> getInvoices(String membershipNumber);
    CoreRecord.Settlement settleInvoice(UUID requestId, UUID invoiceId);
    List<CoreRecord> getOperationalRecords();
    /** Counts recorded entrance passages and confirmed exit observations by physical gate. */
    default List<CoreOperationsView.GateTraffic> getGateTraffic() {
        throw new UnsupportedOperationException("Gate traffic is not available from this implementation");
    }
    List<CoreOperationsView.VisitDetails> getVisitHistory(Instant fromInclusive, Instant toExclusive);
    CoreOperationsView.Statistics statistics(Instant fromInclusive, Instant toExclusive, Duration sampleInterval);
    /** Same UTC windows as statistics(); occupancy is scoped by physical bay, traffic/travel by assigned zone. */
    default CoreOperationsView.Statistics statisticsForZone(String zoneId, Instant fromInclusive,
            Instant toExclusive, Duration sampleInterval) {
        throw new UnsupportedOperationException("Zone history is not available from this implementation");
    }
    default OperationsDetailsView.BayDetails getBayDetails(String spaceId) {
        throw new UnsupportedOperationException("Bay details are not available from this implementation");
    }
    default OperationsDetailsView.SessionDetails getSessionDetails(UUID sessionId) {
        throw new UnsupportedOperationException("Session details are not available from this implementation");
    }
    void requestEntrance(UUID sessionId, String gateId);
}
