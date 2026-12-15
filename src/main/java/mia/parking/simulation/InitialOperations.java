/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import mia.parking.core.*;
import mia.parking.core.membership.*;
import mia.parking.core.persistence.*;
import mia.parking.core.pricing.*;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;

/**
 * Builds a first-installation data set, including the observations behind each imported visit.
 * No writes to a live store. Recovery uses the same validation as any other snapshot.
 */
public final class InitialOperations {
    private record Config(String defaultProfile, int historyVisits, int flightWaves,
                          Map<MemberCategory,Integer> accounts, Map<String,Map<String,Integer>> profiles) {}
    private static final Duration ARRIVAL = Duration.ofMinutes(10), EXIT = Duration.ofMinutes(15);
    private final Instant now;
    private final AirportLayout layout;
    private final PricingConfig prices;
    private final ConfiguredPricingService quote;
    private final MemberRegistry registry;
    private final Map<String,ParkingSpaceState> spaces = new LinkedHashMap<>();
    private final List<ParkingSession> sessions = new ArrayList<>();
    private final List<ParkingSnapshot.AcceptedEntry> entries = new ArrayList<>();
    private final List<DeviceEvent> events = new ArrayList<>();
    private final List<ParkingSnapshot.AcceptedPayment> payments = new ArrayList<>();
    private final List<ParkingSnapshot.ObservedExit> exits = new ArrayList<>();
    private final List<ParkingSnapshot.SessionEligibility> eligibility = new ArrayList<>();
    private final List<CoreRecord> journal = new ArrayList<>();
    private final List<AlertView> alerts = new ArrayList<>();
    private final List<MembershipRecords.Update> updates = new ArrayList<>();
    private final List<MembershipRecords.Purchase> purchases = new ArrayList<>();
    private long sequence;

    public record Installation(String profile, ParkingSnapshot snapshot) {}

    public static Installation load(Path config, Instant now, String requested) throws Exception {
        var settings = new ObjectMapper().readValue(config.resolve("initial-operations.json").toFile(), Config.class);
        String profile = requested == null ? settings.defaultProfile() : requested;
        var targets = settings.profiles().get(profile);
        if (targets == null || settings.historyVisits() < 0 || settings.historyVisits() > 10000
                || settings.flightWaves() < 1 || settings.flightWaves() > 100)
            throw new IllegalArgumentException("Check initial-operations.json profile, historyVisits and flightWaves");
        var data = new InitialOperations(config, now, settings.flightWaves());
        return new Installation(profile, data.build(settings, targets));
    }

    private InitialOperations(Path config, Instant now, int waves) throws Exception {
        this.now = now;
        var airport = AirportLayout.load(config.resolve("airport-10000.json"));
        var flights = new ArrayList<FlightView>();
        var base = airport.operations().flights();
        Instant first = base.stream().map(FlightView::scheduledAt).min(Comparator.naturalOrder()).orElseThrow();
        var carriers = List.of("Coastal", "Meridian", "Summit", "Harbor");
        for (int i = 0; i < waves; i++) {
            for (var f : base) {
                var time = now.plusSeconds(3600 + i * 21600L).plus(Duration.between(first, f.scheduledAt()));
                flights.add(new FlightView(i == 0 ? f.flightNumber() : "MI" + (1000 + flights.size()),
                        i == 0 ? f.airline() : carriers.get(flights.size() % carriers.size()), f.hall(), time, f.departure()));
            }
        }
        layout = airport.withInitialFlights(flights);
        prices = PricingConfig.load(config.resolve("pricing-operations.json"));
        quote = new ConfiguredPricingService(prices);
        registry = new MemberRegistry(List.of(), prices, Clock.fixed(now, ZoneOffset.UTC));
    }

