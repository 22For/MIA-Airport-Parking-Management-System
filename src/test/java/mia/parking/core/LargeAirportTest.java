/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import org.junit.jupiter.api.*;

/** A's scale checks use Core input events, not a claim of 10,000 simultaneous device journeys. */
@Timeout(120)
class LargeAirportTest extends OperationsFixture {
    static final Path AIRPORT = Path.of("files/config/airport-10000.json");
    AirportLayout layout;
    @BeforeEach void prepare() throws Exception {
        layout = AirportLayout.load(AIRPORT);
        core = new EntryParkingService(layout, clock, PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }
    EntryRequest request(int index) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("SCALE-" + index, "US"), null,
                new Hall(List.of("H1", "H3", "H5").get(index % 3)), null, null, null, false, false, "H2", "IN");
    }
    @Test void tenThousandDistinctBaysHaveTheSameCategoryProportionsInEveryZone() {
        assertEquals(10_000, layout.bays().size());
        assertEquals(10_000, layout.bays().stream().map(b -> b.space().spaceId()).distinct().count());
        record Kind(BayUse use, Set<VehicleKind> vehicles, boolean accessible, boolean charging) {}
        Map<Kind, Integer> reference = null;
        for (var zone : core.getZoneCapacity()) {
            assertEquals(zone.zoneId().equals("A") ? 4000 : 3000, zone.total());
            Map<Kind, Integer> mix = new HashMap<>();
            for (var bay : layout.bays().stream().filter(b -> b.space().zone().equals(zone.zoneId())).toList()) {
                var rule = layout.operations().rule(bay.group().groupId());
                mix.merge(new Kind(rule.use(), rule.vehicles(), bay.space().accessible(), bay.space().chargingAvailable()), 1, Integer::sum);
            }
            if (reference == null) reference = mix;
            else {
                assertEquals(reference.keySet(), mix.keySet());
                for (var kind : reference.keySet()) assertEquals(reference.get(kind) * zone.total(), mix.get(kind) * 4000,
                        "Every geographic zone must have the same type proportions");
            }
        }
        assertEquals(39, layout.bays().stream().map(b -> b.group().groupId()).distinct().count());
    }
    @Test void concurrentAdmissionsRemainUniqueAndStatisticsCountAllBays() throws Exception {
        long begin = System.nanoTime();
        List<EntryResult> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(16)) {
            List<Callable<EntryResult>> tasks = new ArrayList<>();
            for (int i = 0; i < 1000; i++) { int index = i; tasks.add(() -> core.enter(request(index))); }
            for (var task : pool.invokeAll(tasks)) results.add(task.get());
        }
        long admittedMs = elapsed(begin);
        assertEquals(1000, results.stream().map(EntryResult::spaceId).distinct().count());
        var dashboard = core.dashboard();
        assertEquals(1000, dashboard.activeSessions().size());
        assertEquals(1000, dashboard.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.RESERVED).count());
        assertEquals(9000, dashboard.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.FREE).count());
        Map<String, Integer> reserved = Map.of("A", 334, "B", 333, "C", 333);
        core.getZoneCapacity().forEach(zone -> assertEquals(reserved.get(zone.zoneId()), zone.reserved()));
        time.set(START.plusSeconds(120));
        begin = System.nanoTime();
        var history = core.statistics(START, time.get(), Duration.ofSeconds(1));
        assertEquals(120, history.occupancy().size());
        assertTrue(history.occupancy().stream().allMatch(p -> p.total() == 10000 && p.reserved() == 1000 && p.occupied() == 0));
        for (String zone : List.of("A", "B", "C")) {
            var scoped = core.statisticsForZone(zone, START, time.get(), Duration.ofSeconds(10));
            assertTrue(scoped.occupancy().stream().allMatch(p -> p.total() == (zone.equals("A") ? 4000 : 3000)
                    && p.reserved() == reserved.get(zone)));
        }
        System.out.printf(Locale.ROOT, "SCALE Core: 10000 bays, 1000 admissions/16 workers=%d ms; history queries=%d ms%n", admittedMs, elapsed(begin));
    }
    @Test void movementPaymentAndDisabledBaysRemainIndependentAtScale() {
        var a = core.enter(request(0)); var b = core.enter(request(1)); var c = core.enter(request(2));
        for (var entry : List.of(a, b, c)) register(entry);
        time.set(START.plusSeconds(30));
        for (var entry : List.of(a, b, c)) core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED));
        time.set(time.get().plusSeconds(3600)); core.onDeviceEvent(event(b, DeviceEventType.SPACE_LEFT));
        var balance = visit(b).amountDue(); assertEquals(0, new java.math.BigDecimal("4.00").compareTo(balance));
        core.pay(new PaymentRequest(UUID.randomUUID(), b.sessionId(), balance, visit(b).currency(), PaymentMethod.CARD));
        core.setSpaceOperation("C-MOTO-060", OperationalStatus.DISABLED);
        var snapshot = core.dashboard();
        assertEquals(10_000, snapshot.spaces().size());
        assertEquals(2, snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.OCCUPIED).count());
        assertEquals(9997, snapshot.spaces().stream().filter(s -> s.occupancy() == OccupancyStatus.FREE && s.operation() == OperationalStatus.ENABLED).count());
        assertEquals(SessionStatus.AWAITING_EXIT, visit(b).status()); assertEquals(0, visit(b).amountDue().signum());
        assertEquals(OccupancyStatus.FREE, bay(b).occupancy());
        assertEquals(1, core.getPayments(b.sessionId()).size());
    }
    static long elapsed(long begin) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin); }
}
