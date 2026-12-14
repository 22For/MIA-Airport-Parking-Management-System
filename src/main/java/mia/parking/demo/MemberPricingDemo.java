/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import mia.parking.core.*;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.pricing.*;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.*;

/** V2 quote comparison. Reuses B's space sensor and the same Core used by payment/recovery. */
public final class MemberPricingDemo {
    private MemberPricingDemo() {}
    private static final Instant START = Instant.parse("2026-11-29T08:00:00Z");
    private static final String RULE = "----------------------------------------------------------------------------";
    private record Scenario(String label, String number, Duration parked, Duration planned, Instant entry) {}
    record Result(String label, ChargeBreakdown charge, SessionView visit) {}

    public static void main(String[] args) throws Exception {
        if (args.length > 3) throw new IllegalArgumentException("Usage: MemberPricingDemo [airport-json] [v2-pricing-json] [members-json]");
        Path airport = Path.of(args.length > 0 ? args[0] : "files/config/airport-config.json");
        List<Path> files = args.length > 1 ? List.of(Path.of(args[1]))
                : List.of(Path.of("files/config/pricing-standard-v2.json"), Path.of("files/config/pricing-flexible-v2.json"));
        Path members = Path.of(args.length > 2 ? args[2] : "files/config/members-demo.json");
        System.out.println("\n" + RULE + "\n  MIA PARKING | MEMBER AND LONG-STAY PRICING\n" + RULE);
        System.out.println("  Each row starts a fresh visit. Simulated time advances immediately.");
        System.out.println("  Due = parking fee - discount - monthly coverage + overtime.");
        for (int i = 0; i < files.size(); i++) {
            System.out.println("\n  RUN " + (i + 1) + " / " + files.size());
            run(airport, files.get(i), members, System.out::println);
        }
        System.out.println("\n  PASS: All quotes match Core balances and remain frozen after bay departure.");
        System.out.println("  These are quotes. PaymentExitDemo separately demonstrates simulated payment and exit.");
        System.out.println(RULE);
    }

