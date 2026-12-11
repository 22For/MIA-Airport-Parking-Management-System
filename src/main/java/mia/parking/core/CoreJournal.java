/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import mia.parking.dto.*;
import mia.parking.domain.*;

/** Projections of an append-only journal. Its owner holds the Core lock for every access. */
public final class CoreJournal {
    private final Map<UUID, CoreRecord> records = new LinkedHashMap<>();
    private final Map<Class<?>, List<CoreRecord>> byType = new HashMap<>();
    private final Map<String, Set<UUID>> intrusions = new HashMap<>();
    public CoreJournal() {}
    public CoreJournal(List<CoreRecord> saved) { saved.stream().sorted(Comparator.comparingLong(CoreRecord::sequence)).forEach(this::add); }
    public void add(CoreRecord record) {
        if (records.putIfAbsent(record.id(), record) != null) throw new IllegalArgumentException("Duplicate operational record");
        byType.computeIfAbsent(record.getClass(), ignored -> new ArrayList<>()).add(record);
        if (record instanceof CoreRecord.Incident i && physical(i.type())) intrusions.computeIfAbsent(i.spaceId(), ignored -> new HashSet<>()).add(i.id());
        if (record instanceof CoreRecord.Decision d && d.action() == CoreRecord.Action.CLEAR
                && records.get(d.incidentId()) instanceof CoreRecord.Incident i && physical(i.type()))
            intrusions.getOrDefault(i.spaceId(), Set.of()).remove(i.id());
    }
    public Optional<CoreRecord> find(UUID id) { return Optional.ofNullable(records.get(id)); }
    public List<CoreRecord> records() { return records.values().stream().sorted(Comparator.comparingLong(CoreRecord::sequence)).toList(); }
    public <T extends CoreRecord> List<T> of(Class<T> type) { return byType.getOrDefault(type, List.of()).stream().map(type::cast).toList(); }
    public long sequence() { return records.values().stream().mapToLong(CoreRecord::sequence).max().orElse(0); }
    public CoreOperationsView.IncidentStatus status(CoreRecord.Incident incident) {
        var decisions = of(CoreRecord.Decision.class).stream().filter(d -> d.incidentId().equals(incident.id())).toList();
        return new CoreOperationsView.IncidentStatus(incident, decisions.size(), decisions.stream().anyMatch(d -> d.action() == CoreRecord.Action.CLEAR),
                decisions.stream().anyMatch(d -> d.action() == CoreRecord.Action.CONFIRM_FINE),
                decisions.stream().map(CoreRecord.Decision::fine).reduce(BigDecimal.ZERO, BigDecimal::add));
    }
    public List<CoreOperationsView.IncidentStatus> incidents() { return of(CoreRecord.Incident.class).stream().map(this::status).toList(); }
    public FlightScheduleView flightSchedule(List<FlightView> initial) {
        return of(CoreRecord.FlightSchedule.class).stream().max(Comparator.comparingLong(CoreRecord.FlightSchedule::sequence))
                .map(CoreRecord.FlightSchedule::view).orElseGet(() -> new FlightScheduleView(0, null, initial));
    }
    public Optional<CoreRecord.SecurityReport> securityReport(UUID incidentId) {
        return of(CoreRecord.SecurityReport.class).stream().filter(r -> r.incidentId().equals(incidentId)).findFirst();
    }
    /** Patrol observations use the same configured fines, but never become physical occupancy evidence. */
    public String fineRule(CoreRecord.Incident incident) {
        if (incident.type() != CoreRecord.IncidentType.SECURITY_REPORT) return incident.type().name();
        return securityReport(incident.id()).map(r -> r.request().type().name()).orElse("GENERAL");
    }
    public boolean intrusion(String spaceId) {
        return !intrusions.getOrDefault(spaceId, Set.of()).isEmpty();
    }
    public static boolean physical(CoreRecord.IncidentType type) {
        return type == CoreRecord.IncidentType.WRONG_BAY || type == CoreRecord.IncidentType.ACCESSIBILITY_MISUSE;
    }
    public boolean paid(UUID invoiceId) { return of(CoreRecord.Settlement.class).stream().anyMatch(s -> s.invoiceId().equals(invoiceId) && s.approved()); }
    public boolean hasFailedDebt(String member) {
        return of(CoreRecord.Invoice.class).stream().filter(i -> i.membershipNumber().equals(member) && !paid(i.id()))
                .anyMatch(i -> of(CoreRecord.Settlement.class).stream().anyMatch(s -> s.invoiceId().equals(i.id()) && !s.approved()));
    }
    public BigDecimal fines(UUID visitId, long beforeSequence, Instant asOf) {
        Set<UUID> cases = new HashSet<>(); of(CoreRecord.Incident.class).stream().filter(i -> visitId.equals(i.sessionId())).forEach(i -> cases.add(i.id()));
        return of(CoreRecord.Decision.class).stream().filter(d -> cases.contains(d.incidentId()) && d.sequence() < beforeSequence && !d.at().isAfter(asOf))
                .map(CoreRecord.Decision::fine).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
    /** Monthly amounts are deferred debt; subscriber credit requires an approved local settlement. */
    public BigDecimal credit(UUID visitId, long beforeSequence, Instant asOf) {
        BigDecimal credit = BigDecimal.ZERO;
        for (var item : of(CoreRecord.Accrual.class)) {
            if (!item.sessionId().equals(visitId) || item.sequence() >= beforeSequence || item.at().isAfter(asOf)) continue;
            if (item.category() == MemberCategory.AIRPORT_EMPLOYEE || item.category() == MemberCategory.AIRLINE_STAFF) {
                credit = credit.add(item.amount()); continue;
            }
            boolean settled = of(CoreRecord.Invoice.class).stream().filter(i -> i.accrualIds().contains(item.id()))
                    .anyMatch(i -> of(CoreRecord.Settlement.class).stream().anyMatch(s -> s.invoiceId().equals(i.id()) && s.approved()
                            && s.sequence() < beforeSequence && !s.at().isAfter(asOf)));
            if (settled) credit = credit.add(item.amount());
        }
        return credit;
    }
    public Instant exitLimit(ParkingSession session) {
        Instant original = session.exitDeadline() == null ? session.arrivalDeadline() : session.exitDeadline();
        Set<UUID> cases = new HashSet<>(); of(CoreRecord.Incident.class).stream().filter(i -> session.sessionId().equals(i.sessionId())).forEach(i -> cases.add(i.id()));
        return of(CoreRecord.Decision.class).stream().filter(d -> cases.contains(d.incidentId()) && d.action() == CoreRecord.Action.EXTEND_EXIT)
                .map(CoreRecord.Decision::exitPermitUntil).max(Comparator.naturalOrder()).filter(t -> t.isAfter(original)).orElse(original);
    }
    public List<CoreOperationsView.InvoiceStatus> invoices(String member) {
        return of(CoreRecord.Invoice.class).stream().filter(i -> i.membershipNumber().equals(member))
                .map(i -> new CoreOperationsView.InvoiceStatus(i, paid(i.id()), (int) of(CoreRecord.Settlement.class).stream().filter(s -> s.invoiceId().equals(i.id())).count())).toList();
    }
}
