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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Supplier;
import mia.parking.contract.Nullable;
import mia.parking.core.EntryParkingService;
import mia.parking.domain.ErrorCode;
import mia.parking.domain.SessionStatus;
import mia.parking.dto.DeviceView;
import mia.parking.dto.SessionView;
import mia.parking.service.ParkingException;

/** Owns one set of simulated devices and executes traffic against the application's clock. */
public final class TrafficSimulationRuntime implements AutoCloseable {
    public enum State { IDLE, RUNNING, DRAINING, FAILED, CLOSED }

    /** Pending actions for vehicles already admitted, including an action currently being executed. */
    public record Status(State state, int remainingVehicleTasks, @Nullable String failureMessage) {}
    public record AdmissionQueue(String entranceGateId, int waitingVehicles) {}

    private record Work(State state, boolean start, boolean stop) {}
    private record Continuation(UUID sessionId, SessionStatus expected, CompletableFuture<SessionView> result) {}
    private record DeviceCommand<T>(Supplier<T> action, CompletableFuture<T> result) {}

    private static final Duration CLOCK_POLL_INTERVAL = Duration.ofMillis(25);
    private final Object control = new Object();
    private final Clock clock;
    private final Supplier<Optional<RuntimeException>> monitorFailure;
    private final Duration selfTestInterval;
    private final TrafficRun traffic;
    private final String entranceGateId;
    private final String exitGateId;
    private final Thread worker;
    private final Map<UUID, Continuation> continuations = new LinkedHashMap<>();
    private final Deque<DeviceCommand<?>> deviceCommands = new ArrayDeque<>();
    private State state = State.IDLE;
    private boolean startPending;
    private boolean stopPending;
    private volatile boolean closing;
    private int remainingVehicleTasks;
    private int waitingVehicles;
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
        entranceGateId = scenario.entranceGateId();
        exitGateId = scenario.exitGateId();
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

