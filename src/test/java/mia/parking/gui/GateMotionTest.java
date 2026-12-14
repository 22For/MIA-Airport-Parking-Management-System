/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.dto.SessionView;
import mia.parking.simulation.JourneyTrace.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GateMotionTest {
    private final UUID id = UUID.randomUUID();
    private final SessionView visit = new SessionView(id, "FLOW", "B1", SessionStatus.ASSIGNED,
            Instant.EPOCH, Instant.EPOCH.plusSeconds(30), null, null, null, null,
            BigDecimal.ZERO, Currency.getInstance("USD"));
    private final GateMotion motion = new GateMotion();

    @Test void confirmedCrossingsHaveVisibleGatesAndExpireWithoutChangingActiveCounts() {
        var steps = new ArrayList<Step>();
        steps.add(new Step(Instant.EPOCH, Stage.CROSSING, "in"));
        motion.rows(List.of(visit), key -> steps, Map.of(id, VehicleKind.MOTORCYCLE), 0);
        assertEquals(0, motion.frame(id, 0).lift());
        assertEquals(1, motion.frame(id, 2300).lift());
        assertEquals(.5, motion.frame(id, 2300).progress(), .001);
        assertEquals(0, motion.frame(id, 3500).lift());
        assertNull(motion.frame(id, 4200));
        steps.add(new Step(Instant.EPOCH, Stage.PASSED, "out"));
        List<SessionView> active = List.of();
        assertEquals(1, motion.rows(active, key -> steps, Map.of(), 5000).size());
        assertTrue(active.isEmpty());
        assertTrue(motion.frame(id, 7300).exit());
        assertEquals(1, motion.frame(id, 7300).lift());
        assertEquals(VehicleKind.MOTORCYCLE, motion.kind(id, VehicleKind.CAR));
        assertEquals(0, motion.frame(id, 8500).lift());
        assertTrue(motion.rows(active, key -> steps, Map.of(), 9200).isEmpty());
        assertNull(motion.frame(id, 9300));
    }

    @Test void missingOrBlockedPassageNeverShowsSuccessfulExit() {
        var evidence = List.of(new Step(Instant.EPOCH, Stage.EXIT, "blocked"));
        motion.rows(List.of(visit), key -> evidence, Map.of(), 0);
        assertTrue(motion.rows(List.of(), key -> evidence, Map.of(), 10).isEmpty());
        assertNull(motion.frame(id, 20));
    }

    @Test void isolatedShowcaseSeedsOnlyTheDemoAndChargesThroughCore() throws Exception {
        try (var app = MemberShowcase.open()) {
            assertEquals(5, app.traffic.plannedVehicles());
            for (var category : MemberCategory.values()) {
                var member = app.core.findMember("DEMO-" + category).orElseThrow();
                assertEquals(category, member.category());
                if (category == MemberCategory.PROFESSIONAL_TRANSPORT)
                    assertTrue(member.monthlyEnd().isAfter(app.clock.instant()));
            }
            assertEquals(0, MemberShowcase.fees(app.core, app.clock.instant()).getRowCount());
        }
    }
}
