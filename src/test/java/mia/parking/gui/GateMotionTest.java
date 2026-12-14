/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.time.Instant;
import mia.parking.simulation.JourneyTrace.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GateMotionTest {
    @Test void onlyOpenGatesWithScheduledPassageAnimate() {
        for (var stage : new Stage[]{Stage.OPEN, Stage.EXIT_OPEN}) {
            var step = new Step(Instant.EPOCH, stage, "open", Instant.EPOCH.plusSeconds(4));
            assertEquals(0, GateMotion.frame(step, Instant.EPOCH).lift());
            assertEquals(1, GateMotion.frame(step, Instant.EPOCH.plusSeconds(1)).lift());
            var halfway = GateMotion.frame(step, Instant.EPOCH.plusMillis(2500));
            assertEquals(.5, halfway.progress(), .001);
            assertEquals(stage == Stage.EXIT_OPEN, halfway.exit());
            assertEquals(1, GateMotion.frame(step, Instant.EPOCH.plusSeconds(4)).progress());
        }
        assertNull(GateMotion.frame(new Step(Instant.EPOCH, Stage.EXIT, "blocked"), Instant.EPOCH));
        assertNull(GateMotion.frame(new Step(Instant.EPOCH, Stage.PASSED, "closed"), Instant.EPOCH));
    }

    @Test void nonzeroOccupancyIsVisibleEvenAtAirportScale() {
        assertEquals("0", DashboardFrame.occupancyPercent(0, 10000));
        assertEquals("0.01", DashboardFrame.occupancyPercent(1, 10000));
        assertEquals("0.20", DashboardFrame.occupancyPercent(20, 10000));
        assertEquals("90", DashboardFrame.occupancyPercent(9, 10));
    }
}
