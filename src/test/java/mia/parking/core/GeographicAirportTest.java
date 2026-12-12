/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Requirement checks for geographical areas, independent from the legacy policy test layout. */
class GeographicAirportTest extends OperationsFixture {
    private AirportLayout layout;
    @BeforeEach void prepare() throws Exception {
        time.set(Instant.parse("2026-12-11T05:00:00Z"));
        layout = AirportLayout.load(Path.of("files/config/airport-geographic.json"));
        resetCore();
    }
    private void resetCore() throws Exception {
        core = new EntryParkingService(layout, clock, PricingConfig.load(Path.of("files/config/pricing-operations.json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }
    private EntryRequest arrival(String hall, String flight, String member, VehicleKind kind,
            boolean accessible, boolean charging, String tariff) {
        return new EntryRequest(UUID.randomUUID(), new Vehicle("GEO-" + UUID.randomUUID(), "US", kind),
                flight, hall == null ? null : new Hall(hall), null, null, member, charging, accessible, tariff, "IN");
    }
    private String zone(EntryResult result) { return bay(result).zone(); }

    @Test void everyGeographicZoneHasTheSameMixtureAndIndependentBayIds() throws Exception {
        assertEquals(96, layout.bays().size());
        assertEquals(96, layout.bays().stream().map(b -> b.space().spaceId()).distinct().count());
        assertEquals(List.of("H1", "H2", "H3", "H4", "H5", "H6"), layout.halls().stream().map(Hall::id).toList());
        record Kind(BayUse use, Set<VehicleKind> vehicles, boolean accessible, boolean charging) {}
        Map<Kind, Integer> expected = null;
        for (var zone : layout.zones()) {
            Map<Kind, Integer> mix = new HashMap<>();
            for (var bay : layout.bays().stream().filter(b -> b.space().zone().equals(zone.zoneId())).toList()) {
                var group = bay.group();
                var rule = layout.operations().rule(group.groupId());
                mix.merge(new Kind(rule.use(), rule.vehicles(), group.accessible(), group.chargingAvailable()), 1, Integer::sum);
            }
            assertEquals(32, mix.values().stream().mapToInt(Integer::intValue).sum());
            assertEquals(Set.of(BayUse.GENERAL, BayUse.AIRPORT_EMPLOYEE, BayUse.AIRLINE_STAFF, BayUse.LONG_STAY),
                    mix.keySet().stream().map(Kind::use).collect(java.util.stream.Collectors.toSet()));
            assertTrue(mix.keySet().stream().anyMatch(k -> k.vehicles().equals(Set.of(VehicleKind.MOTORCYCLE))));
            if (expected == null) expected = mix; else assertEquals(expected, mix, "Every zone needs the same category proportions");
        }
        assertEquals(layout.zones(), AirportLayout.fromJson(layout.toJson()).zones());
    }

    @ParameterizedTest @ValueSource(strings = {"H1", "H2", "H3", "H4", "H5", "H6"})
    void destinationHallSelectsTheNearestEligibleArea(String hall) {
        var result = core.enter(arrival(hall, null, null, VehicleKind.CAR, false, false, "H2"));
        assertEquals(hall.compareTo("H3") < 0 ? "A" : hall.compareTo("H5") < 0 ? "B" : "C", zone(result));
    }
    @Test void anEarlyFlightUsesFartherBaysInsideItsNearestArea() {
        var result = core.enter(arrival(null, "MIA102", null, VehicleKind.CAR, false, false, "H2"));
        assertEquals("A", zone(result));
        assertEquals("FAR", bay(result).groupId());
    }
    @Test void aLongStayUsesTheLongStaySectionOfItsNearestEligibleArea() {
        var result = core.enter(arrival("H5", null, null, VehicleKind.CAR, false, false, "WEEK_1"));
        assertEquals("C", zone(result));
        assertEquals(BayUse.LONG_STAY, layout.operations().rule(bay(result).groupId()).use());
    }
    @Test void simultaneousAdmissionsDisperseWithinTheAreaBeforeMovingToAnotherZone() {
        Set<String> bays = new HashSet<>(), groups = new HashSet<>();
        for (int i = 0; i < 3; i++) {
            var result = core.enter(arrival("H1", null, null, VehicleKind.CAR, false, false, "H2"));
            assertEquals("A", zone(result)); bays.add(result.spaceId()); groups.add(bay(result).groupId());
        }
        assertEquals(3, bays.size()); assertEquals(Set.of("NEAR", "FAR"), groups);
    }
    @Test void imminentDeparturesSpreadAcrossTheClosestGroup() throws Exception {
        layout = AirportLayout.load(Path.of("files/config/airport-10000.json"));
        resetCore();
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String id = core.enter(arrival(null, "MIA101", null, VehicleKind.CAR, false, false, "H2")).spaceId();
            assertTrue(id.startsWith("NEAR-"));
            positions.add(Integer.parseInt(id.substring(5)));
        }
        Collections.sort(positions);
        for (int i = 1; i < positions.size(); i++) assertTrue(positions.get(i) - positions.get(i - 1) >= 190);
    }

    @Test void unavailableNearbyAreaFallsBackToTheNextEligibleZone() {
        core.dashboard().spaces().stream().filter(s -> s.zone().equals("A"))
                .forEach(s -> core.setSpaceOperation(s.spaceId(), OperationalStatus.DISABLED));
        assertEquals("B", zone(core.enter(arrival("H1", null, null, VehicleKind.CAR, false, false, "H2"))));
    }
    @Test void eachAreaCanServeEmployeesAirlinesCommercialAndAccessibleVehicles() throws Exception {
        for (String hall : List.of("H1", "H3", "H5")) {
            resetCore();
            core.updateMember(create("EMP-GEO", MemberCategory.AIRPORT_EMPLOYEE));
            core.updateMember(create("AIR-GEO", MemberCategory.AIRLINE_STAFF));
            String expected = hall.equals("H1") ? "A" : hall.equals("H3") ? "B" : "C";
            var employee = core.enter(arrival(hall, null, "EMP-GEO", VehicleKind.CAR, false, true, "H2"));
            var airline = core.enter(arrival(hall, null, "AIR-GEO", VehicleKind.CAR, true, true, "H2"));
            var commercial = core.enter(arrival(hall, null, null, VehicleKind.COMMERCIAL, false, true, "H2"));
            var motorcycle = core.enter(arrival(hall, null, null, VehicleKind.MOTORCYCLE, true, true, "H2"));
            for (var result : List.of(employee, airline, commercial, motorcycle)) assertEquals(expected, zone(result));
            assertEquals(BayUse.AIRPORT_EMPLOYEE, layout.operations().rule(bay(employee).groupId()).use());
            assertEquals(BayUse.AIRLINE_STAFF, layout.operations().rule(bay(airline).groupId()).use());
            assertTrue(bay(airline).accessible()); assertTrue(bay(motorcycle).accessible());
            assertEquals(Set.of(VehicleKind.COMMERCIAL), layout.operations().rule(bay(commercial).groupId()).vehicles());
        }
    }
}
