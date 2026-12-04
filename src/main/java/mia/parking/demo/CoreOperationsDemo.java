/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.*;

/** Member A acceptance driver. Bay/crossing observations are supplied explicitly; B can emit the same events. */
public final class CoreOperationsDemo {
    private CoreOperationsDemo() {}
    private static final class DemoClock extends Clock {
        private Instant now = Instant.parse("2026-12-02T09:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        void advance(Duration duration) { now = now.plus(duration); }
    }
    private static EntryParkingService fresh(AirportLayout layout, PricingConfig price, DemoClock clock) {
        return new EntryParkingService(layout, clock, price, Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }
    private static EntryRequest request(EntryParkingService core, String member, VehicleKind kind, String option, String entrance) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("DEMO-" + UUID.randomUUID().toString().substring(0, 6), "US", kind),
                null, core.halls().getFirst(), null, null, member, false, false, option, entrance);
    }
    private static void observe(EntryParkingService core, DemoClock clock, EntryResult entry, String bay, DeviceEventType type) {
        String id = "sensor-" + bay;
        core.reportDeviceStatus(new DeviceView(id, DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, clock.instant(), null));
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), id, type, clock.instant(), entry.sessionId(), bay, null, null));
    }
    private static void member(EntryParkingService core, DemoClock clock, String number, MemberCategory category) {
        core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), number, null, category, clock.instant().minusSeconds(1),
                clock.instant().plus(Duration.ofDays(365)), true, 0));
    }
    private static void section(String heading) {
        System.out.println(); System.out.println("----------------------------------------------------------------------");
        System.out.println("  " + heading); System.out.println("----------------------------------------------------------------------");
    }
    private static void verify(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }

    public static void main(String[] args) throws Exception {
        if (args.length > 2) throw new IllegalArgumentException("Usage: CoreOperationsDemo [airport-json] [pricing-json]");
        Path airport = Path.of(args.length > 0 ? args[0] : "files/config/airport-operations.json");
        var layout = AirportLayout.load(airport);
        var pricing = PricingConfig.load(Path.of(args.length > 1 ? args[1] : "files/config/pricing-operations.json"));
        if (layout.gates().size() < 2 || !layout.operations().automaticMemberSettlement() || pricing.schemaVersion() != 2)
            throw new IllegalArgumentException("This acceptance demo needs two gates, operations rules and V2 member settlement; use the bundled operations files");
        var clock = new DemoClock(); var core = fresh(layout, pricing, clock); Instant start = clock.instant();
        section("MIA PARKING | MEMBER A OPERATIONS DEMO");
        System.out.println("  Airport: " + airport + " | Bays: " + layout.bays().size());
        System.out.println("  Pricing: " + pricing.schemeId() + " | " + pricing.currency());
        System.out.println("  Time advances immediately. All payments are local simulations.");
        System.out.println("  This driver supplies physical observations to Core; no GUI is involved.");

        section("[1] ENTRANCE | Detection, allocation and actual crossing");
        String in = layout.gates().getFirst(), out = layout.gates().get(1);
        var gate = new SimulatedGateDevice("gate-in", in, clock, core);
        var exitGate = new SimulatedGateDevice("gate-out", out, clock, core);
        var exitSensor = new SimulatedExitSensor("exit-observer", out, clock, core);
        core.bindEntranceGate(in, gate, "entry-observer"); core.bindExitGate(out, exitGate, exitSensor);
        gate.start(); exitGate.start(); exitSensor.start();
        try {
            core.reportDeviceStatus(new DeviceView("entry-observer", DeviceView.DeviceType.CAMERA, in, DeviceView.Status.ONLINE, clock.instant(), null));
            var request = request(core, null, VehicleKind.CAR, null, in);
            core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "entry-observer", DeviceEventType.ENTRY_DETECTED, clock.instant(), null, null, request.vehicle(), null));
            System.out.println("  ENTRY_DETECTED: plate observed; no visit/crossing created by detection alone.");
            var entry = core.enter(request); core.requestEntrance(entry.sessionId(), in);
            verify(gate.isOpen(), "Entrance did not open");
            System.out.println("  Allocated " + entry.spaceId() + " | entrance " + in + " OPEN");
            System.out.println("  Arrival deadline from configured gate distance: " + entry.arrivalDeadline());
            clock.advance(Duration.ofSeconds(10));
            core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "entry-observer", DeviceEventType.ENTRY_PASSED, clock.instant(), entry.sessionId(), null, request.vehicle(), null));
            verify(!gate.isOpen(), "Entrance did not close");
            System.out.println("  ENTRY_PASSED: actual gate/time saved; entrance now CLOSED.");
            System.out.println("  Current arrival deadline: " + core.findSession(entry.sessionId()).orElseThrow().arrivalDeadline());
            clock.advance(Duration.ofSeconds(50)); observe(core, clock, entry, entry.spaceId(), DeviceEventType.SPACE_ARRIVED);
            System.out.println("  SPACE_ARRIVED: bay OCCUPIED; parking charging starts now.");

            section("[2] PARKING, PAYMENT AND PHYSICAL EXIT");
            clock.advance(Duration.ofHours(1)); observe(core, clock, entry, entry.spaceId(), DeviceEventType.SPACE_LEFT);
            var visit = core.findSession(entry.sessionId()).orElseThrow();
            System.out.println("  Parked: 1 hour | bay FREE | parking due: " + pricing.currency() + " " + visit.amountDue());
            var result = core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit.amountDue(), pricing.currency(), PaymentMethod.CARD));
            verify(result.status() == PaymentStatus.PAID, "Payment failed"); core.requestExit(entry.sessionId(), out);
            clock.advance(Duration.ofSeconds(60));
            core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "exit-observer", DeviceEventType.EXIT_DETECTED, clock.instant(), entry.sessionId(), null, request.vehicle(), null));
            verify(core.findSession(entry.sessionId()).orElseThrow().status() == SessionStatus.CLOSED, "Visit did not close");
            System.out.println("  Simulated CARD: PAID | physical EXIT_DETECTED: CLOSED | unpaid: 0");

            section("[3] HISTORY AND STATISTICS | Actual observations only");
            var stats = core.statistics(start, clock.instant().plusNanos(1), Duration.ofMinutes(1));
            System.out.println("  Hall entries today / this month: " + stats.dailyHallTraffic().getFirst().entries() + " / " + stats.monthlyHallTraffic().getFirst().entries());
            System.out.println("  Average entrance-to-bay: " + stats.averageEntranceToBay().toSeconds() + " seconds; samples=" + stats.entranceTravelSamples());
            System.out.println("  Average bay-to-exit: " + stats.averageBayToExit().toSeconds() + " seconds; samples=" + stats.exitTravelSamples());
            System.out.println("  Saved visit: " + core.getVisitHistory(start, clock.instant().plusNanos(1)).getFirst().session().status());
        } finally { gate.stop(); exitGate.stop(); exitSensor.stop(); }

        section("[4] CATEGORY AND LONG-STAY ALLOCATION | Independent scenario");
        var categories = fresh(layout, pricing, new DemoClock());
        member(categories, new DemoClock(), "EMPLOYEE", MemberCategory.AIRPORT_EMPLOYEE);
        member(categories, new DemoClock(), "AIRLINE", MemberCategory.AIRLINE_STAFF);
        System.out.println("  Ordinary car    -> " + categories.enter(request(categories, null, VehicleKind.CAR, null, null)).spaceId());
        System.out.println("  Commercial      -> " + categories.enter(request(categories, null, VehicleKind.COMMERCIAL, null, null)).spaceId());
        System.out.println("  Airport employee-> " + categories.enter(request(categories, "EMPLOYEE", VehicleKind.CAR, null, null)).spaceId());
        System.out.println("  Airline staff   -> " + categories.enter(request(categories, "AIRLINE", VehicleKind.CAR, null, null)).spaceId());
        String longOption = pricing.durationOptions().stream().filter(o -> o.duration().compareTo(layout.operations().longStayThreshold()) > 0).findFirst().orElseThrow().id();
        System.out.println("  Long stay       -> " + categories.enter(request(categories, null, VehicleKind.CAR, longOption, null)).spaceId());
        System.out.println("  Capacity thresholds: " + layout.operations().warningPercent() + "% warning / " + layout.operations().stopPercent() + "% suspend new allocation.");

        section("[5] WRONG BAY AND ACCESSIBILITY REVIEW | Independent scenario");
        var anomalyClock = new DemoClock(); var anomalies = fresh(layout, pricing, anomalyClock);
        var entry = anomalies.enter(request(anomalies, null, VehicleKind.CAR, null, null));
        String wrong = anomalies.dashboard().spaces().stream().filter(s -> s.accessible() && !s.spaceId().equals(entry.spaceId())).findFirst().orElseThrow().spaceId();
        observe(anomalies, anomalyClock, entry, wrong, DeviceEventType.SPACE_ARRIVED);
        System.out.println("  Assigned bay: " + entry.spaceId() + " remains RESERVED.");
        System.out.println("  Observed bay: " + wrong + " shows OCCUPIED; incidents=" + anomalies.getIncidents().size());
        var incident = anomalies.getIncidents().stream().filter(i -> i.incident().type() == CoreRecord.IncidentType.ACCESSIBILITY_MISUSE).findFirst().orElseThrow();
        var decision = anomalies.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), incident.incident().id(), incident.version(),
                CoreRecord.Action.CONFIRM_FINE, "DEMO-SECURITY", "Security checked that no accessible permit applies", null));
        observe(anomalies, anomalyClock, entry, wrong, DeviceEventType.SPACE_LEFT);
        System.out.println("  Security-confirmed fine: " + pricing.currency() + " " + decision.fine() + " (demo policy price).");
        System.out.println("  Physical departure clears the observed intrusion; the fine audit is retained.");

        section("[6] AUTOMATIC MEMBER SETTLEMENT AND UTC MONTHLY BILL");
        var billingClock = new DemoClock(); var billing = fresh(layout, pricing, billingClock);
        for (var category : List.of(MemberCategory.SUBSCRIBER, MemberCategory.AIRPORT_EMPLOYEE)) {
            String number = category.name(); member(billing, billingClock, number, category);
            var parked = billing.enter(request(billing, number, VehicleKind.CAR, null, null));
            observe(billing, billingClock, parked, parked.spaceId(), DeviceEventType.SPACE_ARRIVED);
            billingClock.advance(Duration.ofHours(1)); observe(billing, billingClock, parked, parked.spaceId(), DeviceEventType.SPACE_LEFT);
            System.out.println("  " + number + ": immediate balance=" + billing.findSession(parked.sessionId()).orElseThrow().amountDue()
                    + ", invoices created=" + billing.getInvoices(number).size());
        }
        billingClock.now = billingClock.now.atZone(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        billing.checkTimeouts(); var invoice = billing.getInvoices("AIRPORT_EMPLOYEE").getFirst();
        verify(invoice.paid(), "Monthly simulated settlement failed");
        System.out.println("  At next UTC month: employee invoice=" + pricing.currency() + " " + invoice.invoice().amount() + ", simulated debit PAID.");
        System.out.println("  Invoice and settlement records are distinct from ordinary parking CARD receipts.");

        section("PASS | MEMBER A ACCEPTANCE JOURNEYS COMPLETED");
        System.out.println("  Existing DeviceSimulationDemo still compares the original EUR 15 / EUR 12 journeys.");
        System.out.println("  MySQL recovery and periodic-backup acceptance are covered by the database test suite.");
    }
}
