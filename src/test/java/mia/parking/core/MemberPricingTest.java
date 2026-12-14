/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.pricing.*;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class MemberPricingTest {
    static final Instant START = Instant.parse("2026-11-29T08:00:00Z");
    final AtomicReference<Instant> time = new AtomicReference<>(START);
    final Clock clock = new Clock() {
        @Override public Instant instant() { return time.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    };
    MemberDirectory directory() throws Exception { return MemberDirectory.load(Path.of("files/config/members-demo.json"), clock); }
    EntryParkingService core(String scheme, MembershipService members) throws Exception {
        return new EntryParkingService(AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")), clock,
                PricingConfig.load(Path.of("files/config/pricing-" + scheme + "-v2.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.of(members));
    }
    EntryRequest request(String member, String option) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("MEMBER-TEST", "US"), "M1", new Hall("H1"),
                "Demo Air", null, member, false, false, option);
    }
    EntryResult parked(EntryParkingService core, String member, String option) {
        var entry = core.enter(request(member, option));
        core.reportDeviceStatus(new DeviceView("sensor-" + entry.spaceId(), DeviceView.DeviceType.SPACE_SENSOR,
                entry.spaceId(), DeviceView.Status.ONLINE, clock.instant(), null));
        time.set(time.get().plusSeconds(300)); signal(core, entry, DeviceEventType.SPACE_ARRIVED); return entry;
    }
    void signal(EntryParkingService core, EntryResult entry, DeviceEventType type) {
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "sensor-" + entry.spaceId(), type, clock.instant(),
                entry.sessionId(), entry.spaceId(), null, null));
    }
    ChargeBreakdown charge(EntryParkingService core, String member, String option, Duration duration) {
        var entry = parked(core, member, option); time.set(time.get().plus(duration)); signal(core, entry, DeviceEventType.SPACE_LEFT);
        var details = core.chargeDetails(entry.sessionId());
        assertEquals(details.total(), core.findSession(entry.sessionId()).orElseThrow().amountDue());
        time.set(time.get().plus(Duration.ofMinutes(20)));
        assertEquals(details, core.chargeDetails(entry.sessionId())); return details;
    }

    @Test void arrivalBandsAreHalfOpenAndAppliedBeforeDiscounts() throws Exception {
        var config = PricingConfig.load(Path.of("files/config/pricing-vehicle-utc.json"));
        assertEquals(0, BigDecimal.ONE.compareTo(config.parkingFactor(VehicleKind.CAR, START.plusSeconds(7200))));
        assertEquals(0, new BigDecimal("0.75").compareTo(config.parkingFactor(VehicleKind.MOTORCYCLE, START)));
        assertEquals(0, new BigDecimal("1.25").compareTo(config.parkingFactor(VehicleKind.COMMERCIAL, START)));
        var core = new EntryParkingService(AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")),
                clock, config, Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.of(directory()));
        var entry = parked(core, "DEMO-SUBSCRIBER", "H1");
        time.set(time.get().plusSeconds(1800));
        signal(core, entry, DeviceEventType.SPACE_LEFT);
        assertEquals(new BigDecimal("3.52"), core.chargeDetails(entry.sessionId()).total());
        var json = java.nio.file.Files.readString(Path.of("files/config/pricing-vehicle-utc.json"));
        assertThrows(IllegalArgumentException.class, () -> PricingConfig.fromJson(json.replace("MOTORCYCLE", "CAR")));
    }

    @ParameterizedTest @CsvSource({"PT0S,4", "PT1H,4", "PT1H0.000000001S,7", "PT2H,7", "PT3H1M,12",
            "PT23H59M,25", "PT24H,25", "PT24H0.000000001S,29", "PT48H,45", "PT72H,60", "PT96H,85",
            "PT120H,105", "PT144H,120", "PT168H,100", "PT192H,125", "PT384H,245", "PT385H,249"})
    void elapsedRateBoundariesAndExactDayCombinations(String elapsed, String expected) throws Exception {
        var rates = PricingConfig.load(Path.of("files/config/pricing-standard-v2.json")).rates();
        assertEquals(0, new BigDecimal(expected).compareTo(rates.charge(Duration.parse(elapsed))));
    }

    @ParameterizedTest @CsvSource({"DEMO-SUBSCRIBER,PT2H,DAY_1,5.60", "DEMO-AIRPORT_EMPLOYEE,PT2H,DAY_1,3.50",
            "DEMO-AIRLINE_STAFF,PT2H,DAY_1,3.50", "DEMO-AIRPORT_EMPLOYEE,PT23H59M,DAY_1,12.50",
            "DEMO-AIRPORT_EMPLOYEE,PT24H,DAY_1,25.00", "DEMO-AIRLINE_STAFF,PT24H,DAY_1,12.50",
            "DEMO-SUBSCRIBER,PT384H,DAYS_16,196.00", "DEMO-AIRLINE_STAFF,PT384H,DAYS_16,122.50"})
    void officialDiscountsUseTheActualParkingDuration(String member, String elapsed, String plan, String expected) throws Exception {
        var details = charge(core("standard", directory()), member, plan, Duration.parse(elapsed));
        assertEquals(new BigDecimal(expected), details.total()); assertEquals(new BigDecimal("0.00"), details.overtimePenalty());
    }

    @ParameterizedTest @CsvSource({"standard,H2,7.00,5.60", "flexible,H3,9.00,7.20"})
    void switchingV2FilesChangesBothVisitorAndMemberCharges(String scheme, String option, String full, String reduced) throws Exception {
        assertEquals(new BigDecimal(full), charge(core(scheme, directory()), null, option, Duration.ofHours(2)).total());
        time.set(START);
        assertEquals(new BigDecimal(reduced), charge(core(scheme, directory()), "DEMO-SUBSCRIBER", option, Duration.ofHours(2)).total());
    }

    @Test void overtimeIsAddedAfterTheDiscountAndNeverDiscounted() throws Exception {
        var d = charge(core("standard", directory()), "DEMO-SUBSCRIBER", "H2", Duration.ofHours(3).plusMinutes(1));
        assertEquals(new BigDecimal("12.00"), d.parkingFee()); assertEquals(new BigDecimal("2.40"), d.discount());
        assertEquals(new BigDecimal("8.00"), d.overtimePenalty()); assertEquals(new BigDecimal("17.60"), d.total());
        assertEquals(List.of("PLANNED_DURATION_EXCEEDED"), d.notices());
    }

    @Test void monthlyCoverageIncludesExactly24HoursAndFallsBackForOneNanosecondMore() throws Exception {
        var covered = charge(core("standard", directory()), "DEMO-PROFESSIONAL_TRANSPORT", "DAY_1", Duration.ofHours(24));
        assertEquals(new BigDecimal("25.00"), covered.monthlyCoverage()); assertEquals(new BigDecimal("0.00"), covered.total());
        time.set(START);
        var exceeded = charge(core("standard", directory()), "DEMO-PROFESSIONAL_TRANSPORT", "DAY_1", Duration.ofHours(24).plusNanos(1));
        assertEquals(new BigDecimal("0.00"), exceeded.monthlyCoverage()); assertEquals(new BigDecimal("33.00"), exceeded.total());
        assertTrue(exceeded.notices().contains("MONTHLY_VISIT_LIMIT_EXCEEDED"));
    }

    @Test void monthlyPeriodEndIsExclusiveAndDoesNotDependOnExitTravel() throws Exception {
        time.set(Instant.parse("2026-11-30T11:55:00Z"));
        var exactEnd = charge(core("standard", directory()), "DEMO-PROFESSIONAL_TRANSPORT", "HALF_DAY", Duration.ofHours(12));
        assertEquals(new BigDecimal("18.00"), exactEnd.total()); assertTrue(exactEnd.notices().contains("MONTHLY_PERIOD_EXCEEDED"));
        time.set(Instant.parse("2026-11-30T11:55:00Z"));
        var beforeEnd = charge(core("standard", directory()), "DEMO-PROFESSIONAL_TRANSPORT", "HALF_DAY", Duration.ofHours(12).minusNanos(1));
        assertEquals(new BigDecimal("0.00"), beforeEnd.total()); // Later travel crosses expiry, but parking was covered.
    }

    @Test void unknownOrExpiredMembershipCannotReserveABay() throws Exception {
        var core = core("standard", directory());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ParkingException.class, () -> core.enter(request("UNKNOWN", "H2"))).code());
        time.set(Instant.parse("2026-12-01T00:00:00Z"));
        assertThrows(ParkingException.class, () -> core.enter(request("DEMO-PROFESSIONAL_TRANSPORT", "H2")));
        assertTrue(core.dashboard().activeSessions().isEmpty());
        assertTrue(core.dashboard().spaces().stream().allMatch(b -> b.occupancy() == OccupancyStatus.FREE));
    }

    @Test void aLegacyMembershipProviderDoesNotAccidentallyGrantADiscount() throws Exception {
        MembershipService legacy = new MembershipService() {
            @Override public Optional<RegisteredUser> findRegisteredUser(String number) { return Optional.empty(); }
            @Override public boolean isValid(String number) { return true; }
        };
        var core = core("standard", legacy);
        assertThrows(ParkingException.class, () -> core.enter(request("ANY", "H2")));
        assertTrue(core.dashboard().activeSessions().isEmpty());
    }

    @Test void aVisitKeepsItsVerifiedEntryEligibilityIfTheProviderLaterChanges() throws Exception {
        var initial = directory().findEligibility("DEMO-SUBSCRIBER", START).orElseThrow();
        AtomicReference<MembershipEligibility> current = new AtomicReference<>(initial);
        MembershipService provider = new MembershipService() {
            @Override public Optional<MembershipEligibility> findEligibility(String number, Instant at) { return Optional.of(current.get()); }
            @Override public Optional<RegisteredUser> findRegisteredUser(String number) { return Optional.of(new RegisteredUser(initial.userId(), "Demo", number)); }
            @Override public boolean isValid(String number) { return true; }
        };
        var core = core("standard", provider); var entry = parked(core, "DEMO-SUBSCRIBER", "H2");
        current.set(new MembershipEligibility(initial.userId(), initial.membershipNumber(), MemberCategory.AIRPORT_EMPLOYEE,
                initial.validFrom(), initial.validUntil(), null));
        time.set(time.get().plus(Duration.ofHours(2))); signal(core, entry, DeviceEventType.SPACE_LEFT);
        assertEquals(new BigDecimal("5.60"), core.findSession(entry.sessionId()).orElseThrow().amountDue());
    }

    @Test void membershipCanBeVerifiedWithoutManufacturingARegisteredUser() throws Exception {
        var eligibility = new MembershipEligibility(null, "BADGE", MemberCategory.AIRLINE_STAFF, START, START.plusSeconds(86400), null);
        var core = core("standard", new MemberDirectory(List.of(new MemberDirectory.Profile(null, eligibility)), clock));
        assertEquals(new BigDecimal("3.50"), charge(core, "BADGE", "H2", Duration.ofHours(2)).total());
    }
}
