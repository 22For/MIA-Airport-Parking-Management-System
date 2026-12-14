/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;
import mia.parking.simulation.*;

/** Full ordinary-visitor payment/exit journey using B's actual simulated devices. No database or bank required. */
public final class PaymentExitDemo {
    private static final String RULE = "----------------------------------------------------------------------";
    private PaymentExitDemo() {}
    record Result(EntryParkingService core, UUID sessionId, BigDecimal fee) {}

    public static void main(String[] args) throws Exception {
        if (args.length > 3)
            throw new IllegalArgumentException("Usage: PaymentExitDemo [airport-json] [pricing-json] [exit-binding-json]");
        Path airport = Path.of(args.length > 0 ? args[0] : "files/config/airport-config.json");
        List<Path> tariffs = args.length > 1 ? List.of(Path.of(args[1]))
                : List.of(Path.of("files/config/pricing-standard.json"), Path.of("files/config/pricing-flexible.json"));
        var binding = ExitBindingConfig.load(Path.of(args.length > 2 ? args[2] : "files/config/exit-binding.json"));
        heading(System.out::println, "MIA PARKING | PAYMENT AND PHYSICAL EXIT");
        System.out.println("  Local card simulation only; no real money is charged.");
        System.out.println("  5 min to bay -> park 3 h 1 min -> 5 min to exit -> pay -> cross.");
        System.out.println("  Each tariff uses a fresh Core and devices. Time advances immediately.");
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < tariffs.size(); i++) {
            System.out.println("\n  RUN " + (i + 1) + " / " + tariffs.size());
            results.add(run(airport, tariffs.get(i), binding, System.out::println));
        }
        heading(System.out::println, "FINAL COMPARISON | Same parking, different JSON");
        System.out.printf("  %-24s %10s %10s %10s %s%n", "Tariff", "Fee", "Paid*", "Balance", "Visit");
        for (Result result : results) {
            var view = result.core().findSession(result.sessionId()).orElseThrow();
            BigDecimal paid = result.core().getPayments(result.sessionId()).stream().filter(p -> p.status() == PaymentStatus.PAID)
                    .map(Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            System.out.printf("  %-24s %10s %10s %10s %s%n", result.core().pricingCatalog().orElseThrow().schemeId(),
                    result.fee(), paid, view.amountDue(), view.status());
        }
        System.out.println("\n  *Paid means a successful simulated CARD payment in the configured currency.");
        System.out.println("  PASS: Payment, gate authorization, physical exit and shutdown verified.");
        System.out.println(RULE);
    }

    static Result run(Path airport, Path tariff, ExitBindingConfig binding, Consumer<String> out) throws Exception {
        var pricing = PricingConfig.load(tariff);
        var time = new AtomicReference<>(Instant.parse("2026-11-29T08:00:00Z"));
        Clock clock = new Clock() {
            @Override public Instant instant() { return time.get(); }
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        };
        var core = new EntryParkingService(AirportLayout.load(airport), clock, pricing,
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        var gate = new SimulatedGateDevice(binding.gateDeviceId(), binding.gateId(), clock, core);
        var exit = new SimulatedExitSensor(binding.exitSensorDeviceId(), binding.gateId(), clock, core);
        core.bindExitGate(binding.gateId(), gate, exit);
        var router = new CoreEventRouter(core);
        Map<String, SimulatedSpaceSensor> sensors = new LinkedHashMap<>();
        heading(out, pricing.schemeId() + " | " + pricing.currency());
        out.accept("  File: " + tariff);
        out.accept("  Exit role explicitly assigned to Gate " + binding.gateId());
        EntryResult entry; BigDecimal fee;
        try (var devices = new DeviceSimulation(router)) {
            for (var bay : core.dashboard().spaces()) {
                var sensor = new SimulatedSpaceSensor("sensor-" + bay.spaceId(), bay.spaceId(), clock, core);
                sensors.put(bay.spaceId(), sensor); devices.register(sensor);
            }
            devices.register(gate); devices.register(exit); devices.startAll();
            out.accept("\n  [1] Start " + sensors.size() + " bay sensors + exit sensor + gate");
            require(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.ONLINE), "Devices must report ONLINE");
            entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("PAYMENT-DEMO", "US"),
                    "D1", core.halls().getFirst(), "Demo Air", null, null, false, false));
            time.set(time.get().plusSeconds(300)); sensors.get(entry.spaceId()).simulatePresence(entry.sessionId(), true);
            router.verifyNoRejections();
            time.set(time.get().plus(Duration.ofHours(3)).plusSeconds(60)); sensors.get(entry.spaceId()).simulatePresence(entry.sessionId(), false);
            router.verifyNoRejections(); fee = view(core, entry).amountDue();
            out.accept("\n  [2] Leave bay after 3 h 1 min");
            out.accept("  Bay " + entry.spaceId() + ": FREE | Visit: AWAITING_EXIT");
            out.accept("  Parking fee: " + pricing.currency() + " " + fee);
            time.set(time.get().plusSeconds(300));
            require(view(core, entry).amountDue().compareTo(fee) == 0, "Travel must not extend parking billing");