    /**
     * Simulate one step for an existing visit on the traffic worker. Pass the stage shown by the
     * caller so a stale or repeated click cannot advance the next stage. ASSIGNED observes arrival
     * (including any missing entrance passage), and PARKED observes departure. AWAITING_EXIT
     * and CANCELLED visits with an observed entrance can request Core authorization and
     * observe the exit. Use the ordinary payment flow before exit.
     * Expected Core rejections complete the stage exceptionally with a ParkingException.
     */
    public CompletionStage<SessionView> continueSession(UUID sessionId, SessionStatus expected) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(expected, "expected");
        synchronized (control) {
            if (closing) throw new IllegalStateException("The device runtime is closing.");
            if (state == State.FAILED)
                throw new IllegalStateException("The device runtime failed: " + failure.getMessage(), failure);
            if (state == State.DRAINING)
                throw new IllegalStateException("The automatic run is draining. Wait for IDLE before continuing a visit.");
            var pending = continuations.get(sessionId);
            if (pending != null) {
                if (pending.expected() != expected)
                    throw new ParkingException(ErrorCode.INVALID_STATE, "This vehicle already has a pending observation");
                return pending.result().minimalCompletionStage();
            }
            var result = new CompletableFuture<SessionView>();
            continuations.put(sessionId, new Continuation(sessionId, expected, result));
            if (state == State.IDLE) state = State.RUNNING;
            control.notifyAll();
            return result.minimalCompletionStage();
        }
    }

    public Status status() {
        synchronized (control) {
            return new Status(state, remainingVehicleTasks + continuations.size(), failure == null ? null : failure.getMessage());
        }
    }

    /** Send a control-center command to one device and report the resulting device status. */
    public CompletionStage<DeviceView.Status> setBayDeviceActive(String bay, DeviceView.DeviceType type, boolean active) {
        Objects.requireNonNull(bay);
        Objects.requireNonNull(type);
        return submitDeviceCommand(() -> traffic.setBayDeviceActive(bay, type, active));
    }

    public String exitGateId() { return exitGateId; }

    public CompletionStage<SessionView> scanExit(String plate, String country) {
        return submitDeviceCommand(() -> traffic.scanExit(plate, country));
    }

    private <T> CompletionStage<T> submitDeviceCommand(Supplier<T> action) {
        synchronized (control) {
            if (closing || state == State.FAILED)
                throw new IllegalStateException("Traffic runtime is unavailable for device commands", failure);
            var result = new CompletableFuture<T>();
            deviceCommands.addLast(new DeviceCommand<>(action, result));
            control.notifyAll();
            return result.minimalCompletionStage();
        }
    }

    /** Snapshot of the simulator's admission queue. The traffic worker owns the actual deque. */
    public AdmissionQueue admissionQueue() {
        synchronized (control) {
            return new AdmissionQueue(entranceGateId, waitingVehicles);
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
                List<Continuation> unfinished;
                List<DeviceCommand<?>> unfinishedCommands;
                synchronized (control) {
                    remainingVehicleTasks = 0;
                    waitingVehicles = 0;
                    failure = cause;
                    state = closing ? State.CLOSED : State.FAILED;
                    unfinished = List.copyOf(continuations.values());
                    continuations.clear();
                    unfinishedCommands = List.copyOf(deviceCommands);
                    deviceCommands.clear();
                }
                var reason = cause == null ? new CancellationException("Traffic runtime closed") : cause;
                unfinished.forEach(continuation -> continuation.result().completeExceptionally(reason));
                unfinishedCommands.forEach(command -> command.result().completeExceptionally(reason));
            }
        }
    }

    private void play() throws InterruptedException {
        TrafficSchedule schedule = traffic.schedule();
        Instant nextSelfTest = null;
        TrafficRun.SelfTestSweep sweep = null;
        long runNumber = 0;
        for (Work work = awaitWork(); work != null; work = awaitWork()) {
            var monitorProblem = monitorFailure.get();
            if (monitorProblem.isPresent())
                throw new IllegalStateException("Core monitor failed: " + monitorProblem.get().getMessage(), monitorProblem.get());
            if (work.start() && work.state() == State.RUNNING) {
                Instant start = traffic.start("RUN-" + ++runNumber + "-");
                if (!selfTestInterval.isZero()) nextSelfTest = start.plus(selfTestInterval);
            }
            if (work.stop()) traffic.stopAdmissions();

            Instant nextAction = schedule.nextTime();
            Continuation continuation;
            DeviceCommand<?> command;
            synchronized (control) {
                remainingVehicleTasks = schedule.vehicleTasks();
                waitingVehicles = traffic.waitingVehicles();
                if (closing || state != work.state()) continue;
                continuation = continuations.values().stream().findFirst().orElse(null);
                command = deviceCommands.peekFirst();
                boolean finished = state == State.RUNNING && nextAction == null && continuation == null && command == null;
                boolean drained = state == State.DRAINING && remainingVehicleTasks == 0 && continuation == null && command == null;
                if (finished || drained) {
                    state = State.IDLE;
                    nextSelfTest = null;
                    sweep = null;
                    continue;
                }
            }
            if (command != null) {
                runDeviceCommand(command);
                continue;
            }
            if (continuation != null) {
                runContinuation(continuation);
                continue;
            }
            // Start a due sweep in time order, then give due scenario actions a turn between device checks.
            boolean selfTestFirst = nextSelfTest != null && (nextAction == null || !nextSelfTest.isAfter(nextAction));
            Instant next = selfTestFirst ? nextSelfTest : nextAction;
            Instant now = clock.instant();
            boolean sweepCanRun = sweep != null && (nextAction == null || nextAction.isAfter(now));
            if (next == null && !sweepCanRun) continue;
            Duration delay = sweepCanRun ? Duration.ZERO : Duration.between(now, next);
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
            if (selfTestFirst || sweepCanRun) {
                if (sweep == null) {
                    sweep = traffic.beginSelfTests();
                    nextSelfTest = null;
                }
                if (sweep.checkNextDevice()) {
                    sweep = null;
                    nextSelfTest = clock.instant().plus(selfTestInterval);
                }
            } else {
                schedule.take().run();
            }
        }
    }

    private void runContinuation(Continuation continuation) {
        try {
            var session = traffic.continueSession(continuation.sessionId(), continuation.expected());
            synchronized (control) {
                continuations.remove(continuation.sessionId());
            }
            continuation.result().complete(session);
        } catch (ParkingException rejection) {
            synchronized (control) {
                continuations.remove(continuation.sessionId());
            }
            continuation.result().completeExceptionally(rejection);
        }
    }

    private <T> void runDeviceCommand(DeviceCommand<T> command) {
        T status;
        try {
            status = command.action().get();
        } catch (ParkingException rejection) {
            synchronized (control) { deviceCommands.removeFirst(); }
            command.result().completeExceptionally(rejection);
            return;
        }
        synchronized (control) { deviceCommands.removeFirst(); }
        command.result().complete(status);
    }

    private @Nullable Work awaitWork() throws InterruptedException {
        synchronized (control) {
            // Core monitoring outlives a traffic run, so an idle worker still checks for failure.
            if (!closing && state == State.IDLE && deviceCommands.isEmpty() && traffic.schedule().nextTime() == null)
                control.wait(CLOCK_POLL_INTERVAL.toMillis());
            if (closing) return null;
            var work = new Work(state, startPending, stopPending);
            startPending = false;
            stopPending = false;
            return work;
        }
    }
}
