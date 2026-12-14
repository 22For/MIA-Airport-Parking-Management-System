/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import com.fasterxml.jackson.annotation.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.contract.Nullable;

/** Immutable, append-only operational evidence. Sequence shares the payment/exit audit order. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
    @JsonSubTypes.Type(value = CoreRecord.Traffic.class, name = "TRAFFIC"),
    @JsonSubTypes.Type(value = CoreRecord.Incident.class, name = "INCIDENT"),
    @JsonSubTypes.Type(value = CoreRecord.Decision.class, name = "DECISION"),
    @JsonSubTypes.Type(value = CoreRecord.Accrual.class, name = "ACCRUAL"),
    @JsonSubTypes.Type(value = CoreRecord.Invoice.class, name = "INVOICE"),
    @JsonSubTypes.Type(value = CoreRecord.Settlement.class, name = "SETTLEMENT"),
    @JsonSubTypes.Type(value = CoreRecord.ZoneChange.class, name = "ZONE_CHANGE"),
    @JsonSubTypes.Type(value = CoreRecord.SecurityReport.class, name = "SECURITY_REPORT"),
    @JsonSubTypes.Type(value = CoreRecord.FlightSchedule.class, name = "FLIGHT_SCHEDULE")
})
public sealed interface CoreRecord {
    UUID id(); Instant at(); long sequence();
    enum IncidentType { WRONG_BAY, ACCESSIBILITY_MISUSE, LATE_EXIT, NO_SHOW, UNAUTHORIZED_ENTRY, ENTRY_GATE_FAILURE, SECURITY_REPORT }
    enum Action { ACKNOWLEDGE, CONFIRM_FINE, WAIVE_FINE, CLEAR, EXTEND_EXIT }
    enum Capacity { NORMAL, WARNING, SUSPENDED }
    record Traffic(UUID id, Instant at, long sequence, UUID eventId, @Nullable UUID sessionId, String gateId,
            Instant occurredAt, boolean passed, boolean authorized, boolean arrivalDeadlineAdjusted) implements CoreRecord {
        public Traffic { base(id, at, sequence); Objects.requireNonNull(eventId); text(gateId); Objects.requireNonNull(occurredAt); }
    }
    record Incident(UUID id, Instant at, long sequence, IncidentType type, @Nullable UUID eventId, @Nullable UUID sessionId,
            @Nullable String spaceId, @Nullable String deviceId, @Nullable Vehicle vehicle, String detail,
            @Nullable UUID reviewId) implements CoreRecord {
        public Incident(UUID id, Instant at, long sequence, IncidentType type, UUID eventId, UUID sessionId,
                String spaceId, String deviceId, Vehicle vehicle, String detail) {
            this(id, at, sequence, type, eventId, sessionId, spaceId, deviceId, vehicle, detail, null);
        }
        public Incident { base(id, at, sequence); Objects.requireNonNull(type); text(detail); }
    }
    record Decision(UUID id, Instant at, long sequence, UUID incidentId, int expectedVersion, Action action,
            String operator, String note, BigDecimal fine, Currency currency, @Nullable Instant exitPermitUntil) implements CoreRecord {
        public Decision { base(id, at, sequence); Objects.requireNonNull(incidentId); Objects.requireNonNull(action);
            text(operator); text(note); money(fine, currency); if (expectedVersion < 0) throw new IllegalArgumentException("Negative version"); }
    }
    record Accrual(UUID id, Instant at, long sequence, UUID sessionId, String membershipNumber,
            MemberCategory category, BigDecimal amount, Currency currency, Instant dueAt) implements CoreRecord {
        public Accrual { base(id, at, sequence); Objects.requireNonNull(sessionId); text(membershipNumber);
            Objects.requireNonNull(category); money(amount, currency); Objects.requireNonNull(dueAt); }
    }
    record Invoice(UUID id, Instant at, long sequence, String membershipNumber, List<UUID> accrualIds,
            BigDecimal amount, Currency currency) implements CoreRecord {
        public Invoice { base(id, at, sequence); text(membershipNumber); accrualIds = List.copyOf(accrualIds);
            if (accrualIds.isEmpty() || new HashSet<>(accrualIds).size() != accrualIds.size()) throw new IllegalArgumentException("Invalid invoice lines");
            money(amount, currency); }
    }
    record Settlement(UUID id, Instant at, long sequence, UUID invoiceId, BigDecimal amount,
            Currency currency, boolean approved) implements CoreRecord {
        public Settlement { base(id, at, sequence); Objects.requireNonNull(invoiceId); money(amount, currency); }
    }
    record ZoneChange(UUID id, Instant at, long sequence, String zoneId, Capacity capacity,
            int total, int committed, int occupied, boolean occupiedBasis) implements CoreRecord {
        public ZoneChange(UUID id, Instant at, long sequence, String zoneId, Capacity capacity,
                int total, int committed, int occupied) {
            this(id, at, sequence, zoneId, capacity, total, committed, occupied, false);
        }
        public ZoneChange { base(id, at, sequence); text(zoneId); Objects.requireNonNull(capacity);
            if (total < 0 || committed < 0 || occupied < 0 || committed > total || occupied > committed)
                throw new IllegalArgumentException("Invalid zone counts"); }
    }
    record SecurityReport(UUID id, Instant at, long sequence, SecurityReportRequest request,
            UUID incidentId) implements CoreRecord {
        public SecurityReport {
            base(id, at, sequence); Objects.requireNonNull(request); Objects.requireNonNull(incidentId);
            if (!id.equals(request.requestId()) || id.equals(incidentId) || request.observedAt().isAfter(at))
                throw new IllegalArgumentException("Invalid patrol report audit");
        }
    }
    record FlightSchedule(UUID id, Instant at, long sequence, FlightScheduleUpdateRequest request) implements CoreRecord {
        public FlightSchedule {
            base(id, at, sequence); Objects.requireNonNull(request);
            if (!id.equals(request.requestId())) throw new IllegalArgumentException("Invalid timetable audit");
        }
        public FlightScheduleView view() { return new FlightScheduleView(request.expectedVersion() + 1, at, request.flights()); }
    }
    private static void base(UUID id, Instant at, long sequence) {
        Objects.requireNonNull(id); Objects.requireNonNull(at);
        if (sequence <= 0) throw new IllegalArgumentException("Invalid audit sequence");
    }
    private static void text(String value) {
        if (Objects.requireNonNull(value).isBlank()) throw new IllegalArgumentException("Blank value");
    }
    private static void money(BigDecimal value, Currency currency) {
        Objects.requireNonNull(value); Objects.requireNonNull(currency);
        if (value.signum() < 0 || value.stripTrailingZeros().scale() > currency.getDefaultFractionDigits())
            throw new IllegalArgumentException("Invalid monetary amount");
    }
}