            out.accept("\n  [3] Reach exit after 5 min; try opening before payment");
            core.readExitPlate(binding.gateId(), "PAYMENT-DEMO", "US");
            try { core.requestExit(entry.sessionId(), binding.gateId()); throw new IllegalStateException("Unpaid gate opened"); }
            catch (ParkingException ex) { require(ex.code() == ErrorCode.PAYMENT_REQUIRED, "Expected payment check"); }
            require(!gate.isOpen(), "Unpaid gate must remain closed");
            out.accept("  BLOCKED: PAYMENT_REQUIRED | Gate: CLOSED");

            out.accept("\n  [4] Simulate a declined card, then retry with a new request ID");
            core.setCardPaymentSimulator(request -> false);
            var failed = core.payAtExit(payment(core, entry), binding.gateId());
            require(failed.status() == PaymentStatus.FAILED && failed.receipt() == null, "Decline must not produce a receipt");
            out.accept("  First attempt: FAILED | Balance: " + failed.remainingDue());
            core.setCardPaymentSimulator(request -> true);
            var request = payment(core, entry); var paid = core.payAtExit(request, binding.gateId());
            require(paid.status() == PaymentStatus.PAID && view(core, entry).amountDue().signum() == 0, "Payment must settle balance");
            require(core.payAtExit(request, binding.gateId()).equals(paid) && core.getPayments(entry.sessionId()).size() == 2, "Replay must not charge twice");
            out.accept("  New attempt  : PAID (simulated) | Balance: " + paid.remainingDue());
            out.accept("  Replay same request: same receipt, no extra payment");

            out.accept("\n  [5] Request exit after settlement");
            core.requestExit(entry.sessionId(), binding.gateId());
            require(gate.isOpen() && view(core, entry).status() == SessionStatus.AWAITING_EXIT && view(core, entry).exitTime() == null,
                    "An OPEN gate is not a physical exit");
            out.accept("  Gate: OPEN | Visit: AWAITING_EXIT | Physical exit: not yet observed");

            out.accept("\n  [6] B's exit sensor observes the vehicle crossing");
            time.set(time.get().plusSeconds(10)); exit.simulateExit(entry.sessionId()); router.verifyNoRejections();
            require(view(core, entry).status() == SessionStatus.CLOSED && view(core, entry).exitTime().equals(clock.instant()), "Physical exit must close visit");
            require(!gate.isOpen() && core.dashboard().activeSessions().isEmpty(), "Close gate and remove visit from active dashboard");
            out.accept("  Gate: CLOSED | Visit: CLOSED | Balance: " + view(core, entry).amountDue());
            out.accept("  Physical exit time: " + view(core, entry).exitTime());
            require(router.acceptedCount() == 3, "Expected arrival, departure and physical exit");
        }
        require(!gate.isOpen() && core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE), "Shutdown must close gate and report OFFLINE");
        out.accept("\n  [7] Stop devices: all OFFLINE; gate stays CLOSED");
        out.accept("  PASS: 3 device events accepted; 1 decline + 1 simulated payment.");
        return new Result(core, entry.sessionId(), fee);
    }
    private static SessionView view(EntryParkingService core, EntryResult entry) { return core.findSession(entry.sessionId()).orElseThrow(); }
    private static PaymentRequest payment(EntryParkingService core, EntryResult entry) {
        var view = view(core, entry);
        return new PaymentRequest(UUID.randomUUID(), entry.sessionId(), view.amountDue(), view.currency(), PaymentMethod.CARD);
    }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private static void heading(Consumer<String> out, String title) { out.accept("\n" + RULE); out.accept("  " + title); out.accept(RULE); }
}
