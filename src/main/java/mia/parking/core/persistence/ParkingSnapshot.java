/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.time.Duration;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;
import java.util.List;
import java.util.Objects;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.ParkingSession;
import mia.parking.domain.ParkingSpaceState;
import mia.parking.domain.Payment;
import mia.parking.dto.CoreRecord;
import mia.parking.dto.EntryRequest;
import mia.parking.dto.EntryResult;
import mia.parking.dto.PaymentRequest;
import mia.parking.dto.PaymentResult;
import mia.parking.domain.MembershipEligibility;
import mia.parking.core.membership.MemberDirectory;

/** Core-owned persistence format, not a GUI/device DTO. Live device status is deliberately excluded. */
public record ParkingSnapshot(int formatVersion, String airportJson, String pricingJson,
        Duration arrivalWindow, Duration exitGrace, List<ParkingSpaceState> spaces,
        List<ParkingSession> sessions, List<AcceptedEntry> entries, List<DeviceEvent> events,
        List<AcceptedPayment> payments, List<ObservedExit> exits,
        List<MemberDirectory.Profile> members, List<SessionEligibility> sessionEligibility, OperationsSnapshot operations) {
    public static final int CURRENT_VERSION = 9;
    /** Recovery must not move simulated time backwards after an accelerated run. Scheduled flights are not observations. */
    public Instant latestObservation(Instant now) {
        var times = new java.util.ArrayList<Instant>(); times.add(Objects.requireNonNull(now));
        spaces.forEach(s -> times.add(s.updatedAt()));
        sessions.forEach(s -> { times.add(s.entryTime()); times.add(s.parkingStartTime()); times.add(s.leaveSpaceTime()); times.add(s.exitTime()); });
        events.forEach(e -> times.add(e.occurredAt())); payments.forEach(p -> times.add(p.attemptedAt()));
        operations.alerts().forEach(a -> { times.add(a.raisedAt()); times.add(a.resolvedAt()); });
        operations.updates().forEach(u -> times.add(u.occurredAt())); operations.purchases().forEach(p -> times.add(p.occurredAt()));
        operations.journal().forEach(r -> times.add(r.at()));
        return times.stream().filter(Objects::nonNull).max(java.util.Comparator.naturalOrder()).orElse(now);
    }
    public record SessionEligibility(UUID sessionId, MembershipEligibility eligibility) {
        public SessionEligibility { Objects.requireNonNull(sessionId); Objects.requireNonNull(eligibility); }
    }
    /** Older receipts keep their original billing basis. New receipts also pin the timetable used at entry. */
    public record AcceptedEntry(EntryRequest request, EntryResult result, Long timetableVersion, boolean billObservedParking) {
        public AcceptedEntry(EntryRequest request, EntryResult result) { this(request, result, null, false); }
        public AcceptedEntry { Objects.requireNonNull(request); Objects.requireNonNull(result); }
    }
    public record AcceptedPayment(PaymentRequest request, Payment payment, PaymentResult result, Instant attemptedAt, long sequence) {
        public AcceptedPayment {
            Objects.requireNonNull(request); Objects.requireNonNull(payment);
            Objects.requireNonNull(result); Objects.requireNonNull(attemptedAt);
            if (sequence <= 0) throw new IllegalArgumentException("Invalid payment audit sequence");
        }
    }
    /** Evidence at the physical observation time, including an unpaid or late departure. */
    public record ObservedExit(UUID eventId, UUID sessionId, String gateId, BigDecimal unpaidAtExit,
                               Currency currency, boolean afterDeadline, long sequence) {
        public ObservedExit {
            Objects.requireNonNull(eventId); Objects.requireNonNull(sessionId);
            Objects.requireNonNull(gateId); Objects.requireNonNull(unpaidAtExit); Objects.requireNonNull(currency);
            if (gateId.isBlank() || unpaidAtExit.signum() < 0 || sequence <= 0) throw new IllegalArgumentException("Invalid exit evidence");
        }
    }
    /** Source-compatible constructor for the pre-payment snapshot. */
    public ParkingSnapshot(int formatVersion, String airportJson, String pricingJson,
            Duration arrivalWindow, Duration exitGrace, List<ParkingSpaceState> spaces,
            List<ParkingSession> sessions, List<AcceptedEntry> entries, List<DeviceEvent> events) {
        this(formatVersion, airportJson, pricingJson, arrivalWindow, exitGrace, spaces, sessions, entries, events,
                List.of(), List.of());
    }
    /** Source-compatible constructor for the payment/exit snapshot. */
    public ParkingSnapshot(int formatVersion, String airportJson, String pricingJson,
            Duration arrivalWindow, Duration exitGrace, List<ParkingSpaceState> spaces,
            List<ParkingSession> sessions, List<AcceptedEntry> entries, List<DeviceEvent> events,
            List<AcceptedPayment> payments, List<ObservedExit> exits) {
        this(formatVersion, airportJson, pricingJson, arrivalWindow, exitGrace, spaces, sessions, entries, events,
                payments, exits, List.of(), List.of());
    }
    /** Source-compatible constructor for the version 3 membership snapshot. */
    public ParkingSnapshot(int formatVersion, String airportJson, String pricingJson,
            Duration arrivalWindow, Duration exitGrace, List<ParkingSpaceState> spaces,
            List<ParkingSession> sessions, List<AcceptedEntry> entries, List<DeviceEvent> events,
            List<AcceptedPayment> payments, List<ObservedExit> exits,
            List<MemberDirectory.Profile> members, List<SessionEligibility> sessionEligibility) {
        this(formatVersion, airportJson, pricingJson, arrivalWindow, exitGrace, spaces, sessions, entries, events,
                payments, exits, members, sessionEligibility, OperationsSnapshot.empty());
    }
    public ParkingSnapshot {
        if (formatVersion < 1 || formatVersion > CURRENT_VERSION)
            throw new IllegalArgumentException("Unsupported stored format: " + formatVersion);
        Objects.requireNonNull(airportJson); Objects.requireNonNull(pricingJson);
        Objects.requireNonNull(arrivalWindow); Objects.requireNonNull(exitGrace);
        spaces = List.copyOf(spaces); sessions = List.copyOf(sessions);
        entries = List.copyOf(entries); events = List.copyOf(events);
        payments = List.copyOf(payments == null && formatVersion < 2 ? List.of() : payments);
        exits = List.copyOf(exits == null && formatVersion < 2 ? List.of() : exits);
        members = List.copyOf(members == null && formatVersion < 3 ? List.of() : members);
        sessionEligibility = List.copyOf(sessionEligibility == null && formatVersion < 3 ? List.of() : sessionEligibility);
        if (operations == null && formatVersion < 4) operations = OperationsSnapshot.empty();
        Objects.requireNonNull(operations);
        if (formatVersion < 8 && (sessions.stream().anyMatch(s -> s.exitRouteGate() != null)
                || operations.journal().stream().anyMatch(r -> r instanceof CoreRecord.Incident i && i.reviewId() != null
                    || r instanceof CoreRecord.Decision d && d.action() == CoreRecord.Action.WAIVE_FINE)))
            throw new IllegalArgumentException("Exit routes and linked reviews require format 8");
        if (formatVersion < 7 && operations.journal().stream().anyMatch(r ->
                r instanceof mia.parking.dto.CoreRecord.ZoneChange z && z.occupiedBasis()))
            throw new IllegalArgumentException("Older snapshots cannot contain occupancy-based zone records");
        if (formatVersion < 6 && operations.journal().stream().anyMatch(r ->
                r instanceof mia.parking.dto.CoreRecord.SecurityReport || r instanceof mia.parking.dto.CoreRecord.FlightSchedule
                || r instanceof mia.parking.dto.CoreRecord.Incident i && i.type() == mia.parking.dto.CoreRecord.IncidentType.SECURITY_REPORT))
            throw new IllegalArgumentException("Older snapshots cannot contain managed schedules or patrol reports");
        if (formatVersion < 5 && !operations.journal().isEmpty())
            throw new IllegalArgumentException("Older snapshots cannot contain the operational journal");
        if (formatVersion < 4 && !operations.equals(OperationsSnapshot.empty()))
            throw new IllegalArgumentException("Older snapshots cannot contain operations records");
        if (formatVersion == 1 && (!payments.isEmpty() || !exits.isEmpty()))
            throw new IllegalArgumentException("Version 1 cannot contain payment/exit records");
        if (formatVersion < 3 && (!members.isEmpty() || !sessionEligibility.isEmpty()))
            throw new IllegalArgumentException("Older snapshots cannot contain member eligibility");
    }
}
