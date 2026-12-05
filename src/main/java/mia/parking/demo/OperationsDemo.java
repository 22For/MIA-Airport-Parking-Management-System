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

/** Deterministic incident demonstration; a real application owns a CoreMonitor instead of advancing time. */
public final class OperationsDemo {
    private OperationsDemo() {}
    public static void main(String[] args) throws Exception {
        if (args.length > 2) throw new IllegalArgumentException("Usage: OperationsDemo [airport-json] [pricing-json]");
        var clock = new OperationsDemoClock();
        var core = new EntryParkingService(AirportLayout.load(Path.of(args.length > 0 ? args[0] : "files/config/airport-config.json")), clock,
                PricingConfig.load(Path.of(args.length > 1 ? args[1] : "files/config/pricing-standard.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        System.out.println("\n======================================================================");
        System.out.println("  MIA PARKING | TIMEOUTS AND DEVICE FAULTS");
        System.out.println("======================================================================");
        System.out.println("  Bays: " + core.dashboard().spaces().size() + " | Tariff: " + core.pricingCatalog().orElseThrow().schemeId());
        System.out.println("  Simulated time advances immediately. No real waiting.");

        System.out.println("\n  [1] A vehicle fails to reach its reserved bay");
        var absent = core.enter(entry(core)); clock.set(absent.arrivalDeadline()); core.checkTimeouts();
        require(visit(core, absent).status() == SessionStatus.ASSIGNED);
        System.out.println("  At the exact deadline : ASSIGNED / RESERVED (still allowed)");
        clock.advance(Duration.ofSeconds(1)); core.checkTimeouts(); core.checkTimeouts();
        require(visit(core, absent).status() == SessionStatus.CANCELLED && core.getAlerts().size() == 1);
        System.out.println("  One second later     : CANCELLED / FREE / one ARRIVAL_TIMEOUT alert");
        System.out.println("  Cancellation releases the reservation; it does not prove a physical exit.");

        var entry = core.enter(entry(core)); require(entry.spaceId().equals(absent.spaceId()));
        var router = new CoreEventRouter(core); var sensor = new SimulatedSpaceSensor("ops-" + entry.spaceId(), entry.spaceId(), clock, core);
        try (var devices = new DeviceSimulation(router)) {
            devices.register(sensor); devices.startAll(); sensor.simulatePresence(entry.sessionId(), true);
            System.out.println("\n  [2] Another vehicle uses the freed bay and parks too long");
            Duration parked = entry.resolvedDuration().plusHours(1).plusMinutes(1);
            clock.advance(parked); core.checkTimeouts();
            require(bay(core, entry).occupancy() == OccupancyStatus.OCCUPIED);
            System.out.println("  Bay: " + entry.spaceId() + " | OCCUPIED | PARKED | duration: " + parked.toHours() + " h " + parked.toMinutesPart() + " min");
            System.out.println("  PARKING_OVERTIME raised. Core keeps the occupied bay and applies configured pricing.");

            System.out.println("\n  [3] B reports a sensor fault while the vehicle is still parked");
            sensor.reportFault("Demo: sensor disconnected"); router.verifyNoRejections();
            require(bay(core, entry).operation() == OperationalStatus.DISABLED && bay(core, entry).occupancy() == OccupancyStatus.OCCUPIED);
            System.out.println("  FAULT status + DEVICE_FAULT event -> one incident.");
            System.out.println("  Bay: DISABLED + OCCUPIED. The vehicle and its visit are preserved.");

            System.out.println("\n  [4] Repair, self-test and explicit operator reactivation");
            sensor.completeSelfTest(); require(bay(core, entry).operation() == OperationalStatus.DISABLED);
            core.setSpaceOperation(entry.spaceId(), OperationalStatus.ENABLED);
            System.out.println("  ONLINE resolves the fault alert. Operator re-enables the bay separately.");
            System.out.println("  Bay: ENABLED + OCCUPIED (still the same parked vehicle).");

            System.out.println("\n  [5] B reports departure, then the vehicle misses its exit deadline");
            sensor.simulatePresence(entry.sessionId(), false); router.verifyNoRejections();
            var due = visit(core, entry).amountDue(); clock.advance(Duration.ofMinutes(20)); core.checkTimeouts();
            require(visit(core, entry).amountDue().equals(due) && visit(core, entry).status() == SessionStatus.AWAITING_EXIT);
            System.out.println("  Bay: FREE | Visit: AWAITING_EXIT | Parking due: " + visit(core, entry).currency() + " " + due);
            System.out.println("  EXIT_TIMEOUT raised. Travel adds no parking fee; no physical exit is fabricated.");
        }
        System.out.println("\n  INCIDENT HISTORY");
        System.out.printf("  %-22s %-10s %s%n", "Type", "State", "Bay");
        for (var alert : core.getAlerts()) System.out.printf("  %-22s %-10s %s%n", alert.type(), alert.active() ? "ACTIVE" : "RESOLVED", alert.spaceId());
        require(core.getAlerts().size() == 4);
        System.out.println("\n  Arrival/exit alerts remain visible for security follow-up.");
        System.out.println("  PASS: No-show release, overtime, B fault handling and recovery checks passed.");
        System.out.println("======================================================================\n");
    }
    private static EntryRequest entry(EntryParkingService core) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("OPERATIONS-DEMO", "US"), "OP1", core.halls().getFirst(), "Air", null, null, false, false);
    }
    private static SessionView visit(EntryParkingService core, EntryResult entry) { return core.findSession(entry.sessionId()).orElseThrow(); }
    private static SpaceView bay(EntryParkingService core, EntryResult entry) {
        return core.dashboard().spaces().stream().filter(b -> b.spaceId().equals(entry.spaceId())).findFirst().orElseThrow();
    }
    private static void require(boolean valid) { if (!valid) throw new IllegalStateException("Operations demo check failed"); }
}
