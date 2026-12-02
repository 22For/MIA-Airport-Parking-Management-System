/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import mia.parking.simulation.*;

/** Verified account -> declined payment -> purchase/replay -> renewal -> suspension -> a covered visit. */
public final class MembershipManagementDemo {
    private MembershipManagementDemo() {}
    private static final String NUMBER = "TRANSPORT-PURCHASE-DEMO";
    public static void main(String[] args) throws Exception {
        if (args.length > 2) throw new IllegalArgumentException("Usage: MembershipManagementDemo [airport-json] [v2-pricing-json]");
        var clock = new OperationsDemoClock();
        var pricing = PricingConfig.load(Path.of(args.length > 1 ? args[1] : "files/config/pricing-operations.json"));
        var core = new EntryParkingService(AirportLayout.load(Path.of(args.length > 0 ? args[0] : "files/config/airport-config.json")),
                clock, pricing, Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        var plan = core.monthlyPlans().getFirst();
        if (plan.maximumVisitDuration().compareTo(Duration.ofHours(2)) < 0)
            throw new IllegalArgumentException("This two-hour visit demo requires a monthly plan covering at least two hours");
        System.out.println("\n======================================================================");
        System.out.println("  MIA PARKING | MEMBERSHIP AND MONTHLY PURCHASE");
        System.out.println("======================================================================");
        System.out.println("  Pricing : " + pricing.schemeId() + " | " + core.dashboard().spaces().size() + " bays");
        System.out.println("  Plan    : " + plan.id() + " | " + plan.period() + " | " + plan.currency() + " " + plan.price());
        System.out.println("  All dates below are UTC. Time advances immediately. Payments are simulated.");

        section(1, "Create an operator-verified transport account");
        var create = new MemberUpdateRequest(UUID.randomUUID(), NUMBER, null, MemberCategory.PROFESSIONAL_TRANSPORT,
                clock.instant(), Instant.parse("2035-01-01T00:00:00Z"), true, 0);
        core.updateMember(create);
        expectRejected(() -> core.enter(entry(core)), ErrorCode.INVALID_REQUEST);
        System.out.println("  Account enabled; no paid monthly coverage yet. Transport entry: BLOCKED.");

        section(2, "Decline a simulated payment");
        core.setSubscriptionPaymentSimulator(r -> false); var failedRequest = purchase(core, plan);
        var failed = core.purchaseOrRenew(failedRequest);
        require(failed.status() == PaymentStatus.FAILED && core.findMember(NUMBER).orElseThrow().monthlyEnd() == null);
        System.out.println("  Result: FAILED | Collected: " + plan.currency() + " " + failed.amount() + " | Coverage: NONE");

        section(3, "Purchase one month with a new request");
        core.setSubscriptionPaymentSimulator(r -> true); var request = purchase(core, plan); var bought = core.purchaseOrRenew(request);
        require(bought.status() == PaymentStatus.PAID);
        System.out.println("  Result: PAID | Simulated amount: " + bought.currency() + " " + bought.amount());
        interval(bought);
        System.out.println("  Missing day in the next month is clamped to that month's last day.");

        section(4, "Replay the same successful request");
        require(bought.equals(core.purchaseOrRenew(request)) && core.getSubscriptionPurchases(NUMBER).size() == 2);
        require(failed.equals(core.purchaseOrRenew(failedRequest)));
        System.out.println("  Original receipt returned. No second charge; no extra month added.");
        System.out.println("  History: 1 declined attempt + 1 successful purchase.");

        section(5, "Renew early, one simulated hour later");
        clock.advance(Duration.ofHours(1)); var renewed = core.purchaseOrRenew(purchase(core, plan));
        require(renewed.periodStart().equals(bought.periodEnd())); interval(renewed);
        System.out.println("  Renewal starts at the previous expiry. Remaining paid time is kept.");

        section(6, "Suspend and re-enable the account");
        setEnabled(core, false); expectRejected(() -> core.enter(entry(core)), ErrorCode.INVALID_REQUEST);
        setEnabled(core, true);
        require(core.findMember(NUMBER).orElseThrow().monthlyEnd().equals(renewed.periodEnd()));
        System.out.println("  Suspended: entry BLOCKED. Re-enabled: paid coverage retained.");

        section(7, "Use B's sensor for a covered two-hour visit");
        var entry = core.enter(entry(core)); var router = new CoreEventRouter(core);
        var sensor = new SimulatedSpaceSensor("monthly-" + entry.spaceId(), entry.spaceId(), clock, core);
        try (var devices = new DeviceSimulation(router)) {
            devices.register(sensor); devices.startAll(); sensor.simulatePresence(entry.sessionId(), true);
            clock.advance(Duration.ofHours(2)); sensor.simulatePresence(entry.sessionId(), false); router.verifyNoRejections();
            var visit = core.findSession(entry.sessionId()).orElseThrow(); require(visit.amountDue().signum() == 0);
            System.out.println("  Parking duration : 2 h (within the configured single-visit limit)");
            System.out.println("  Parking balance  : " + visit.currency() + " " + visit.amountDue());
            System.out.println("  Visit state      : " + visit.status() + " (physical exit still pending)");
        }
        clock.set(renewed.periodEnd()); expectRejected(() -> core.enter(entry(core)), ErrorCode.INVALID_REQUEST);
        System.out.println("\n  At the exact expiry instant, a NEW transport visit is blocked until repurchase.");
        System.out.println("  PASS: Account updates, purchase, renewal, replay and parking eligibility verified.");
        System.out.println("======================================================================\n");
    }
    private static EntryRequest entry(EntryParkingService core) {
        var option = core.pricingCatalog().orElseThrow().options().stream().filter(o -> o.duration().compareTo(Duration.ofHours(2)) >= 0)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("The demo requires a planned-duration option of at least two hours"));
        return new EntryRequest(UUID.randomUUID(), new Vehicle("MONTHLY-DEMO", "US"), "MD1", core.halls().getFirst(), "Demo Air",
                null, NUMBER, false, false, option.id());
    }
    private static SubscriptionPurchaseRequest purchase(EntryParkingService core, MonthlyPlanView plan) {
        return new SubscriptionPurchaseRequest(UUID.randomUUID(), NUMBER, plan.id(), core.findMember(NUMBER).orElseThrow().version(),
                plan.price(), plan.currency(), PaymentMethod.CARD);
    }
    private static void setEnabled(EntryParkingService core, boolean enabled) {
        var member = core.findMember(NUMBER).orElseThrow();
        core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), NUMBER, member.user(), member.category(),
                member.validFrom(), member.validUntil(), enabled, member.version()));
    }
    private static void interval(SubscriptionPurchaseResult result) {
        System.out.println("  Start (included): " + result.periodStart());
        System.out.println("  End   (excluded): " + result.periodEnd());
    }
    private static void section(int number, String title) { System.out.println("\n  [" + number + "] " + title); }
    private static void require(boolean valid) { if (!valid) throw new IllegalStateException("Membership demo check failed"); }
    private static void expectRejected(Runnable action, ErrorCode code) {
        try { action.run(); throw new IllegalStateException("Expected rejection: " + code); }
        catch (ParkingException ex) { if (ex.code() != code) throw ex; }
    }
}
