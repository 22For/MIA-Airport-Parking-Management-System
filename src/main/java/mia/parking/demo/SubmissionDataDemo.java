/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.nio.file.Path;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import mia.parking.core.*;
import mia.parking.core.persistence.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.*;

/** Creates an independent classroom installation through Core and simulated-device APIs.
 * Never clears an existing deployment. All receipts represent simulated payments. */
public final class SubmissionDataDemo {
    private SubmissionDataDemo() {}

    private static final class DemoClock extends Clock {
        private Instant now;
        DemoClock(Instant start) { now = start; }
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        void advance(Duration time) { now = now.plus(time); }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !Set.of("init", "verify").contains(args[0]))
            throw new IllegalArgumentException("Usage: SubmissionDataDemo init | verify (MIA_DB_* selects a dedicated database)");
        var store = JdbcCoreStore.fromEnvironment();
        if (args[0].equals("init")) {
            store.createSchema();
            initialize(store, Instant.now());
        }
        verify(store, Clock.systemUTC());
    }

    /** Fixed-duration history ends before installation time; no accelerated future timestamps are saved. */
    public static void initialize(CoreStore store, Instant installedAt) throws Exception {
        if (store.load().isPresent()) throw new IllegalStateException("Database already initialized; use verify or a NEW empty database.");
        var clock = new DemoClock(installedAt.minus(Duration.ofHours(12)));
        var layout = AirportLayout.load(Path.of("files/config/airport-10000.json"));
        layout = layout.withInitialFlights(FlightScheduleDemo.upcomingSample(
                layout.operations().flights(), installedAt.truncatedTo(ChronoUnit.SECONDS)));
        var price = PricingConfig.load(Path.of("files/config/pricing-operations.json"));
        var core = EntryParkingService.initialize(store, layout, clock, price, Duration.ofMinutes(10), Duration.ofMinutes(15));
        for (var category : List.of(MemberCategory.SUBSCRIBER, MemberCategory.AIRPORT_EMPLOYEE,
                MemberCategory.AIRLINE_STAFF, MemberCategory.PROFESSIONAL_TRANSPORT)) {
            String number = "DEMO-" + category.name();
            core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), number,
                    new RegisteredUser(UUID.randomUUID(), "Demo " + category.name(), number), category,
                    clock.instant().minus(Duration.ofDays(1)), installedAt.plus(Duration.ofDays(365)), true, 0));
        }
        String transport = "DEMO-PROFESSIONAL_TRANSPORT";
        var plan = core.monthlyPlans().getFirst();
        var purchase = core.purchaseOrRenew(new SubscriptionPurchaseRequest(UUID.randomUUID(), transport, plan.id(),
                core.findMember(transport).orElseThrow().version(), plan.price(), plan.currency(), PaymentMethod.CARD));
        require(purchase.status() == PaymentStatus.PAID, "Monthly plan was not paid");

        var router = new CoreEventRouter(core);
        var gateIn = new SimulatedGateDevice("submission-in-gate", "IN", clock, core);
        var entrance = new SimulatedEntryTerminal("submission-in-reader", "IN", clock, core);
        var gateOut = new SimulatedGateDevice("submission-out-gate", "OUT", clock, core);
        var exit = new SimulatedExitSensor("submission-out-reader", "OUT", clock, core);
        core.bindEntranceGate("IN", gateIn, entrance.deviceId());
        core.bindExitGate("OUT", gateOut, exit);
        try (var devices = new DeviceSimulation(router)) {
            devices.register(gateIn); devices.register(entrance); devices.register(gateOut); devices.register(exit);
            devices.startAll();
            journey(core, clock, router, entrance, exit, "DEMO-CAR-A", "H1", VehicleKind.CAR, null, Duration.ofMinutes(61));
            journey(core, clock, router, entrance, exit, "DEMO-CAR-B", "H3", VehicleKind.CAR, null, Duration.ofMinutes(181));
            journey(core, clock, router, entrance, exit, "DEMO-SUB-C", "H5", VehicleKind.CAR, "DEMO-SUBSCRIBER", Duration.ofMinutes(31));
            journey(core, clock, router, entrance, exit, "DEMO-BUS-C", "H5", VehicleKind.COMMERCIAL, transport, Duration.ofMinutes(21));
        }
        require(clock.instant().isBefore(installedAt), "Demo history must not advance beyond installation time");
    }

    private static void journey(EntryParkingService core, DemoClock clock,
            CoreEventRouter router, SimulatedEntryTerminal entrance, SimulatedExitSensor exit,
            String plate, String hall, VehicleKind kind, String member, Duration duration) {
        var vehicle = new Vehicle(plate, "US", kind);
        entrance.simulateVehicleDetected(vehicle);
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), vehicle, null, new Hall(hall), null,
                null, member, false, false, null, "IN"));
        core.requestEntrance(entry.sessionId(), "IN");
        clock.advance(Duration.ofSeconds(5));
        entrance.simulateEntrancePassage(entry.sessionId(), vehicle);
        // DeviceSimulation fixes its registry when started. Each observed bay uses
        // its own short-lived device group, sharing the same Core event router.
        try (var bayDevices = new DeviceSimulation(router)) {
            var bay = BayDevices.register(bayDevices, core, clock, entry.spaceId());
            bayDevices.startAll();
            clock.advance(Duration.ofSeconds(30));
            bay.observe(entry.sessionId(), vehicle, true);
            clock.advance(duration);
            bay.observe(entry.sessionId(), vehicle, false);
            router.verifyNoRejections();
            var visit = core.findSession(entry.sessionId()).orElseThrow();
            core.readExitPlate("OUT", vehicle.plateNumber(), vehicle.countryCode());
            if (visit.amountDue().signum() > 0) {
                var paid = core.payAtExit(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit.amountDue(), visit.currency(), PaymentMethod.CARD), "OUT");
                require(paid.status() == PaymentStatus.PAID, "Parking payment was not paid");
            }
            core.requestExit(entry.sessionId(), "OUT");
            clock.advance(Duration.ofSeconds(30));
            exit.simulateExit(entry.sessionId(), vehicle);
            router.verifyNoRejections();
            require(core.findSession(entry.sessionId()).orElseThrow().status() == SessionStatus.CLOSED, "Visit was not closed");
            System.out.println("  Seeded " + plate + " | " + entry.spaceId() + " | CLOSED | simulated settlement");
        }
    }

    public static void verify(CoreStore store, Clock clock) {
        var core = EntryParkingService.recover(store, clock); // Includes full snapshot consistency validation.
        var saved = store.load().orElseThrow().snapshot();
        require(saved.spaces().size() == 10_000, "Expected 10,000 persisted spaces");
        System.out.println("PASS: MySQL recovery validated | bays=" + saved.spaces().size()
                + " | sessions=" + saved.sessions().size() + " | parking payments=" + saved.payments().size()
                + " | physical exits=" + saved.exits().size() + " | members=" + core.getMembers().size()
                + " | monthly purchases=" + saved.operations().purchases().size());
        System.out.println("All seed visits are historical. Live devices report their status again when simulation starts.");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
