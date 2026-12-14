/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.persistence.JdbcCoreStore;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.simulation.*;

/** Run init, park, resume, leave, pay and exit in separate JVMs to observe database-backed recovery. */
public final class RecoveryDemo {
    private RecoveryDemo() {}

    public static void main(String[] args) throws Exception {
        String command = args.length == 0 ? "resume" : args[0];
        if (!Set.of("init", "park", "resume", "leave", "pay", "exit", "migrate-space-labels").contains(command)
                || (command.equals("init") ? args.length > 4 : Set.of("exit", "park").contains(command) ? args.length > 2 : args.length > 1))
            throw new IllegalArgumentException("Usage: RecoveryDemo init [airport-json] [pricing-json] [members-json] | park [membership-number] | resume | leave | pay | exit [exit-binding-json] | migrate-space-labels");
        var store = JdbcCoreStore.fromEnvironment();
        if (command.equals("migrate-space-labels")) {
            System.out.println(store.migrateSpaceLabels() ? "Parking-space IDs and labels migrated."
                    : "Parking-space labels already have a separate column.");
            return;
        }
        store.createSchema();
        Clock clock = Clock.systemUTC();
        EntryParkingService core;
        if (command.equals("init")) {
            core = EntryParkingService.initialize(store,
                    AirportLayout.load(Path.of(args.length > 1 ? args[1] : "files/config/airport-config.json")), clock,
                    PricingConfig.load(Path.of(args.length > 2 ? args[2] : "files/config/pricing-standard.json")),
                    Duration.ofMinutes(10), Duration.ofMinutes(15), args.length > 3
                            ? MemberDirectory.load(Path.of(args[3]), clock) : new MemberDirectory(List.of(), clock));
        } else core = EntryParkingService.recover(store, clock);

        System.out.println("\n======================================================================");
        System.out.println("  DATABASE RECOVERY | " + command.toUpperCase(Locale.ROOT));
        System.out.println("======================================================================");
        System.out.println(command.equals("init")
                ? "  First installation: airport and tariff saved to MySQL."
                : "  Restored from MySQL; no airport or pricing file was read.");
        System.out.println("  Gates : " + core.getGateIds());
        System.out.println("  Zones : " + core.getZones().stream().map(ZoneView::zoneId).toList());
        System.out.println("  Bays  : " + core.dashboard().spaces().size());
        System.out.println("  Tariff: " + core.pricingCatalog().orElseThrow().schemeId());

        if (command.equals("park")) {
            if (!core.dashboard().activeSessions().isEmpty())
                throw new IllegalStateException("This classroom demo accepts one visit. Use resume or leave to inspect it.");
            var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("RESTART-DEMO", "US"),
                    "R1", core.halls().getFirst(), "Demo Air", null, args.length > 1 ? args[1] : null, false, false));
            signal(core, entry.sessionId(), entry.spaceId(), true, clock);
            System.out.println("\n  Arrival committed. The next run will recover this same visit.");
        } else if (command.equals("leave")) {
            var sessions = core.dashboard().activeSessions();
            if (sessions.size() != 1 || sessions.getFirst().status() != SessionStatus.PARKED)
                throw new IllegalStateException("The demo needs exactly one PARKED visit before leave");
            var session = sessions.getFirst();
            signal(core, session.sessionId(), session.spaceId(), false, clock);
            System.out.println("\n  Departure committed. The bay is reusable; the visit awaits physical exit.");
        } else if (command.equals("pay")) {
            var session = awaitingExit(core);
            if (session.amountDue().signum() == 0) {
                System.out.println("\n  Already settled: no new payment was submitted.");
            } else {
                var paid = core.pay(new PaymentRequest(UUID.randomUUID(), session.sessionId(), session.amountDue(),
                        session.currency(), PaymentMethod.CARD));
                System.out.println("\n  " + paid.receipt());
                System.out.println("  Payment committed. Balance: " + paid.remainingDue() + "; physical exit still pending.");
            }
        } else if (command.equals("exit")) {
            var session = awaitingExit(core);
            var binding = ExitBindingConfig.load(Path.of(args.length > 1 ? args[1] : "files/config/exit-binding.json"));
            var router = new CoreEventRouter(core);
            var gate = new SimulatedGateDevice(binding.gateDeviceId(), binding.gateId(), clock, core);
            var sensor = new SimulatedExitSensor(binding.exitSensorDeviceId(), binding.gateId(), clock, core);
            core.bindExitGate(binding.gateId(), gate, sensor);
            try (var devices = new DeviceSimulation(router)) {
                devices.register(gate); devices.register(sensor); devices.startAll();
                core.readExitPlate(binding.gateId(), session.plateNumber(), "US");
                core.requestExit(session.sessionId(), binding.gateId());
                System.out.println("\n  Gate OPEN; visit remains AWAITING_EXIT until the sensor reports crossing.");
                sensor.simulateExit(session.sessionId()); router.verifyNoRejections();
                if (gate.isOpen() || router.acceptedCount() != 1) throw new IllegalStateException("Exit/closure was not confirmed");
                System.out.println("  Physical exit committed; visit CLOSED, gate CLOSED.");
            }
        }
        // Include closed history so a subsequent resume proves that physical exit survived a new JVM.
        for (var saved : store.load().orElseThrow().snapshot().sessions()) {
            var session = core.findSession(saved.sessionId()).orElseThrow();
            var bay = core.dashboard().spaces().stream().filter(s -> s.spaceId().equals(session.spaceId())).findFirst().orElseThrow();
            System.out.println("\n  Session ID    : " + session.sessionId());
            System.out.println("  Space / state : " + session.spaceId() + " / " + bay.occupancy());
            System.out.println("  Session state : " + session.status());
            System.out.println("  Parking start : " + session.parkingStartTime());
            System.out.println("  Leave bay     : " + session.leaveSpaceTime());
            System.out.println("  Exit deadline : " + session.exitDeadline());
            System.out.println("  Physical exit : " + session.exitTime());
            System.out.println("  Amount due    : " + session.currency() + " " + session.amountDue().toPlainString());
            System.out.println("  Payments      : " + core.getPayments(session.sessionId()).stream()
                    .map(p -> p.status() + " " + p.amount() + " (simulated)").toList());
        }
        System.out.println("\n  Every acknowledged state change was committed before this JVM exits.");
        System.out.println("  Device status is refreshed on reconnection; it is not restored as ONLINE.");
        System.out.println("  Amount due is the unpaid balance. Card decisions are simulated; no real money moves.");
        System.out.println("======================================================================");
    }

    private static SessionView awaitingExit(EntryParkingService core) {
        var sessions = core.dashboard().activeSessions();
        if (sessions.size() != 1 || sessions.getFirst().status() != SessionStatus.AWAITING_EXIT)
            throw new IllegalStateException("This classroom command needs exactly one AWAITING_EXIT visit");
        return sessions.getFirst();
    }

    private static void signal(EntryParkingService core, UUID sessionId, String spaceId, boolean present, Clock clock) {
        var router = new CoreEventRouter(core);
        try (var devices = new DeviceSimulation(router)) {
            var sensor = new SimulatedSpaceSensor("sensor-" + spaceId, spaceId, clock, core);
            devices.register(sensor); devices.startAll();
            sensor.simulatePresence(sessionId, present); router.verifyNoRejections();
            if (router.acceptedCount() != 1) throw new IllegalStateException("Expected one accepted sensor event");
        }
    }
}
