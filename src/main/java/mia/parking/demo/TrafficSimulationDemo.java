/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import mia.parking.simulation.TrafficPlayback;

/** Command-line entry point for the standalone traffic scenario. */
public final class TrafficSimulationDemo {
    private TrafficSimulationDemo() {}

    public static void main(String[] args) throws Exception {
        TrafficPlayback.main(args);
    }
}
