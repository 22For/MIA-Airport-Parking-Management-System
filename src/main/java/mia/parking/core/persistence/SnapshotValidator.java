/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.persistence;

import java.util.*;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.membership.MemberRegistry;
import mia.parking.dto.AlertView;
import mia.parking.dto.CoreRecord;
import mia.parking.core.CoreJournal;
import mia.parking.core.AirportLayout;
import mia.parking.core.pricing.ConfiguredPricingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.core.pricing.ObservedParking;
import mia.parking.dto.FlightView;
import mia.parking.domain.*;

/** Reject inconsistent stored data instead of silently recovering an empty/free car park. */
public final class SnapshotValidator {
    private SnapshotValidator() {}

    public static void validate(ParkingSnapshot snapshot, AirportLayout layout, PricingConfig pricing) {
        var quote = new ConfiguredPricingService(pricing);
        var bayIndex = new HashMap<String, AirportLayout.Bay>();
        layout.bays().forEach(b -> bayIndex.put(b.space().spaceId(), b));
        var trafficIds = new HashSet<UUID>();
        var adjusted = new HashMap<UUID,CoreRecord.Traffic>();
        for (var item : snapshot.operations().journal()) if (item instanceof CoreRecord.Traffic t) {
            trafficIds.add(t.eventId());
            if (t.arrivalDeadlineAdjusted()) adjusted.put(t.sessionId(), t);
        }
        new MemberDirectory(snapshot.members(), Clock.systemUTC()).validateAgainst(pricing);
        var operations = snapshot.operations();
        MemberRegistry.restore(snapshot.members(), pricing, Clock.systemUTC(), operations.accounts(), operations.updates(), operations.purchases());
        Map<UUID, MembershipEligibility> eligibility = new HashMap<>();
        for (var evidence : snapshot.sessionEligibility())
            require(eligibility.put(evidence.sessionId(), evidence.eligibility()) == null, "Duplicate visit eligibility");
        Map<String, ParkingSpaceState> spaces = new HashMap<>();
        for (var space : snapshot.spaces()) require(spaces.put(space.spaceId(), space) == null, "Duplicate stored space");
        Set<String> expected = new HashSet<>();
        layout.bays().forEach(b -> expected.add(b.space().spaceId()));
        require(expected.equals(spaces.keySet()), "Stored spaces do not match the deployment layout");
        Map<UUID, ParkingSession> sessions = new HashMap<>();
        Map<UUID, mia.parking.dto.EntryRequest> entryRequests = new HashMap<>();
        snapshot.entries().forEach(e -> entryRequests.put(e.result().sessionId(), e.request()));
        for (var session : snapshot.sessions()) {
            require(sessions.put(session.sessionId(), session) == null, "Duplicate stored session");
            require(spaces.containsKey(session.spaceId()), "Session references an unknown space");
            require(layout.halls().contains(session.hall()), "Session references an unknown hall");
            var request = entryRequests.get(session.sessionId());
            require(request != null, "Missing entry request");
            var bay = bayIndex.get(session.spaceId());
            var crossing = adjusted.get(session.sessionId());
            var expectedDeadline = crossing == null ? session.entryTime().plus(layout.operations().arrivalWindow(bay, request.entranceGateId(), snapshot.arrivalWindow()))
                    : crossing.occurredAt().plus(layout.operations().arrivalWindow(bay, crossing.gateId(), snapshot.arrivalWindow()));
            require(session.arrivalDeadline().equals(expectedDeadline), "Invalid arrival deadline");
            if (session.exitRouteGate() != null)
                require(session.leaveSpaceTime() != null && layout.gates().contains(session.exitRouteGate()), "Invalid saved exit route");
            switch (session.status()) {
                case ASSIGNED, CANCELLED -> require(session.parkingStartTime() == null && session.leaveSpaceTime() == null
                        && session.exitDeadline() == null && session.exitTime() == null, "Assigned session has parking timestamps");
                case PARKED, AWAITING_EXIT, CLOSED -> {
                    if (session.status() == SessionStatus.CLOSED && session.parkingStartTime() == null) {
                        require(snapshot.formatVersion() >= 5 && session.leaveSpaceTime() == null && session.exitTime() != null
                                && !session.exitTime().isBefore(session.entryTime()) && session.arrivalDeadline().equals(session.exitDeadline()), "Invalid unparked physical exit");
                        break;
                    }
                    require(session.parkingStartTime() != null && !session.parkingStartTime().isBefore(session.entryTime())
                            && !session.parkingStartTime().isAfter(session.arrivalDeadline()), "Invalid parking start");
                    if (session.status() == SessionStatus.CLOSED)
                        require(snapshot.formatVersion() >= 2 && session.exitTime() != null && session.leaveSpaceTime() != null
                                && !session.exitTime().isBefore(session.leaveSpaceTime()), "Invalid physical exit time");
                    else require(session.exitTime() == null, "Unclosed visit has an exit time");
                    if (session.status() == SessionStatus.PARKED)
                        require(session.leaveSpaceTime() == null && session.exitDeadline() == null, "Parked session has departure timestamps");
                    else require(session.leaveSpaceTime() != null && !session.leaveSpaceTime().isBefore(session.parkingStartTime())
                            && session.leaveSpaceTime().plus(layout.operations().arrivalWindow(bay, session.exitRouteGate(), snapshot.exitGrace())).equals(session.exitDeadline()), "Invalid departure timestamps");
                }
                default -> throw new PersistenceException("Unsupported saved session state: " + session.status());
            }
            quote.calculateCharge(session, session.parkingStartTime() == null ? session.entryTime() : session.parkingStartTime(),
                    eligibility.get(session.sessionId()));
            if (session.status() == SessionStatus.ASSIGNED || session.status() == SessionStatus.PARKED) {
                var space = spaces.get(session.spaceId());
                require(session.sessionId().equals(space.sessionId()), "Session/space ownership mismatch");
                require(space.occupancy() == (session.status() == SessionStatus.ASSIGNED
                        ? OccupancyStatus.RESERVED : OccupancyStatus.OCCUPIED), "Session/space occupancy mismatch");
            }
        }
        require(sessions.keySet().containsAll(eligibility.keySet()), "Eligibility references a missing visit");
        for (var space : spaces.values()) {
            if (space.sessionId() == null) continue;
            var session = sessions.get(space.sessionId());
            require(session != null && session.spaceId().equals(space.spaceId())
                    && (session.status() == SessionStatus.ASSIGNED || session.status() == SessionStatus.PARKED),
                    "Stored space references an inactive/missing session");
        }
        Set<UUID> requestIds = new HashSet<>(), assignedSessions = new HashSet<>();
        var published = new TreeMap<Long, CoreRecord.FlightSchedule>();
        for (var record : operations.journal())
            if (record instanceof CoreRecord.FlightSchedule update) published.put(update.view().version(), update);
        for (var accepted : snapshot.entries()) {
            var request = accepted.request(); var result = accepted.result();
            require(requestIds.add(request.requestId()) && assignedSessions.add(result.sessionId()), "Duplicate accepted request/session");
            var session = sessions.get(result.sessionId());
            require(session != null && session.spaceId().equals(result.spaceId())
                    && result.arrivalDeadline().equals(session.entryTime().plus(layout.operations().arrivalWindow(
                            bayIndex.get(session.spaceId()), request.entranceGateId(), snapshot.arrivalWindow())))
                    && session.plannedDuration().equals(result.resolvedDuration()), "Accepted result/session mismatch");
            require(session.vehicle().equals(request.vehicle()) && destinationMatches(accepted, session, layout, published)
                    && session.chargingRequired() == request.chargingRequired()
                    && session.accessibilityRequired() == request.accessibilityRequired()
                    && Objects.equals(session.membershipNumber(), request.membershipNumber())
                    && session.selectedTariffOptionId().equals(quote.resolveOption(request, eligibility.get(session.sessionId())).id()),
                    "Accepted request/session mismatch");
        }
        require(assignedSessions.equals(sessions.keySet()), "Missing accepted entry replay data");
        Set<UUID> eventIds = new HashSet<>(), arrived = new HashSet<>(), left = new HashSet<>(), exited = new HashSet<>();
        Map<UUID, mia.parking.device.DeviceEvent> exitEvents = new HashMap<>();
        CoreJournal journal = new CoreJournal(operations.journal());
        for (var event : snapshot.events()) {
            require(eventIds.add(event.eventId()), "Duplicate stored event");
            if (event.type() == DeviceEventType.DEVICE_FAULT) {
                require(snapshot.formatVersion() >= 4 && event.sessionId() == null && event.spaceId() == null && event.vehicle() == null
                        && event.detail() != null && !event.detail().isBlank()
                        && operations.alerts().stream().anyMatch(a -> a.type() == AlertView.Type.DEVICE_FAULT
                            && event.deviceId().equals(a.deviceId())), "Invalid fault replay evidence");
                continue;
            }
            if (event.type() == DeviceEventType.ENTRY_DETECTED || event.type() == DeviceEventType.ENTRY_PASSED) {
                require(trafficIds.contains(event.eventId()), "Missing entrance evidence");
                continue;
            }
            var session = sessions.get(event.sessionId());
            require(session != null, "Stored event references a missing session");
            if (event.type() == DeviceEventType.EXIT_DETECTED) {
                require(event.spaceId() == null && exited.add(session.sessionId()) && event.occurredAt().equals(session.exitTime())
                        && (event.vehicle() == null || event.vehicle().equals(session.vehicle())), "Invalid exit replay data");
                exitEvents.put(event.eventId(), event);
                continue;
            }
            if (!session.spaceId().equals(event.spaceId())) {
                require((event.type() == DeviceEventType.SPACE_ARRIVED || event.type() == DeviceEventType.SPACE_LEFT)
                        && journal.of(CoreRecord.Incident.class).stream().anyMatch(i -> CoreJournal.physical(i.type()) && Objects.equals(i.sessionId(), event.sessionId())
                                && Objects.equals(i.spaceId(), event.spaceId()) && !i.at().isAfter(event.occurredAt())), "Missing wrong-bay evidence");
                if (event.type() == DeviceEventType.SPACE_LEFT) require(journal.of(CoreRecord.Decision.class).stream().anyMatch(d ->
                        d.action() == CoreRecord.Action.CLEAR && d.operator().equals("SENSOR:" + event.deviceId()) && d.at().equals(event.occurredAt())), "Missing intrusion departure decision");
                continue;
            }
            if (event.type() == DeviceEventType.SPACE_ARRIVED)
                require(arrived.add(session.sessionId()) && event.occurredAt().equals(session.parkingStartTime()), "Invalid arrival replay data");
            else if (event.type() == DeviceEventType.SPACE_LEFT)
                require(left.add(session.sessionId()) && event.occurredAt().equals(session.leaveSpaceTime()), "Invalid departure replay data");
            else throw new PersistenceException("Unsupported stored device event");
        }
        for (var session : sessions.values()) {
            require(arrived.contains(session.sessionId()) == (session.parkingStartTime() != null), "Missing/extra arrival event");
            require(left.contains(session.sessionId()) == (session.leaveSpaceTime() != null),
                    "Missing/extra departure event");
            require(exited.contains(session.sessionId()) == (session.status() == SessionStatus.CLOSED), "Missing/extra exit event");
        }
        var observedParking = ObservedParking.restore(snapshot);
        validatePaymentsAndExits(snapshot, sessions, exitEvents, layout, quote, pricing, eligibility, observedParking);
        validateAlerts(snapshot, sessions, spaces);
        JournalValidator.validate(snapshot, layout, pricing, sessions, eligibility, observedParking);
    }

