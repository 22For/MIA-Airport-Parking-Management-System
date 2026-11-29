/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.gui.ParkingViewListener;
import mia.parking.service.ParkingException;

class PricingIntegrationTest {
    private static final Path STANDARD = Path.of("files/config/pricing-standard.json");
    private static final Path FLEXIBLE = Path.of("files/config/pricing-flexible.json");
    private final AtomicReference<Instant> time = new AtomicReference<>(Instant.EPOCH);
    private final Clock clock = testClock(ZoneOffset.UTC);

    private Clock testClock(ZoneId zone) {
        return new Clock() {
            @Override public ZoneId getZone() { return zone; }
            @Override public Clock withZone(ZoneId newZone) { return testClock(Objects.requireNonNull(newZone)); }
            @Override public Instant instant() { return time.get(); }
        };
    }

    private EntryParkingService core(Path pricing) throws Exception {
        return new EntryParkingService(AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")),
                clock, PricingConfig.load(pricing), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }

    private EntryRequest request(String option, Duration duration) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("PRICE-TEST", "US"), "TEST101", new Hall("H1"),
                "Test Air", duration, null, false, false, option);
    }

    private DeviceEvent event(EntryResult entry, DeviceEventType type, Instant observed) {
        return new DeviceEvent(UUID.randomUUID(), "sensor-" + entry.spaceId(), type, observed,
                entry.sessionId(), entry.spaceId(), null, null);
    }

    private Instant arrive(EntryParkingService core, EntryResult entry) {
        core.reportDeviceStatus(new DeviceView("sensor-" + entry.spaceId(), DeviceView.DeviceType.SPACE_SENSOR,
                entry.spaceId(), DeviceView.Status.ONLINE, null, null));
        time.updateAndGet(t -> t.plusSeconds(300));
        core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED, time.get()));
        return time.get();
    }

    private static void money(String expected, SessionView session) {
        assertEquals(new BigDecimal(expected), session.amountDue());
        assertEquals(Currency.getInstance("EUR"), session.currency());
    }

    @ParameterizedTest
    @CsvSource({"PT0S,7.00", "PT1H,7.00", "PT2H,7.00", "PT2H0.000000001S,11.00",
            "PT3H,11.00", "PT3H0.000000001S,15.00", "PT3H1M,15.00"})
    void quotesExactStartedHourBoundaries(String elapsed, String expected) throws Exception {
        var core = core(STANDARD);
        var entry = core.enter(request("H2", null));
        money("0.00", core.findSession(entry.sessionId()).orElseThrow());
        Instant parkedAt = arrive(core, entry);
        time.set(parkedAt.plus(Duration.parse(elapsed)));
        money(expected, core.findSession(entry.sessionId()).orElseThrow());
        money(expected, core.dashboard().activeSessions().get(0));
    }

    @Test void theSameProgramUsesBothExternalConfigurationsForDifferentActualCharges() throws Exception {
        for (Path prices : List.of(STANDARD, FLEXIBLE)) {
            time.set(Instant.EPOCH);
            var core = core(prices);
            var catalog = core.pricingCatalog().orElseThrow();
            var selected = catalog.options().stream().filter(o -> o.id().equals(catalog.defaultOptionId())).findFirst().orElseThrow();
            var entry = core.enter(request(null, null));
            assertEquals(selected.duration(), entry.resolvedDuration());
            Instant parkedAt = arrive(core, entry);
            time.set(parkedAt.plus(Duration.ofHours(3)).plusSeconds(60));
            core.onDeviceEvent(event(entry, DeviceEventType.SPACE_LEFT, time.get()));
            money(prices.equals(STANDARD) ? "15.00" : "12.00", core.findSession(entry.sessionId()).orElseThrow());
        }
    }

    @Test void actualObservationTimesStopBillingAndTheDepartureCallbackContainsTheFinalQuote() throws Exception {
        var core = core(STANDARD);
        var entry = core.enter(request(null, null));
        Instant parkedAt = arrive(core, entry);
        Instant leftAt = parkedAt.plus(Duration.ofHours(2));
        time.set(leftAt.plus(Duration.ofHours(1))); // Device report arrives late.
        List<DashboardView> notifications = new ArrayList<>();
        core.subscribe(new ParkingViewListener() {
            @Override public void onDashboardChanged(DashboardView snapshot) { notifications.add(snapshot); }
            @Override public void onError(ErrorCode code, String message) { fail(message); }
        });
        var departure = event(entry, DeviceEventType.SPACE_LEFT, leftAt);
        core.onDeviceEvent(departure);
        core.onDeviceEvent(departure);
        assertEquals(1, notifications.size());
        var waiting = notifications.get(0).activeSessions().get(0);
        money("7.00", waiting);
        assertEquals(SessionStatus.AWAITING_EXIT, waiting.status());
        assertEquals(leftAt, waiting.leaveSpaceTime());
        assertNull(waiting.exitTime());
        assertTrue(notifications.get(0).spaces().stream().allMatch(s -> s.occupancy() == OccupancyStatus.FREE));
        time.set(leftAt.plus(Duration.ofDays(2)));
        money("7.00", core.findSession(entry.sessionId()).orElseThrow());
    }

    @Test void explicitIdAndLegacyDurationBothResolveTheIntendedPackage() throws Exception {
        var core = core(STANDARD);
        var explicit = core.enter(request("H1", null));
        assertEquals(Duration.ofHours(1), explicit.resolvedDuration());
        Instant parkedAt = arrive(core, explicit);
        time.set(parkedAt.plus(Duration.ofHours(2)));
        money("8.00", core.findSession(explicit.sessionId()).orElseThrow());
        var oldRequest = new EntryRequest(UUID.randomUUID(), new Vehicle("LEGACY", "US"), "T2", new Hall("H1"),
                "Air", Duration.ofHours(4), null, false, false);
        assertEquals(Duration.ofHours(4), core.enter(oldRequest).resolvedDuration());
        assertThrows(UnsupportedOperationException.class, () -> core.pricingCatalog().orElseThrow().options().clear());
    }

    @Test void invalidSelectionNeverReservesABayAndRequestReplayIncludesTheOptionId() throws Exception {
        var core = core(STANDARD);
        var before = core.dashboard();
        for (var invalid : List.of(request("UNKNOWN", null), request("H1", Duration.ofHours(2)),
                request(null, Duration.ofMinutes(37)))) {
            assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ParkingException.class, () -> core.enter(invalid)).code());
            assertEquals(before, core.dashboard());
        }
        var request = request("H1", null);
        var entry = core.enter(request);
        assertEquals(entry, core.enter(request));
        var conflictingReplay = new EntryRequest(request.requestId(), request.vehicle(), request.flightNumber(), request.hall(),
                request.airline(), null, null, false, false, "H2");
        assertEquals(ErrorCode.DUPLICATE_CONFLICT,
                assertThrows(ParkingException.class, () -> core.enter(conflictingReplay)).code());
        assertEquals(1, core.dashboard().activeSessions().size());
    }

    @Test void ambiguousLegacyDurationRequiresAnExplicitId(@TempDir Path temp) throws Exception {
        ObjectMapper json = new ObjectMapper();
        ObjectNode root = (ObjectNode) json.readTree(STANDARD.toFile());
        root.withArray("durationOptions").addObject().put("id", "OTHER_TWO_HOURS")
                .put("unit", "HOUR").put("quantity", 2).put("price", 99);
        var core = core(Files.writeString(temp.resolve("ambiguous.json"), root.toString()));
        assertThrows(ParkingException.class, () -> core.enter(request(null, Duration.ofHours(2))));
        assertTrue(core.dashboard().activeSessions().isEmpty());
        var entry = core.enter(request("OTHER_TWO_HOURS", Duration.ofHours(2)));
        arrive(core, entry);
        money("99.00", core.findSession(entry.sessionId()).orElseThrow());
    }

    @Test void editingAndReloadingTheFileDoesNotRepriceAnExistingVisit(@TempDir Path temp) throws Exception {
        Path path = Files.writeString(temp.resolve("prices.json"), Files.readString(STANDARD));
        var existing = core(path);
        var entry = existing.enter(request(null, null));
        arrive(existing, entry);
        ObjectMapper json = new ObjectMapper();
        ObjectNode root = (ObjectNode) json.readTree(path.toFile());
        ((ObjectNode) root.at("/durationOptions/1")).put("price", 107);
        Files.writeString(path, root.toString());
        var restarted = core(path);
        assertEquals(new BigDecimal("107.00"), restarted.pricingCatalog().orElseThrow().options().get(1).price());
        money("7.00", existing.findSession(entry.sessionId()).orElseThrow());
    }

    @Test void membershipMustNotSilentlyReceiveVisitorPricing() throws Exception {
        var core = core(STANDARD);
        var request = new EntryRequest(UUID.randomUUID(), new Vehicle("MEMBER", "US"), "T1", new Hall("H1"),
                "Air", null, "MEMBER-123", false, false, "H2");
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ParkingException.class, () -> core.enter(request)).code());
        assertTrue(core.dashboard().activeSessions().isEmpty());
        assertTrue(core.dashboard().spaces().stream().allMatch(s -> s.occupancy() == OccupancyStatus.FREE));
    }

    @Test void legacyServiceCannotSilentlyIgnoreAnExplicitTariffSelection() throws Exception {
        var core = new EntryParkingService(AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")),
                clock, Duration.ofHours(2), Duration.ofMinutes(10), Currency.getInstance("EUR"), Optional.empty());
        assertTrue(core.pricingCatalog().isEmpty());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ParkingException.class, () -> core.enter(request("H2", null))).code());
        assertTrue(core.dashboard().activeSessions().isEmpty());
    }

    @Test void aClockBeforeTheParkingStartCannotProduceANegativeOrInventedQuote() throws Exception {
        var core = core(STANDARD);
        var entry = core.enter(request(null, null));
        Instant parkedAt = arrive(core, entry);
        time.set(parkedAt.minusNanos(1));
        assertThrows(IllegalArgumentException.class, () -> core.findSession(entry.sessionId()));
    }
}