    private ParkingSnapshot build(Config config, Map<String,Integer> targets) {
        var zones = new LinkedHashMap<String,List<AirportLayout.Bay>>();
        for (var bay : layout.bays()) {
            zones.computeIfAbsent(bay.space().zone(), k -> new ArrayList<>()).add(bay);
            spaces.put(bay.space().spaceId(), new ParkingSpaceState(bay.space().spaceId(), OccupancyStatus.FREE,
                    OperationalStatus.ENABLED, null, 0, now.minus(Duration.ofDays(90))));
        }
        if (!zones.keySet().equals(targets.keySet())) throw new IllegalArgumentException("Profile zones must match the airport");
        var parked = new ArrayList<AirportLayout.Bay>();
        zones.forEach((zone, bays) -> {
            int count = targets.get(zone);
            if (count < 0 || count > bays.size()) throw new IllegalArgumentException("Invalid occupancy in " + zone);
            // Spread load across groups. Keep the first bay of each group for live arrivals.
            for (int i = 0; i < bays.size(); i++)
                if ((i+1)*count / bays.size() != i*count / bays.size()) parked.add(bays.get(i));
        });
        Collections.shuffle(parked, new Random(2411));
        var used = new EnumMap<MemberCategory,Integer>(MemberCategory.class);
        for (var category : MemberCategory.values()) {
            int count = config.accounts().getOrDefault(category, 0);
            if (count < 1 || count > 10000) throw new IllegalArgumentException("Invalid account count for " + category);
            for (int i = 1; i <= count; i++) register(category, i);
        }
        // Past visits end before any imported active visit starts. Distinct bays avoid overlapping ownership.
        var past = new ArrayList<>(layout.bays().stream().filter(b -> layout.operations().rule(b.group().groupId()).use() == BayUse.GENERAL)
                .toList());
        Collections.shuffle(past, new Random(1412));
        Instant firstActive = now.minusSeconds(90 + 5L * parked.size());
        for (int i = 0; i < config.historyVisits(); i++) {
            var bay = past.get(i % past.size());
            var at = firstActive.minusSeconds(7200 + 600L * (config.historyVisits() - i));
            visit(bay, "HIST-" + (10001+i), at, null, 600 + i % 12 * 420);
        }
        for (int i = 0; i < parked.size(); i++) {
            var bay = parked.get(i);
            var rule = layout.operations().rule(bay.group().groupId());
            MemberCategory category = switch (rule.use()) {
                case AIRPORT_EMPLOYEE -> MemberCategory.AIRPORT_EMPLOYEE;
                case AIRLINE_STAFF -> MemberCategory.AIRLINE_STAFF;
                default -> null;
            };
            String number = null;
            if (category != null) {
                int index = 1 + used.merge(category, 1, Integer::sum);
                number = number(category, index);
                if (registry.find(number).isEmpty()) register(category, index);
            }
            visit(bay, "LOT-" + (10001+i), firstActive.plusSeconds(5L*i), number, 0);
        }
        var ops = new OperationsSnapshot(alerts, registry.accounts(), updates, purchases, journal);
        return new ParkingSnapshot(ParkingSnapshot.CURRENT_VERSION, layout.toJson(), prices.toJson(), ARRIVAL, EXIT,
                List.copyOf(spaces.values()), sessions, entries, events, payments, exits, List.of(), eligibility, ops);
    }

    private static String number(MemberCategory category, int index) {
        return index == 1 ? "DEMO-" + category : "MIA-" + category + "-" + index;
    }

    private void register(MemberCategory category, int index) {
        String number = number(category, index);
        Instant start = now.minus(Duration.ofDays(1));
        var update = registry.prepare(new MemberUpdateRequest(UUID.randomUUID(), number,
                new RegisteredUser(UUID.randomUUID(), category.name().replace('_',' ') + " " + index, number),
                category, start, now.plus(Duration.ofDays(365)), true, 0), start);
        registry.apply(update);
        updates.add(update);
        if (category == MemberCategory.PROFESSIONAL_TRANSPORT) {
            var plan = registry.plans().getFirst();
            var request = new SubscriptionPurchaseRequest(UUID.randomUUID(), number, plan.id(), 1, plan.price(),
                    plan.currency(), PaymentMethod.CARD);
            var purchase = registry.prepare(request, now);
            var receipt = registry.record(request, now, purchase, UUID.randomUUID(), true);
            registry.apply(receipt, purchase);
            purchases.add(receipt);
        }
    }

    static boolean imported(UUID id, EntryRequest request) {
        return request != null && request.requestId().equals(importKey(id));
    }