    private static boolean destinationMatches(ParkingSnapshot.AcceptedEntry entry, ParkingSession visit, AirportLayout layout,
                                              NavigableMap<Long, CoreRecord.FlightSchedule> published) {
        // Earlier receipts did not record a version. At one simulated instant, an entry could
        // precede or follow a publication. Only timetables effective at that instant are candidates.
        var candidates = new LinkedHashMap<Long, List<FlightView>>();
        candidates.put(0L, layout.operations().flights());
        for (var item : published.entrySet()) {
            Instant at = item.getValue().at();
            if (at.isAfter(visit.entryTime())) break;
            if (at.isBefore(visit.entryTime())) candidates.clear();
            candidates.put(item.getKey(), item.getValue().request().flights());
        }
        for (var item : candidates.entrySet()) {
            if (entry.timetableVersion() != null && !entry.timetableVersion().equals(item.getKey())) continue;
            String flight = entry.request().flightNumber();
            if (item.getKey() > 0 && flight != null && item.getValue().stream().noneMatch(f -> flight.equals(f.flightNumber()))) continue;
            try {
                var dest = layout.operations().destination(entry.request(), layout, visit.entryTime(), item.getValue());
                if (visit.hall().equals(dest.hall()) && Objects.equals(visit.flightNumber(), dest.flightNumber())
                        && Objects.equals(visit.airline(), dest.airline())) return true;
            } catch (mia.parking.service.ParkingException ignored) {
                // An earlier timetable at the same instant may not contain this flight.
            }
        }
        return false;
    }

