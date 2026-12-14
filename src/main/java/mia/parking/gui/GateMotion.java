/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.time.Instant;
import mia.parking.simulation.JourneyTrace;
import mia.parking.simulation.JourneyTrace.Stage;

/** A live lane samples the same simulation clock as the device worker. */
final class GateMotion {
    private GateMotion() {}
    record Frame(boolean exit, double lift, double progress, String caption) {}

    static Frame frame(JourneyTrace.Step step, Instant now) {
        if (step == null || step.expectedArrival() == null || !step.expectedArrival().isAfter(step.time())
                || step.stage() != Stage.OPEN && step.stage() != Stage.EXIT_OPEN) return null;
        boolean exit = step.stage() == Stage.EXIT_OPEN;
        double elapsed = JourneyTrace.progress(step, now);
        // Opening occupies the first quarter of the configured crossing. The sensor closes the gate.
        double lift = Math.min(1, 4 * elapsed);
        double progress = Math.clamp((elapsed - .25) / .75, 0, 1);
        return new Frame(exit, lift, progress, (exit ? "OUT · " : "IN · ")
                + (lift < 1 ? "Opening" : "Crossing") + " · " + Math.round(elapsed * 100) + "%");
    }
}
