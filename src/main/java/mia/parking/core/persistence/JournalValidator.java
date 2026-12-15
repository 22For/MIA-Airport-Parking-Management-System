/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import mia.parking.core.*;
import mia.parking.core.pricing.*;
import mia.parking.domain.*;
import mia.parking.dto.*;

/** Replay financial and operational references before recovery or archive restoration. */
final class JournalValidator {
    private JournalValidator() {}
    static void validate(ParkingSnapshot snapshot, AirportLayout layout, PricingConfig pricing,
            Map<UUID, ParkingSession> sessions, Map<UUID, MembershipEligibility> eligibility, ObservedParking observedParking) {
        CoreJournal replay = new CoreJournal(); Set<UUID> crossed = new HashSet<>(), invoiced = new HashSet<>(), trafficEvents = new HashSet<>();
        Map<UUID, mia.parking.device.DeviceEvent> events = new HashMap<>(); snapshot.events().forEach(e -> events.put(e.eventId(), e));
        ConfiguredPricingService quote = new ConfiguredPricingService(pricing);
        for (CoreRecord record : snapshot.operations().journal().stream().sorted(Comparator.comparingLong(CoreRecord::sequence)).toList()) {
            require(replay.find(record.id()).isEmpty(), "Duplicate operational ID");
            switch (record) {
                case CoreRecord.Traffic t -> {
                    var event = events.get(t.eventId());
                    require(event != null && trafficEvents.add(t.eventId()) && layout.gates().contains(t.gateId()) && event.spaceId() == null && event.vehicle() != null
                            && event.occurredAt().equals(t.occurredAt()) && !t.occurredAt().isAfter(t.at()) && Objects.equals(event.sessionId(), t.sessionId())
                            && event.type() == (t.passed() ? DeviceEventType.ENTRY_PASSED : DeviceEventType.ENTRY_DETECTED), "Invalid entrance audit");
                    if (!t.passed()) require(t.sessionId() == null && !t.authorized() && !t.arrivalDeadlineAdjusted(), "Detection cannot authorize a passage");
                    else if (t.sessionId() != null) {
                        var visit = sessions.get(t.sessionId());
                        require(visit != null && crossed.add(t.sessionId()) && event.vehicle().equals(visit.vehicle())
                                && !t.occurredAt().isBefore(visit.entryTime())
                                && (visit.parkingStartTime() == null || !t.occurredAt().isAfter(visit.parkingStartTime())), "Invalid actual entrance time/vehicle");
                        require(!t.authorized() || !t.occurredAt().isAfter(visit.arrivalDeadline()), "Expired entrance marked authorized");
                        if (t.arrivalDeadlineAdjusted()) {
                            var accepted = snapshot.entries().stream().filter(e -> e.result().sessionId().equals(t.sessionId())).findFirst().orElseThrow();
                            require(!t.occurredAt().isAfter(accepted.result().arrivalDeadline()), "Expired reservation cannot gain a new arrival window");
                        }
                    } else require(!t.authorized() && !t.arrivalDeadlineAdjusted(), "Unidentified passage cannot be authorized");
                }
                case CoreRecord.Incident i -> {
                    var visit = i.sessionId() == null ? null : sessions.get(i.sessionId());
                    require(i.sessionId() == null || visit != null, "Incident has no visit");
                    if (i.reviewId() != null) require(CoreJournal.physical(i.type())
                            && replay.patrolCase(i.sessionId(), i.spaceId(), i.type().name(), i.at()).filter(i.reviewId()::equals).isPresent(),
                            "Invalid patrol/sensor case link");
                    if (CoreJournal.physical(i.type())) {
                        var event = events.get(i.eventId());
                        require(visit != null && event != null && event.type() == DeviceEventType.SPACE_ARRIVED
                                && event.sessionId().equals(i.sessionId()) && Objects.equals(event.spaceId(), i.spaceId()) && event.deviceId().equals(i.deviceId())
                                && event.occurredAt().equals(i.at()) && visit.vehicle().equals(i.vehicle()) && !visit.spaceId().equals(i.spaceId())
                                && snapshot.spaces().stream().anyMatch(s -> s.spaceId().equals(i.spaceId())), "Invalid physical incident");
                        if (i.type() == CoreRecord.IncidentType.ACCESSIBILITY_MISUSE) require(!visit.accessibilityRequired()
                                && layout.bays().stream().anyMatch(b -> b.space().spaceId().equals(i.spaceId()) && b.space().accessible()), "Invalid accessible-bay incident");
                        require(replay.incidents().stream().noneMatch(s -> !s.cleared() && s.incident().type() == i.type()
                                && Objects.equals(s.incident().sessionId(), i.sessionId()) && Objects.equals(s.incident().spaceId(), i.spaceId())), "Duplicate active intrusion");
                    } else if (i.type() == CoreRecord.IncidentType.SECURITY_REPORT) {
                        var report = replay.securityReport(i.id()).orElse(null);
                        require(report != null && i.eventId() == null && i.deviceId() == null
                                && report.at().equals(i.at()) && report.sequence() + 1 == i.sequence()
                                && Objects.equals(report.request().sessionId(), i.sessionId())
                                && Objects.equals(report.request().spaceId(), i.spaceId())
                                && Objects.equals(visit == null ? null : visit.vehicle(), i.vehicle())
                                && i.detail().equals(report.request().type() + " reported by " + report.request().operator() + ": " + report.request().note()),
                                "Patrol incident has no matching report");
                    } else if (i.type() == CoreRecord.IncidentType.NO_SHOW) {
                        require(visit != null && visit.parkingStartTime() == null && i.at().isAfter(visit.arrivalDeadline())
                                && snapshot.operations().alerts().stream().anyMatch(a -> a.type() == AlertView.Type.ARRIVAL_TIMEOUT && visit.sessionId().equals(a.sessionId())), "Invalid no-show incident");
                    } else if (i.type() == CoreRecord.IncidentType.LATE_EXIT) {
                        require(visit != null && visit.exitDeadline() != null && i.at().isAfter(visit.exitDeadline())
                                && i.eventId() == null && i.spaceId() == null, "Invalid late-exit incident");
                        require(replay.of(CoreRecord.Incident.class).stream().noneMatch(old -> old.type() == i.type() && i.sessionId().equals(old.sessionId())), "Duplicate late-exit incident");
                    } else if (i.type() == CoreRecord.IncidentType.UNAUTHORIZED_ENTRY) {
                        require(replay.of(CoreRecord.Traffic.class).stream().anyMatch(t -> t.eventId().equals(i.eventId()) && t.passed() && !t.authorized()), "No unauthorized passage evidence");
                    } else require(i.deviceId() != null && !i.deviceId().isBlank() && i.spaceId() == null, "Invalid entrance gate failure");
                }
                case CoreRecord.Decision d -> {
                    var incident = replay.find(d.incidentId()).filter(CoreRecord.Incident.class::isInstance).map(CoreRecord.Incident.class::cast).orElse(null);
                    require(incident != null && !d.at().isBefore(incident.at()) && d.currency().equals(pricing.currency()), "Invalid incident decision");
                    var state = replay.status(incident);
                    require(state.version() == d.expectedVersion(), "Broken incident decision sequence");
                    if (d.action() == CoreRecord.Action.WAIVE_FINE || d.action() == CoreRecord.Action.CONFIRM_FINE)
                        require(incident.reviewId() == null && !state.fineWaived() && !state.fineConfirmed()
                                && Set.of("WRONG_BAY", "ACCESSIBILITY_MISUSE", "LATE_EXIT").contains(replay.fineRule(incident)), "Case already adjudicated or ineligible");
                    if (d.action() == CoreRecord.Action.CONFIRM_FINE) {
                        BigDecimal configured = layout.operations().fines().get(replay.fineRule(incident));
                        require(configured != null && configured.signum() > 0 && configured.compareTo(d.fine()) == 0 && !state.fineConfirmed()
                                && incident.sessionId() != null, "Invalid or duplicate fine");
                    } else require(d.fine().signum() == 0, "Non-fine action has an amount");
                    if (d.action() == CoreRecord.Action.CLEAR) require(!state.cleared(), "Duplicate clearance");
                    if (d.action() == CoreRecord.Action.EXTEND_EXIT) require((incident.type() == CoreRecord.IncidentType.LATE_EXIT || incident.type() == CoreRecord.IncidentType.NO_SHOW) && d.exitPermitUntil() != null
                            && d.exitPermitUntil().isAfter(d.at()) && !d.exitPermitUntil().isAfter(d.at().plus(snapshot.exitGrace())), "Invalid exit extension");
                    else require(d.exitPermitUntil() == null, "Unexpected exit extension");
                    if (d.operator().startsWith("SENSOR:")) require(d.action() == CoreRecord.Action.CLEAR && events.values().stream().anyMatch(e ->
                            e.type() == DeviceEventType.SPACE_LEFT && Objects.equals(e.sessionId(), incident.sessionId()) && Objects.equals(e.spaceId(), incident.spaceId())
                            && ("SENSOR:" + e.deviceId()).equals(d.operator()) && e.occurredAt().equals(d.at())), "Sensor clearance has no departure evidence");
                }
                case CoreRecord.Accrual a -> {
                    var visit = sessions.get(a.sessionId()); var member = eligibility.get(a.sessionId());
                    require(layout.operations().automaticMemberSettlement() && pricing.schemaVersion() == 2 && visit != null && member != null
                            && member.category() != MemberCategory.PROFESSIONAL_TRANSPORT && member.category() == a.category() && member.membershipNumber().equals(a.membershipNumber())
                            && a.currency().equals(pricing.currency()) && a.amount().signum() > 0, "Invalid member accrual");
                    var intervals = observedParking.intervals(a.sessionId(), a.at(), a.sequence());
                    Instant end = ParkingTime.lastDeparture(visit, intervals);
                    require(end != null && !a.at().isBefore(end), "Member accrual precedes parking completion");
                    var parts = quote.explain(visit, a.at(), member, intervals);
                    var posted = replay.accrued(a.sessionId()).add(a.amount());
                    // Historical staff invoices may already include overtime. Honor the amount actually posted.
                    require(posted.compareTo(parts.memberSettlement(member.category())) == 0
                            || !observedParking.enabled(a.sessionId()) && posted.compareTo(parts.total()) == 0,
                            "Invalid member accrual amount");
                    Instant due = a.category() == MemberCategory.SUBSCRIBER ? a.at()
                            : end.atZone(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant();
                    require(a.dueAt().equals(due), "Invalid monthly billing period");
                }
                case CoreRecord.Invoice i -> {
                    BigDecimal total = BigDecimal.ZERO; String group = null;
                    for (UUID id : i.accrualIds()) {
                        var item = replay.find(id).filter(CoreRecord.Accrual.class::isInstance).map(CoreRecord.Accrual.class::cast).orElse(null);
                        require(item != null && invoiced.add(id) && item.membershipNumber().equals(i.membershipNumber()) && item.currency().equals(i.currency())
                                && !item.dueAt().isAfter(i.at()) && !item.at().isAfter(i.at()), "Invalid/duplicated invoice line");
                        String period = item.category() == MemberCategory.SUBSCRIBER ? item.sessionId().toString() : item.dueAt().toString();
                        require(group == null || group.equals(period), "Invoice mixes billing periods"); group = period; total = total.add(item.amount());
                    }
                    require(total.compareTo(i.amount()) == 0, "Invoice total mismatch");
                }
                case CoreRecord.Settlement s -> {
                    var invoice = replay.find(s.invoiceId()).filter(CoreRecord.Invoice.class::isInstance).map(CoreRecord.Invoice.class::cast).orElse(null);
                    require(invoice != null && !s.at().isBefore(invoice.at()) && !replay.paid(s.invoiceId())
                            && invoice.amount().compareTo(s.amount()) == 0 && invoice.currency().equals(s.currency()), "Invalid/duplicate member settlement");
                }
                case CoreRecord.SecurityReport r -> {
                    var request = r.request();
                    var visit = request.sessionId() == null ? null : sessions.get(request.sessionId());
                    require(request.sessionId() == null || visit != null, "Patrol report has no visit");
                    require(visit == null || (!request.observedAt().isBefore(visit.entryTime())
                            && (visit.exitTime() == null || !request.observedAt().isAfter(visit.exitTime()))), "Invalid patrol observation time");
                    require(request.spaceId() == null || snapshot.spaces().stream().anyMatch(s -> s.spaceId().equals(request.spaceId())), "Unknown patrol space");
                    require(request.type() == SecurityReportRequest.Type.GENERAL || (visit != null && request.spaceId() != null), "Incomplete violation report");
                    if (request.type() == SecurityReportRequest.Type.WRONG_BAY)
                        require(!visit.spaceId().equals(request.spaceId()), "Patrol wrong-bay report names the assigned bay");
                    if (request.type() == SecurityReportRequest.Type.ACCESSIBILITY_MISUSE)
                        require(layout.bays().stream().anyMatch(b -> b.space().spaceId().equals(request.spaceId()) && b.space().accessible()), "Invalid patrol accessibility report");
                    if (replay.find(r.incidentId()).isPresent()) {
                        require(replay.reportCase(request).filter(r.incidentId()::equals).isPresent(), "Patrol evidence links to another occurrence");
                    } else {
                        require(snapshot.operations().journal().stream().anyMatch(i -> i instanceof CoreRecord.Incident incident
                                && incident.type() == CoreRecord.IncidentType.SECURITY_REPORT && incident.id().equals(r.incidentId())
                                && incident.sequence() == r.sequence() + 1), "Missing patrol incident");
                    }
                }
                case CoreRecord.FlightSchedule f -> {
                    var before = replay.flightSchedule(layout.operations().flights());
                    require(f.request().expectedVersion() == before.version()
                            && (before.updatedAt() == null || !f.at().isBefore(before.updatedAt()))
                            && f.request().flights().stream().allMatch(flight -> layout.halls().contains(flight.hall())), "Invalid timetable update");
                }
                case CoreRecord.ZoneChange z -> {
                    long total = layout.bays().stream().filter(b -> b.space().zone().equals(z.zoneId())).count();
                    require(layout.zones().stream().anyMatch(zone -> zone.zoneId().equals(z.zoneId())) && z.total() == total, "Unknown zone capacity source");
                    int used = z.occupiedBasis() ? z.occupied() : z.committed();
                    var capacity = layout.operations().capacityFor(z.total(), used);
                    require(z.capacity() == capacity, "Zone capacity threshold mismatch");
                }
            }
            replay.add(record);
        }
        for (var event : snapshot.events()) if (event.type() == DeviceEventType.ENTRY_DETECTED || event.type() == DeviceEventType.ENTRY_PASSED)
            require(trafficEvents.contains(event.eventId()), "Missing traffic record");
        if (layout.operations().automaticMemberSettlement() && pricing.schemaVersion() == 2) for (var visit : sessions.values()) {
            var member = eligibility.get(visit.sessionId());
            if (member == null || member.category() == MemberCategory.PROFESSIONAL_TRANSPORT
                    || visit.status() == SessionStatus.ASSIGNED || visit.status() == SessionStatus.PARKED) continue;
            var intervals = observedParking.intervals(visit.sessionId(), Instant.MAX, Long.MAX_VALUE);
            var end = ParkingTime.lastDeparture(visit, intervals);
            if (end != null) {
                var parts = quote.explain(visit, end, member, intervals);
                var accrued = replay.accrued(visit.sessionId());
                require(accrued.compareTo(parts.memberSettlement(member.category())) == 0
                        || !observedParking.enabled(visit.sessionId()) && accrued.compareTo(parts.total()) == 0,
                        "Missing automatic member-billing obligation");
            }
        }
    }
    private static void require(boolean valid, String message) { if (!valid) throw new PersistenceException(message); }
}