    private static void validateAlerts(ParkingSnapshot snapshot, Map<UUID, ParkingSession> sessions, Map<String, ParkingSpaceState> spaces) {
        Set<UUID> ids = new HashSet<>(), cancelled = new HashSet<>();
        Set<String> timeouts = new HashSet<>(), activeFaults = new HashSet<>(), gateFailures = new HashSet<>();
        for (var alert : snapshot.operations().alerts()) {
            require(ids.add(alert.alertId()), "Duplicate alert ID");
            require(alert.spaceId() == null || spaces.containsKey(alert.spaceId()), "Alert references an unknown bay");
            if (alert.type() == AlertView.Type.DEVICE_FAULT) {
                if (alert.active()) {
                    require(activeFaults.add(alert.deviceId()), "Duplicate active device fault");
                    require(alert.spaceId() == null || spaces.get(alert.spaceId()).operation() == OperationalStatus.DISABLED,
                            "Active bay fault requires a disabled space");
                }
                continue;
            }
            var visit = sessions.get(alert.sessionId());
            require(visit != null && !alert.raisedAt().isBefore(visit.entryTime()), "Alert references missing/future visit");
            if (alert.type() == AlertView.Type.GATE_FAILURE) {
                require(visit.status() == SessionStatus.AWAITING_EXIT || visit.status() == SessionStatus.CLOSED || visit.status() == SessionStatus.CANCELLED, "Gate failure has no departing visit");
                if (alert.active()) require(gateFailures.add(alert.sessionId() + "/" + alert.deviceId()), "Duplicate active gate failure");
                continue;
            }
            require(timeouts.add(alert.type() + "/" + alert.sessionId()) && visit.spaceId().equals(alert.spaceId())
                    && alert.deviceId() == null, "Invalid/duplicate timeout source");
            switch (alert.type()) {
                case ARRIVAL_TIMEOUT -> {
                    require(snapshot.formatVersion() >= 4 && (visit.status() == SessionStatus.CANCELLED
                            || (visit.status() == SessionStatus.CLOSED && visit.parkingStartTime() == null))
                            && alert.raisedAt().isAfter(visit.arrivalDeadline()) && alert.active() == (visit.status() == SessionStatus.CANCELLED), "Invalid cancellation evidence");
                    cancelled.add(visit.sessionId());
                }
                case PARKING_OVERTIME -> require(visit.parkingStartTime() != null
                        && alert.raisedAt().isAfter(visit.parkingStartTime().plus(visit.plannedDuration()))
                        && alert.active() == (visit.status() == SessionStatus.PARKED), "Invalid parking-overtime evidence");
                case EXIT_TIMEOUT -> require(visit.exitDeadline() != null && alert.raisedAt().isAfter(visit.exitDeadline())
                        && alert.active() == (visit.status() == SessionStatus.AWAITING_EXIT), "Invalid exit-timeout evidence");
                default -> throw new PersistenceException("Unsupported timeout alert");
            }
        }
        for (var visit : sessions.values()) require(cancelled.contains(visit.sessionId()) == (visit.status() == SessionStatus.CANCELLED
                || (visit.status() == SessionStatus.CLOSED && visit.parkingStartTime() == null)),
                "Missing/extra no-show cancellation evidence");
    }

