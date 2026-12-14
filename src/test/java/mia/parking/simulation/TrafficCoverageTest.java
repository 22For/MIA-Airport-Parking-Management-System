/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.nio.file.Path;
import java.time.Duration;
import mia.parking.core.EntryParkingService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrafficCoverageTest {
    private static final Path ROOT = Path.of("files/config");

    @Test void fullNeedsMatrixAndRejectedPairs() throws Exception {
        var plan = TrafficScenario.load(ROOT.resolve("traffic-needs.json"));
        assertEquals(60, plan.flows().stream().map(f -> f.vehicleKind() + "/" + f.membershipNumber()
                + "/" + f.chargingRequired() + "/" + f.accessibilityRequired()).distinct().count());
        var evidence = check(plan, 52, 8);
        assertEquals(8, evidence.attempts().stream().filter(a -> a.id() == null
                && a.refusal().contains("NO_SPACE_AVAILABLE")).count());
    }

    @Test void focusedPlansKeepEvidence() throws Exception {
        check(TrafficScenario.load(ROOT.resolve("traffic-journey.json")), 1, 0);
        check(TrafficScenario.load(ROOT.resolve("traffic-limits.json")), 2, 0);
        check(TrafficScenario.load(ROOT.resolve("traffic-routing.json")), 4, 2);
        var faults = check(TrafficScenario.load(ROOT.resolve("traffic-faults.json")), 1, 0);
        assertEquals(5, faults.devices().size());
        assertTrue(faults.devices().getLast().contains("re-enabled"));
    }

    private TrafficSimulationRuntime.RunEvidence check(TrafficScenario scenario, int closed, int refused) throws Exception {
        var clock = new OperationsDemoClock();
        var core = EntryParkingService.fromSnapshot(InitialOperations.load(ROOT, clock.instant(), "empty").snapshot(), clock);
        try (var traffic = new TrafficRun(core, clock, scenario, text -> {}, () -> false)) {
            traffic.resetResults();
            traffic.start("");
            new TrafficTimeline(clock, 0, traffic.schedule()).play(core::checkTimeouts,
                    Duration.ofSeconds(scenario.selfTestIntervalSeconds()), traffic::runSelfTests);
            traffic.finishEvidence();
            var evidence = traffic.evidence();
            assertEquals(scenario.flows().size(), evidence.attempts().size());
            assertEquals(closed, traffic.results().closed());
            assertEquals(refused, traffic.results().refused());
            traffic.resetResults();
            assertTrue(traffic.evidence().attempts().isEmpty());
            assertTrue(traffic.evidence().devices().isEmpty());
            return evidence;
        }
    }
}