    private static UUID importKey(UUID id) {
        return UUID.nameUUIDFromBytes(("initial-lot/" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void visit(AirportLayout.Bay bay, String plate, Instant at, String number, int seconds) {
        var space = bay.space();
        var rule = layout.operations().rule(bay.group().groupId());
        var kinds = rule.vehicles().stream().sorted().toList();
        var kind = kinds.get(sessions.size() % kinds.size());
        var car = new Vehicle(plate, "US", kind);
        String id = space.spaceId();
        UUID sid = UUID.randomUUID();
        boolean closed = seconds > 0;
        var member = number == null ? null : registry.findEligibility(number, at).orElseThrow();
        if (member != null) eligibility.add(new ParkingSnapshot.SessionEligibility(sid, member));
        String tariff = closed ? (seconds <= 3600 || sessions.size() % 7 == 0 ? "H1" : "H2")
                : rule.use() == BayUse.LONG_STAY ? "WEEK_1" : "DAY_1";
        var request = new EntryRequest(importKey(sid), car, null, space.hall(), null, null, number,
                space.chargingAvailable() && sessions.size() % 4 == 0, space.accessible(), tariff, "IN");
        var option = quote.resolveOption(request, member);
        var travel = layout.operations().arrivalWindow(bay, "IN", ARRIVAL);
        var crossed = at.plusSeconds(4);
        var arrival = crossed.plusSeconds(25 + sessions.size() % 40);
        var leave = closed ? arrival.plusSeconds(seconds) : null;
        var exit = closed ? leave.plusSeconds(55) : null;
        var s = new ParkingSession(sid, car, member == null ? null : member.userId(), number, null, space.hall(), null,
                option.duration(), request.chargingRequired(), request.accessibilityRequired(), id,
                closed ? SessionStatus.CLOSED : SessionStatus.PARKED, at, crossed.plus(travel), arrival, leave,
                closed ? leave.plus(layout.operations().arrivalWindow(bay, "OUT", EXIT)) : null, exit,
                prices.schemeId(), option.id(), closed ? "OUT" : null);
        sessions.add(s);
        entries.add(new ParkingSnapshot.AcceptedEntry(request, new EntryResult(sid, id,
                "Zone " + space.zone() + ", space " + id, at.plus(travel), option.duration()), 0L, true));
        var passage = new DeviceEvent(UUID.randomUUID(), "IN-reader", DeviceEventType.ENTRY_PASSED, crossed, sid, null, car, null);
        events.add(passage);
        journal.add(new CoreRecord.Traffic(UUID.randomUUID(), crossed, ++sequence, passage.eventId(), sid, "IN", crossed, true, true, true));
        events.add(new DeviceEvent(UUID.randomUUID(), "bay-" + id, DeviceEventType.SPACE_ARRIVED, arrival, sid, id, car, null));
        spaces.put(id, new ParkingSpaceState(id, closed ? OccupancyStatus.FREE : OccupancyStatus.OCCUPIED,
                OperationalStatus.ENABLED, closed ? null : sid, spaces.get(id).version() + (closed ? 3 : 2), closed ? leave : arrival));
        if (!closed) return;
        if (seconds > option.duration().toSeconds()) alerts.add(new AlertView(UUID.randomUUID(), AlertView.Type.PARKING_OVERTIME,
                arrival.plus(option.duration()).plusSeconds(1), leave, sid, id, null, "Past stay exceeded the selected tariff"));
        events.add(new DeviceEvent(UUID.randomUUID(), "bay-" + id, DeviceEventType.SPACE_LEFT, leave, sid, id, car, null));
        var fee = quote.calculateCharge(s, leave, member);
        var payment = new Payment(UUID.randomUUID(), sid, fee, prices.currency(), PaymentMethod.CARD, PaymentStatus.PAID,
                exit.minusSeconds(4), "CARD-" + plate);
        payments.add(new ParkingSnapshot.AcceptedPayment(new PaymentRequest(UUID.randomUUID(), sid, fee, prices.currency(), PaymentMethod.CARD),
                payment, new PaymentResult(payment.paymentId(), PaymentStatus.PAID, BigDecimal.ZERO, prices.currency(), payment.reference()),
                payment.paidAt(), ++sequence));
        var departed = new DeviceEvent(UUID.randomUUID(), "OUT-reader", DeviceEventType.EXIT_DETECTED, exit, sid, null, car, null);
        events.add(departed);
        exits.add(new ParkingSnapshot.ObservedExit(departed.eventId(), sid, "OUT", BigDecimal.ZERO, prices.currency(), false, ++sequence));
    }
}