    private static void validatePaymentsAndExits(ParkingSnapshot snapshot, Map<UUID, ParkingSession> sessions,
            Map<UUID, mia.parking.device.DeviceEvent> exitEvents, AirportLayout layout,
            ConfiguredPricingService quote, PricingConfig pricing, Map<UUID, MembershipEligibility> eligibility, ObservedParking observedParking) {
        Set<UUID> requestIds = new HashSet<>(), paymentIds = new HashSet<>();
        Set<Long> sequences = new HashSet<>();
        CoreJournal journal = new CoreJournal(snapshot.operations().journal());
        for (var record : journal.records()) require(sequences.add(record.sequence()), "Duplicate operational sequence");
        Map<UUID, BigDecimal> paid = new HashMap<>();
        for (var accepted : snapshot.payments().stream().sorted(Comparator.comparingLong(ParkingSnapshot.AcceptedPayment::sequence)).toList()) {
            var request = accepted.request(); var payment = accepted.payment(); var result = accepted.result();
            require(requestIds.add(request.requestId()) && paymentIds.add(payment.paymentId())
                    && sequences.add(accepted.sequence()), "Duplicate payment replay data");
            var visit = sessions.get(payment.sessionId());
            require(visit != null && (visit.leaveSpaceTime() != null || visit.status() == SessionStatus.CANCELLED || visit.status() == SessionStatus.CLOSED), "Payment precedes parking completion");
            BigDecimal fee = quote.explain(visit, accepted.attemptedAt(), eligibility.get(visit.sessionId()),
                            observedParking.intervals(visit.sessionId(), accepted.attemptedAt(), accepted.sequence())).total()
                    .add(journal.fines(visit.sessionId(), accepted.sequence(), accepted.attemptedAt()))
                    .subtract(journal.credit(visit.sessionId(), accepted.sequence(), accepted.attemptedAt()))
                    .subtract(paid.getOrDefault(visit.sessionId(), BigDecimal.ZERO));
            require(request.sessionId().equals(payment.sessionId()) && request.amount().compareTo(fee) == 0
                    && payment.amount().compareTo(fee) == 0 && fee.signum() > 0
                    && request.currency().equals(pricing.currency()) && payment.currency().equals(pricing.currency())
                    && request.method() == PaymentMethod.CARD && payment.method() == PaymentMethod.CARD
                    && !accepted.attemptedAt().isBefore(visit.leaveSpaceTime() == null ? visit.arrivalDeadline() : visit.leaveSpaceTime()), "Invalid payment request/evidence");
            require(payment.status() == PaymentStatus.PAID || payment.status() == PaymentStatus.FAILED, "Invalid payment outcome");
            boolean success = payment.status() == PaymentStatus.PAID;
            if (success) {
                require(accepted.attemptedAt().equals(payment.paidAt()), "Invalid payment time");
                paid.merge(visit.sessionId(), payment.amount(), BigDecimal::add);
            }
            require(payment.paymentId().equals(result.paymentId()) && payment.status() == result.status()
                    && result.currency().equals(pricing.currency())
                    && result.remainingDue().compareTo(success ? BigDecimal.ZERO : fee) == 0
                    && (success ? result.receipt() != null && !result.receipt().isBlank() : result.receipt() == null),
                    "Payment result/evidence mismatch");
        }
        Set<UUID> observations = new HashSet<>();
        for (var exit : snapshot.exits()) {
            var event = exitEvents.get(exit.eventId());
            require(event != null && observations.add(exit.eventId()) && sequences.add(exit.sequence()) && event.sessionId().equals(exit.sessionId())
                    && layout.gates().contains(exit.gateId()) && exit.currency().equals(pricing.currency()), "Invalid exit evidence binding");
            var visit = sessions.get(exit.sessionId());
            BigDecimal fee = quote.explain(visit, visit.exitTime(), eligibility.get(visit.sessionId()),
                            observedParking.intervals(visit.sessionId(), visit.exitTime(), exit.sequence())).total()
                    .add(journal.fines(visit.sessionId(), exit.sequence(), visit.exitTime())).subtract(journal.credit(visit.sessionId(), exit.sequence(), visit.exitTime()));
            BigDecimal paidAtExit = snapshot.payments().stream().filter(p -> p.sequence() < exit.sequence() && p.payment().sessionId().equals(visit.sessionId())
                    && p.payment().status() == PaymentStatus.PAID && !p.payment().paidAt().isAfter(visit.exitTime()))
                    .map(p -> p.payment().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
            require(exit.unpaidAtExit().compareTo(fee.subtract(paidAtExit)) == 0
                    && exit.afterDeadline() == visit.exitTime().isAfter(visit.exitDeadline()), "Invalid exit balance/deadline evidence");
        }
        require(observations.equals(exitEvents.keySet()), "Missing/extra physical exit evidence");
        if (!sequences.isEmpty()) require(Collections.max(sequences) == sequences.size(), "Incomplete payment/exit audit sequence");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new PersistenceException(message);
    }
}
