/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import mia.parking.contract.Nullable;
import mia.parking.core.EntryParkingService;

/** Owns one set of simulated devices and executes traffic against the application's clock. */
public final class TrafficSimulationRuntime implements AutoCloseable {
    public enum State { IDLE, RUNNING, DRAINING, FAILED, CLOSED }

    /** Pending actions for vehicles already admitted, including an action currently being executed. */
    public record Status(State state, int remainingVehicleTasks, @Nullable String failureMessage) {}

    private record Work(State state, boolean start, boolean stop) {}

    private static final Duration CLOCK_POLL_INTERVAL = Duration.ofMillis(25);
    private final Object control = new Object();
    private final Clock clock;
    private final Supplier<Optional<RuntimeException>> monitorFailure;
    private final Duration selfTestInterval;
    private final TrafficRun traffic;
    private final Thread worker;
    private State state = State.IDLE;
    private boolean startPending;
    private boolean stopPending;
    private volatile boolean closing;
    private int remainingVehicleTasks;
    private RuntimeException failure;

    /**
     * The launcher supplies the same Core and Clock it uses for Swing and persistent monitoring.
     * The scenario's speed drives standalone playback. Set the application clock's rate before starting this runtime.
     * Supply PersistentCoreRuntime::monitorFailure when using persistent monitoring.
     */
    public TrafficSimulationRuntime(EntryParkingService core, Clock clock, Path scenarioFile,
            Supplier<Optional<RuntimeException>> monitorFailure, Consumer<String> output) throws IOException {
        this(core, clock, TrafficScenario.load(scenarioFile), monitorFailure, output);
    }

    TrafficSimulationRuntime(EntryParkingService core, Clock clock, TrafficScenario scenario,
            Supplier<Optional<RuntimeException>> monitorFailure, Consumer<String> output) {
        this.clock = Objects.requireNonNull(clock);
        this.monitorFailure = Objects.requireNonNull(monitorFailure);
        selfTestInterval = Duration.ofSeconds(scenario.selfTestIntervalSeconds());
        traffic = new TrafficRun(core, clock, scenario, output, () -> closing);
        worker = Thread.ofPlatform().daemon().name("mia-traffic").unstarted(this::run);
        worker.start();
    }

    /** Start one background scenario. Repeated requests while running or draining are harmless. */
    public void start() {
        synchronized (control) {
            if (closing) throw new IllegalStateException("Traffic runtime is closed");
            if (state == State.FAILED) throw new IllegalStateException("Traffic runtime failed", failure);
            if (state != State.IDLE) return;
            state = State.RUNNING;
            startPending = true;
            control.notifyAll();
        }
    }

    /** Drop pending admissions and finish the work of cars already admitted. */
    public void stop() {
        synchronized (control) {
            if (closing || state != State.RUNNING) return;
            state = State.DRAINING;
            stopPending = true;
            control.notifyAll();
        }
    }

    public Status status() {
        synchronized (control) {
            return new Status(state, remainingVehicleTasks, failure == null ? null : failure.getMessage());
        }
    }

    /** Cancel pending work and let the worker finish its current Core call. Call off the Swing EDT. */
    @Override public void close() {
        synchronized (control) {
            closing = true;
            control.notifyAll();
        }
        if (Thread.currentThread() == worker) return;
        boolean interrupted = false;
        while (true) {
            try {
                worker.join();
                break;
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        synchronized (control) {
            state = State.CLOSED;
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private void run() {
        RuntimeException cause = null;
        try {
            play();
        } catch (InterruptedException ex) {
            cause = new IllegalStateException("Traffic worker was interrupted", ex);
            Thread.currentThread().interrupt();
        } catch (RuntimeException ex) {
            if (!closing || !(ex instanceof CancellationException)) cause = ex;
        } finally {
            try {
                traffic.close();
            } catch (RuntimeException closeFailure) {
                if (cause == null) cause = closeFailure;
                else if (cause != closeFailure) cause.addSuppressed(closeFailure);
            } finally {
                synchronized (control) {
                    remainingVehicleTasks = 0;
                    failure = cause;
                    state = closing ? State.CLOSED : State.FAILED;
                }
            }
        }
    }

    private void play() throws InterruptedException {
        TrafficSchedule schedule = traffic.schedule();
        Instant nextSelfTest = null;
        long runNumber = 0;
        for (Work work = awaitWork(); work != null; work = awaitWork()) {
            var monitorProblem = monitorFailure.get();
            if (monitorProblem.isPresent())
                throw new IllegalStateException("Core monitor failed: " + monitorProblem.get().getMessage(), monitorProblem.get());
            if (work.start() && work.state() == State.RUNNING) {
                Instant start = clock.instant();
                traffic.start(start, "RUN-" + ++runNumber + "-");
                if (!selfTestInterval.isZero()) nextSelfTest = start.plus(selfTestInterval);
            }
            if (work.stop()) traffic.stopAdmissions();

            Instant nextAction = schedule.nextTime();
            synchronized (control) {
                remainingVehicleTasks = schedule.vehicleTasks();
                if (closing || state != work.state()) continue;
                boolean finished = state == State.RUNNING && nextAction == null;
                boolean drained = state == State.DRAINING && remainingVehicleTasks == 0;
                if (finished || drained) {
                    state = State.IDLE;
                    nextSelfTest = null;
                    continue;
                }
            }
            // A tie samples current device health before processing scenario actions at that instant.
            boolean selfTestFirst = nextSelfTest != null && (nextAction == null || !nextSelfTest.isAfter(nextAction));
            Instant next = selfTestFirst ? nextSelfTest : nextAction;
            if (next == null) continue;
            Duration delay = Duration.between(clock.instant(), next);
            synchronized (control) {
                if (closing || state != work.state()) continue;
                if (delay.isPositive()) {
                    long waitMillis = delay.compareTo(CLOCK_POLL_INTERVAL) < 0
                            ? Math.max(1, delay.toMillis()) : CLOCK_POLL_INTERVAL.toMillis();
                    control.wait(waitMillis);
                    continue;
                }
            }
            // Core calls run outside the lifecycle lock. A claimed task can finish while stop is requested.
            if (selfTestFirst) {
                traffic.runSelfTests();
                nextSelfTest = clock.instant().plus(selfTestInterval);
            } else {
                schedule.take().run();
            }
        }
    }

    private @Nullable Work awaitWork() throws InterruptedException {
        synchronized (control) {
            // Core monitoring outlives a traffic run, so an idle worker still checks for failure.
            if (!closing && state == State.IDLE && traffic.schedule().nextTime() == null)
                control.wait(CLOCK_POLL_INTERVAL.toMillis());
            if (closing) return null;
            var work = new Work(state, startPending, stopPending);
            startPending = false;
            stopPending = false;
            return work;
        }
    }
}
