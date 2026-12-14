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
    private Duration selfTestInterval;
    private volatile boolean paused;
    public record Results(int planned, int admitted, int refused, int closed, int unresolved, String lastRefusal) {}
    public Results results() { return traffic.results(); }
    public record RunVisit(UUID id, String plate, @Nullable String label) {
        @Override public String toString() { return plate + (label == null ? "" : " · " + label); }
    }
    public java.util.List<RunVisit> runVisits() { return traffic.runVisits(); }
    public record Attempt(UUID id, String plate, String label, String refusal) {}
    public record RunEvidence(List<Attempt> attempts, List<String> devices, long after, long through) {}
    public RunEvidence evidence() { return traffic.evidence(); }
    public String scenarioJson() { return traffic.scenario().json(); }
    public boolean hasExitPlateMatch(String gate, UUID id) { return traffic.matched(gate, id); }
    public java.util.List<String> runIssues() { return traffic.issues(); }
    public boolean includesMembers() {
        return traffic.scenario().flows().stream().anyMatch(flow -> flow.membershipNumber() != null);
    }
    public java.util.List<String> membershipWarnings() { return traffic.membershipWarnings(); }
    public int plannedVehicles() { return traffic.scenario().planned(); }

    public String validateScenario(String json) throws java.io.IOException {
        var candidate = TrafficScenario.parse(json);
        traffic.checkScenario(candidate);
        return candidate.json();
    }

    public void configure(String json) throws java.io.IOException {
        var candidate = TrafficScenario.parse(json);
        traffic.checkScenario(candidate);
        synchronized (control) {
            if (closing || state != State.IDLE || !continuations.isEmpty() || !deviceCommands.isEmpty())
                throw new IllegalStateException("Wait until traffic and device commands are idle.");
            traffic.configure(candidate);
            selfTestInterval = Duration.ofSeconds(candidate.selfTestIntervalSeconds());
        }
    }

    public boolean paused() { return paused; }
    public boolean canPause() { return clock instanceof mia.parking.core.SimulationClock; }

    public void setPaused(boolean freeze) {
        synchronized (control) {
            if (!(clock instanceof mia.parking.core.SimulationClock time) || paused == freeze) return;
            if (freeze) {
                if (closing || state != State.RUNNING || !deviceCommands.isEmpty() || !continuations.isEmpty()) return;
                time.pause();
            } else time.resume();
            paused = freeze;
            control.notifyAll();
        }
    }

    private void requireLive() {
        if (paused) throw new IllegalStateException("Resume in Simulation Center before sending device commands.");
    }
    private final TrafficRun traffic;
    private long runNumber;

    public boolean hasPendingScenario() {
        return traffic.recovered() != null;
    }

    public String pendingScenario() throws IOException {
        var pending = traffic.recovered();
        if (pending == null) throw new IOException("No pending arrivals for this deployment.");
        return validateScenario(pending.json());
    }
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
        this(core, clock, scenario, monitorFailure, output, null, List.of());
    }

    public TrafficSimulationRuntime(EntryParkingService core, Clock clock, Path file,
            Supplier<Optional<RuntimeException>> monitorFailure, Consumer<String> output, Path directory,
            List<mia.parking.domain.ParkingSession> sessions) throws IOException {
        this(core, clock, TrafficScenario.load(file), monitorFailure, output, directory, sessions);
    }

    private TrafficSimulationRuntime(EntryParkingService core, Clock clock, TrafficScenario scenario,
            Supplier<Optional<RuntimeException>> monitorFailure, Consumer<String> output, Path directory,
            List<mia.parking.domain.ParkingSession> sessions) {
        this.clock = Objects.requireNonNull(clock);
        this.monitorFailure = Objects.requireNonNull(monitorFailure);
        selfTestInterval = Duration.ofSeconds(scenario.selfTestIntervalSeconds());
        traffic = new TrafficRun(core, clock, scenario, output, () -> closing);
        if (directory != null) {
            traffic.journey.restore(directory, sessions);
            traffic.checkpointAt(directory.resolve("pending-arrivals.json"), sessions);
        }
        var pattern = java.util.regex.Pattern.compile("RUN-([0-9]{1,18})-FLOW-[0-9]+-[0-9]+",
                java.util.regex.Pattern.CASE_INSENSITIVE);
        for (var visit : sessions) {
            var match = pattern.matcher(visit.vehicle().plateNumber());
            if (match.matches()) runNumber = Math.max(runNumber, Long.parseLong(match.group(1)));
        }
        worker = Thread.ofPlatform().daemon().name("mia-traffic").unstarted(this::run);
        worker.start();
    }

    /** Start one background scenario. Repeated requests while running or draining are harmless. */
    public void start() {
        synchronized (control) {
            if (closing) throw new IllegalStateException("Traffic runtime is closed");
            if (state == State.FAILED) throw new IllegalStateException("Traffic runtime failed", failure);
            if (state != State.IDLE) return;
            traffic.resetResults();
            state = State.RUNNING;
            startPending = true;
            control.notifyAll();
        }
    }

    /** Drop pending admissions and finish the work of cars already admitted. */
    public void stop() {
        synchronized (control) {
            if (closing || state != State.RUNNING) return;
            setPaused(false);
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
            requireLive();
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

    /** Driver choices only. The actual allocation and access decisions remain with Core. */
    public record DriveOptions(VehicleDimensions dimensions, long toBaySeconds, String wrongBayId,
                               long wrongBaySeconds, long toExitSeconds) {
        public DriveOptions {
            if (toBaySeconds < 0 || toExitSeconds < 0 || wrongBaySeconds < 0)
                throw new IllegalArgumentException("Travel times cannot be negative.");
            if (wrongBayId != null && wrongBayId.isBlank() || (wrongBayId == null) != (wrongBaySeconds == 0))
                throw new IllegalArgumentException("A detour requires a bay and positive duration.");
            Instant.EPOCH.plusSeconds(toBaySeconds).plusSeconds(wrongBaySeconds).plusSeconds(toExitSeconds);
        }
    }

    public DriveOptions defaultDrive() {
        var config = traffic.scenario();
        return new DriveOptions(null, config.guidedToBaySeconds(), null, 0, config.guidedToExitSeconds());
    }

    public CompletionStage<mia.parking.dto.EntryResult> guide(mia.parking.dto.EntryRequest request) {
        return guide(request, defaultDrive());
    }

    public CompletionStage<mia.parking.dto.EntryResult> guide(mia.parking.dto.EntryRequest request, DriveOptions options) {
        return guide(request, options, exitGateId());
    }

    /** Select a connected exit; the existing entry request carries the entrance Gate ID. */
    public CompletionStage<mia.parking.dto.EntryResult> guide(mia.parking.dto.EntryRequest request, DriveOptions options, String exitGateId) {
        Objects.requireNonNull(request); Objects.requireNonNull(options); Objects.requireNonNull(exitGateId);
        synchronized (control) {
            requireLive();
            if (closing || state != State.IDLE && state != State.RUNNING)
                throw new IllegalStateException("Wait until traffic is ready to accept new vehicles.");
            state = State.RUNNING;
            return submitDeviceCommand(() -> traffic.guide(request, options, exitGateId));
        }
    }

    /** All visit controls in the desktop start the same timed journey when a bay is released. */
    public CompletionStage<SessionView> advanceVisit(UUID id, SessionStatus expected) {
        return expected == SessionStatus.PARKED ? driveToExit(id) : continueSession(id, expected);
    }

    public CompletionStage<SessionView> driveToExit(UUID id) {
        synchronized (control) {
            requireLive();
            if (state == State.DRAINING) throw new IllegalStateException("Wait for the current run to drain.");
            if (state == State.IDLE) state = State.RUNNING;
            return submitDeviceCommand(() -> traffic.driveToExit(id));
        }
    }

    public boolean ownsJourney(UUID id) { return traffic.driving(id); }
    public boolean entranceOpen() { return traffic.entranceOpen(); }
    public boolean exitOpen() { return traffic.exitOpen(); }

    public boolean entranceOpen(UUID sessionId) { return traffic.entranceOpen(sessionId); }
    public boolean exitOpen(UUID sessionId) { return traffic.exitOpen(sessionId); }
    public String entranceGateId() { return traffic.scenario().entranceGateId(); }
    public String exitGateId() { return traffic.scenario().exitGateId(); }
    public String exitGateId(UUID sessionId) { return traffic.exitFor(sessionId); }
    public List<String> entranceGateIds() { return traffic.entranceGateIds(); }
    public List<String> exitGateIds() { return traffic.exitGateIds(); }

    public java.util.List<JourneyTrace.Step> journeySteps(UUID id) {
        return traffic.journey.snapshot(id);
    }

    public void recordExitAuthorization(UUID id, String gate) {
        traffic.journey.add(id, new JourneyTrace.Step(clock.instant(), JourneyTrace.Stage.EXIT_OPEN,
                "Exit authorized · " + gate + " · waiting for passage"));
    }

    public CompletionStage<SessionView> scanExit(String plate, String country) {
        return submitDeviceCommand(() -> traffic.scanExit(plate, country));
    }

    public CompletionStage<SessionView> scanExit(String gateId, String plate, String country) {
        return submitDeviceCommand(() -> traffic.scanExit(gateId, plate, country));
    }

    public CompletionStage<SessionView> passExit(UUID sessionId, SessionStatus expected, String gateId) {
        return submitDeviceCommand(() -> traffic.passExit(sessionId, expected, gateId));
    }

    private <T> CompletionStage<T> submitDeviceCommand(Supplier<T> action) {
        synchronized (control) {
            requireLive();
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
            return new AdmissionQueue(entranceGateId(), waitingVehicles);
        }
    }

    /** Per-lane snapshots published by the device worker for Swing readers. */
    public List<AdmissionQueue> admissionQueues() { return traffic.admissionQueues(); }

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
                traffic.journey.flush();
                traffic.close();
            } catch (RuntimeException closeFailure) {
                if (cause == null) cause = closeFailure;
                else if (cause != closeFailure) cause.addSuppressed(closeFailure);
            } finally {
                List<Continuation> unfinished;
                List<DeviceCommand<?>> unfinishedCommands;
                synchronized (control) {
                    setPaused(false);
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

        for (Work work = awaitWork(); work != null; work = awaitWork()) {
            traffic.journey.flush();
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
                if (closing || paused || state != work.state()) continue;
                continuation = continuations.values().stream().findFirst().orElse(null);
                command = deviceCommands.peekFirst();
                boolean finished = state == State.RUNNING && nextAction == null && continuation == null && command == null;
                boolean drained = state == State.DRAINING && remainingVehicleTasks == 0 && continuation == null && command == null;
                if (finished || drained) {
                    traffic.finishEvidence();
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
                if (paused) continue;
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
            while (paused && !closing) control.wait();
            if (closing) return null;
            var work = new Work(state, startPending, stopPending);
            startPending = false;
            stopPending = false;
            return work;
        }
    }
}
