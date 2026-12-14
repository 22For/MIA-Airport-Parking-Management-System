/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.SessionStatus;

/** Standalone driver for testing the scenario against a clock that the driver advances. */
public final class TrafficPlayback {
    private TrafficPlayback() {}

    /** Standard airport, isolated clock. Never advance an active operator's deployment. */
    public static <T> T compareDurations(Path config,
            java.util.function.BiFunction<EntryParkingService, TrafficSimulationRuntime.RunEvidence, T> reader)
            throws Exception {
        var clock = new OperationsDemoClock();
        var core = EntryParkingService.fromSnapshot(InitialOperations.load(config, clock.instant(), "empty").snapshot(), clock);
        var scenario = TrafficScenario.load(config.resolve("traffic-durations.json"));
        try (var traffic = new TrafficRun(core, clock, scenario, text -> {}, () -> false)) {
            traffic.resetResults();
            traffic.start("");
            new TrafficTimeline(clock, 0, traffic.schedule()).play(core::checkTimeouts, Duration.ZERO, traffic::runSelfTests);
            traffic.finishEvidence();
            return reader.apply(core, traffic.evidence());
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 3)
            throw new IllegalArgumentException("Usage: TrafficSimulationDemo [scenario-json] [airport-json] [pricing-json]");
        var scenario = TrafficScenario.load(Path.of(args.length > 0 ? args[0] : "files/config/traffic-scenario.json"));
        var airport = AirportLayout.load(Path.of(args.length > 1 ? args[1] : "files/config/airport-operations.json"));
        var pricing = PricingConfig.load(Path.of(args.length > 2 ? args[2] : "files/config/pricing-operations.json"));
        run(airport, pricing, scenario, System.out::println);
    }

    static EntryParkingService run(AirportLayout layout, PricingConfig pricing, TrafficScenario scenario,
            Consumer<String> output) throws InterruptedException {
        var clock = new OperationsDemoClock();
        var core = new EntryParkingService(layout, clock, pricing, Duration.ofMinutes(10), Duration.ofMinutes(15),
                Optional.empty());
        run(core, clock, scenario, output);
        return core;
    }

    static void run(EntryParkingService core, OperationsDemoClock clock, TrafficScenario scenario,
            Consumer<String> output) throws InterruptedException {
        var start = clock.instant();
        try (var traffic = new TrafficRun(core, clock, scenario, output, () -> false)) {
            traffic.start("");
            var timeline = new TrafficTimeline(clock, scenario.speed(), traffic.schedule());
            timeline.play(core::checkTimeouts, Duration.ofSeconds(scenario.selfTestIntervalSeconds()),
                    traffic::runSelfTests);
        }
        var visits = core.getVisitHistory(start, clock.instant().plusNanos(1));
        long closed = visits.stream().filter(v -> v.session().status() == SessionStatus.CLOSED).count();
        output.accept(clock.instant() + " | Traffic finished: " + closed + " closed, " + (visits.size() - closed)
                + " other visits, " + core.getAlerts().size() + " alerts and " + core.getIncidents().size() + " incidents");
    }
}
