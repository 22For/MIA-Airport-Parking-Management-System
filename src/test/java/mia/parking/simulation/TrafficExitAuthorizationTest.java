/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import mia.parking.core.AirportLayout;
import mia.parking.core.EntryParkingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.gui.ParkingViewListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TrafficExitAuthorizationTest {
    @ParameterizedTest
    @EnumSource(value = CoreRecord.Action.class, names = {"CONFIRM_FINE", "WAIVE_FINE"})
    void withdrawnPassageWaitsForReviewWithoutBlockingNextVehicle(CoreRecord.Action decision) throws Exception {
        var clock = new TestClock();
        var core = core(clock, "files/config/airport-operations.json", "files/config/pricing-operations.json",
                Duration.ofMinutes(15));
        // The second vehicle reaches the exit while the first still has a scheduled passage.
        var config = scenario("IN", "OUT", List.of(flow(0, 30, 5), flow(1, 28, 5)));
        try (var traffic = new TrafficRun(core, clock, config, ignored -> {}, () -> false)) {
            traffic.resetResults();
            traffic.start("REVIEW-");
            advanceUntil(traffic, clock, traffic::exitOpen);
            var first = core.dashboard().activeSessions().stream()
                    .filter(s -> s.plateNumber().equals("REVIEW-FLOW-1-1")).findFirst().orElseThrow();
            assertEquals(SessionStatus.AWAITING_EXIT, first.status());
            assertEquals(1, core.getPayments(first.sessionId()).size());
            String otherBay = core.dashboard().spaces().stream().map(SpaceView::spaceId)
                    .filter(id -> !id.equals(first.spaceId())).findFirst().orElseThrow();
            var report = core.reportSecurityObservation(new SecurityReportRequest(UUID.randomUUID(),
                    first.parkingStartTime(), "PATROL-1", first.sessionId(), otherBay,
                    SecurityReportRequest.Type.WRONG_BAY, "Report submitted before the vehicle crosses the exit"));
            assertFalse(traffic.exitOpen());
            advanceUntil(traffic, clock, () -> traffic.schedule().nextTime() == null);

            assertEquals(SessionStatus.AWAITING_EXIT, core.findSession(first.sessionId()).orElseThrow().status());
            assertTrue(core.exitObservation(first.sessionId()).isEmpty());
            assertFalse(traffic.driving(first.sessionId()), "Operator must be able to resume this blocked visit");
            var incident = core.getIncidents().stream().filter(i -> i.incident().id().equals(report.incidentId()))
                    .findFirst().orElseThrow();
            assertTrue(incident.exitReviewPending());
            assertEquals(1, traffic.results().closed(), "The second vehicle must clear the same exit queue");
            assertEquals(1, traffic.results().unresolved());
            assertTrue(traffic.journey.snapshot(first.sessionId()).getLast().message().startsWith("Exit blocked"));
            assertTrue(traffic.journey.snapshot(first.sessionId()).stream().noneMatch(s -> s.stage() == JourneyTrace.Stage.PASSED));

            var resolution = core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), report.incidentId(),
                    incident.version(), decision, "CONTROL-1", "Officer evidence reviewed", null));
            var bill = traffic.scanExit(first.plateNumber(), "US");
            if (decision == CoreRecord.Action.CONFIRM_FINE) {
                assertTrue(resolution.fine().signum() > 0);
                assertEquals(0, resolution.fine().compareTo(bill.amountDue()));
                core.payAtExit(new PaymentRequest(UUID.randomUUID(), first.sessionId(), bill.amountDue(),
                        bill.currency(), PaymentMethod.CARD), "OUT");
            } else assertEquals(0, bill.amountDue().signum());
            var closed = traffic.continueSession(first.sessionId(), SessionStatus.AWAITING_EXIT);
            assertEquals(SessionStatus.CLOSED, closed.status());
            assertEquals(0, closed.amountDue().signum());
            assertEquals(decision == CoreRecord.Action.CONFIRM_FINE ? 2 : 1, core.getPayments(first.sessionId()).size());
            assertTrue(core.exitObservation(first.sessionId()).isPresent());
            assertFalse(traffic.exitOpen());
        }
    }

    @Test void passageRechecksTheDeadlineAfterOpening() throws Exception {
        var clock = new TestClock();
        var core = core(clock, "src/test/resources/six-bay-airport.json", "files/config/pricing-standard.json",
                Duration.ofSeconds(2));
        try (var traffic = new TrafficRun(core, clock, scenario("WEST", "EAST", List.of(flow(0, 30, 0))),
                ignored -> {}, () -> false)) {
            traffic.resetResults();
            traffic.start("EXPIRING-");
            advanceUntil(traffic, clock, traffic::exitOpen);
            var id = core.dashboard().activeSessions().getFirst().sessionId();
            advanceUntil(traffic, clock, () -> traffic.schedule().nextTime() == null);
            assertEquals(SessionStatus.AWAITING_EXIT, core.findSession(id).orElseThrow().status());
            assertTrue(core.exitObservation(id).isEmpty());
            assertEquals(1, traffic.results().unresolved());
            assertEquals(0, traffic.results().closed());
            assertFalse(traffic.exitOpen(), "A refused passage must not leave the barrier open");
        }
    }

    @Test void patrolCannotInterleaveBetweenFinalAuthorizationAndPassage() throws Exception {
        var clock = new TestClock();
        var core = core(clock, "files/config/airport-operations.json", "files/config/pricing-operations.json",
                Duration.ofMinutes(15));
        try (var traffic = new TrafficRun(core, clock, scenario("IN", "OUT", List.of(flow(0, 30, 5))),
                ignored -> {}, () -> false)) {
            traffic.resetResults();
            traffic.start("ATOMIC-");
            advanceUntil(traffic, clock, traffic::exitOpen);
            var visit = core.dashboard().activeSessions().getFirst();
            String otherBay = core.dashboard().spaces().stream().map(SpaceView::spaceId)
                    .filter(id -> !id.equals(visit.spaceId())).findFirst().orElseThrow();
            var request = new SecurityReportRequest(UUID.randomUUID(), visit.parkingStartTime(), "PATROL-2",
                    visit.sessionId(), otherBay, SecurityReportRequest.Type.WRONG_BAY, "Concurrent observation");
            var inFinalCheck = new CountDownLatch(1);
            var finishPassage = new CountDownLatch(1);
            var blockOnce = new AtomicBoolean(true);
            var subscription = core.subscribe(new ParkingViewListener() {
                @Override public void onError(ErrorCode code, String message) {}
                @Override public void onDashboardChanged(DashboardView view) {
                    if (!blockOnce.compareAndSet(true, false)) return;
                    inFinalCheck.countDown();
                    try {
                        assertTrue(finishPassage.await(5, TimeUnit.SECONDS), "Test must release the passage");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(ex);
                    }
                }
            });
            try (var executor = Executors.newFixedThreadPool(2)) {
                clock.now = traffic.schedule().nextTime();
                var crossing = traffic.schedule().take();
                var passage = executor.submit(crossing);
                Future<CoreRecord.SecurityReport> report;
                try {
                    assertTrue(inFinalCheck.await(5, TimeUnit.SECONDS));
                    var reportStarted = new CountDownLatch(1);
                    report = executor.submit(() -> {
                        reportStarted.countDown();
                        return core.reportSecurityObservation(request);
                    });
                    assertTrue(reportStarted.await(5, TimeUnit.SECONDS));
                    assertThrows(TimeoutException.class, () -> report.get(150, TimeUnit.MILLISECONDS),
                            "A patrol decision must wait for the already-claimed crossing to finish");
                } finally {
                    finishPassage.countDown();
                }
                passage.get(5, TimeUnit.SECONDS);
                report.get(5, TimeUnit.SECONDS);
                assertEquals(SessionStatus.CLOSED, core.findSession(visit.sessionId()).orElseThrow().status());
                assertTrue(core.exitObservation(visit.sessionId()).isPresent());
            } finally {
                subscription.close();
            }
        }
    }

    private static TrafficScenario.Flow flow(long start, long parked, long toExit) {
        return new TrafficScenario.Flow(1, start, 0, "H1", VehicleKind.CAR, 5, parked, toExit, null, null, 0);
    }

    private static TrafficScenario scenario(String entrance, String exit, List<TrafficScenario.Flow> flows) {
        return new TrafficScenario(0, entrance, exit, flows, List.of(), 0, 0, 5L, 5L, 4, 0, false);
    }

    private static EntryParkingService core(Clock clock, String airport, String price, Duration exitGrace) throws Exception {
        return new EntryParkingService(AirportLayout.load(Path.of(airport)), clock, PricingConfig.load(Path.of(price)),
                Duration.ofMinutes(10), exitGrace, Optional.empty());
    }

    private static void advanceUntil(TrafficRun traffic, TestClock clock, BooleanSupplier done) {
        for (int n = 0; n < 100 && !done.getAsBoolean(); n++) {
            var at = traffic.schedule().nextTime();
            assertNotNull(at, "Expected a scheduled vehicle action");
            clock.now = at;
            traffic.schedule().take().run();
        }
        assertTrue(done.getAsBoolean(), "Traffic did not reach the expected stage");
    }

    private static final class TestClock extends Clock {
        Instant now = Instant.parse("2027-01-31T08:30:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    }
}