    static List<Result> run(Path airport, Path tariff, Path members, Consumer<String> out) throws Exception {
        var pricing = PricingConfig.load(tariff); var layout = AirportLayout.load(airport);
        if (pricing.schemaVersion() != 2) throw new IllegalArgumentException("This demonstration requires V2 pricing");
        var directory = MemberDirectory.load(members, Clock.fixed(START, ZoneOffset.UTC)); directory.validateAgainst(pricing);
        out.accept("\n" + RULE + "\n  " + pricing.schemeId() + " | " + pricing.currency() + " | " + layout.bays().size() + " bays\n" + RULE);
        out.accept("  File: " + tariff);
        for (var plan : pricing.subscriptions()) out.accept("  Monthly plan: " + plan.id() + " / " + pricing.currency() + " " + plan.price()
                + " (already active in the demo member data)");
        List<Result> results = new ArrayList<>();
        List<List<Scenario>> groups = List.of(
                List.of(row("Visitor: 2 h", null, 2), row("Subscriber: 2 h", "DEMO-SUBSCRIBER", 2),
                        row("Airport employee: 2 h", "DEMO-AIRPORT_EMPLOYEE", 2), row("Airline staff: 2 h", "DEMO-AIRLINE_STAFF", 2),
                        row("Transport: 2 h", "DEMO-PROFESSIONAL_TRANSPORT", 2)),
                List.of(new Scenario("Airport: 23 h 59 min", "DEMO-AIRPORT_EMPLOYEE", Duration.ofHours(24).minusMinutes(1), Duration.ofDays(1), START),
                        row("Airport: 24 h", "DEMO-AIRPORT_EMPLOYEE", 24), row("Airline: 24 h", "DEMO-AIRLINE_STAFF", 24),
                        row("Transport: 24 h", "DEMO-PROFESSIONAL_TRANSPORT", 24),
                        new Scenario("Transport: 24 h 1 min", "DEMO-PROFESSIONAL_TRANSPORT", Duration.ofDays(1).plusMinutes(1), Duration.ofDays(1), START)),
                List.of(row("Visitor: 16 days", null, 384), row("Subscriber: 16 days", "DEMO-SUBSCRIBER", 384),
                        row("Airline: 16 days", "DEMO-AIRLINE_STAFF", 384)),
                List.of(new Scenario("Subscriber: overtime", "DEMO-SUBSCRIBER", pricing.defaultOption().duration().plusMinutes(1),
                                pricing.defaultOption().duration(), START),
                        new Scenario("Transport: month ended", "DEMO-PROFESSIONAL_TRANSPORT", Duration.ofHours(12), Duration.ofHours(12),
                                Instant.parse("2026-11-30T20:00:00Z"))));
        String[] titles = {"[1] Same parking, verified member categories", "[2] Exact 24-hour conditions", "[3] Long stay: 2 weeks + 2 days", "[4] Overtime and expired monthly coverage"};
        for (int section = 0; section < groups.size(); section++) {
            out.accept("\n  " + titles[section]);
            out.accept(String.format("  %-27s %8s %8s %8s %8s %8s", "Scenario", "Park fee", "Discount", "Monthly", "Extra", "Due"));
            out.accept("  " + RULE.substring(2));
            for (Scenario scenario : groups.get(section)) {
                Result result = calculate(layout, pricing, directory.profiles(), scenario); results.add(result);
                var charge = result.charge();
                out.accept(String.format("  %-27s %8s %8s %8s %8s %8s", scenario.label(), charge.parkingFee(),
                        charge.discount(), charge.monthlyCoverage(), charge.overtimePenalty(), charge.total()));
                for (String notice : charge.notices()) out.accept("    Note: " + switch (notice) {
                    case "MONTHLY_VISIT_LIMIT_EXCEEDED" -> "Monthly visit limit exceeded; visitor rates apply.";
                    case "MONTHLY_PERIOD_EXCEEDED" -> "Monthly coverage expired before parking ended.";
                    case "DISCOUNT_DURATION_LIMIT" -> "This duration does not qualify for the employee discount.";
                    default -> "Selected duration exceeded; overtime is charged without a discount.";
                });
            }
        }
        return List.copyOf(results);
    }
    private static Scenario row(String label, String member, long hours) {
        Duration elapsed = Duration.ofHours(hours);
        return new Scenario(label, member, elapsed, hours == 2 ? null : elapsed, START);
    }
    private static Result calculate(AirportLayout layout, PricingConfig pricing, List<MemberDirectory.Profile> members, Scenario scenario) throws Exception {
        var time = new AtomicReference<>(scenario.entry());
        Clock clock = new Clock() {
            @Override public Instant instant() { return time.get(); }
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        };
        var core = new EntryParkingService(layout, clock, pricing, Duration.ofMinutes(10), Duration.ofMinutes(15),
                Optional.of(new MemberDirectory(members, clock)));
        Duration planned = scenario.planned() == null ? pricing.defaultOption().duration() : scenario.planned();
        String option = pricing.durationOptions().stream().filter(o -> o.duration().equals(planned)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Demo requires a planned-duration option for " + planned)).id();
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("MEMBER-DEMO", "US"), "M1", core.halls().getFirst(),
                "Demo Air", null, scenario.number(), false, false, option));
        var router = new CoreEventRouter(core);
        try (var simulation = new DeviceSimulation(router)) {
            var sensor = new SimulatedSpaceSensor("sensor-" + entry.spaceId(), entry.spaceId(), clock, core);
            simulation.register(sensor); simulation.startAll();
            time.set(time.get().plusSeconds(300)); sensor.simulatePresence(entry.sessionId(), true); router.verifyNoRejections();
            time.set(time.get().plus(scenario.parked())); sensor.simulatePresence(entry.sessionId(), false); router.verifyNoRejections();
        }
        var details = core.chargeDetails(entry.sessionId()); var visit = core.findSession(entry.sessionId()).orElseThrow();
        if (!details.total().equals(visit.amountDue()) || router.acceptedCount() != 2 || visit.status() != SessionStatus.AWAITING_EXIT)
            throw new IllegalStateException("Member quote/lifecycle verification failed");
        time.set(time.get().plus(Duration.ofMinutes(20)));
        if (!core.chargeDetails(entry.sessionId()).equals(details)) throw new IllegalStateException("Exit travel changed the quote");
        return new Result(scenario.label(), details, visit);
    }
}
