/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.concurrent.TimeUnit;

/** Orders simultaneous actions by insertion and optionally paces them against monotonic real time. */
final class TrafficTimeline {
    private record Action(Instant at, long order, Runnable task) {}

    private final OperationsDemoClock clock;
    private final double speed;
    private final PriorityQueue<Action> actions = new PriorityQueue<>(
            Comparator.comparing(Action::at).thenComparingLong(Action::order));
    private long nextOrder;

    TrafficTimeline(OperationsDemoClock clock, double speed) {
        this.clock = clock;
        this.speed = speed;
    }

    void at(Instant time, Runnable task) {
        if (time.isBefore(clock.instant())) throw new IllegalArgumentException("Cannot schedule an action in the past");
        actions.add(new Action(time, nextOrder++, task));
    }

    void play(Runnable beforeAction, Duration selfTestInterval, Runnable selfTest) throws InterruptedException {
        Instant simulatedStart = clock.instant();
        long realStart = System.nanoTime();
        try {
            Instant nextSelfTest = selfTestInterval.isZero() ? null : simulatedStart.plus(selfTestInterval);
            while (!actions.isEmpty()) {
                checkInterrupted();
                Instant at;
                Runnable task;
                // A self-test at the same instant samples device health before that instant's scenario events.
                if (nextSelfTest != null && !nextSelfTest.isAfter(actions.element().at())) {
                    at = nextSelfTest;
                    task = selfTest;
                    nextSelfTest = nextSelfTest.plus(selfTestInterval);
                } else {
                    Action action = actions.remove();
                    at = action.at();
                    task = action.task();
                }
                if (speed > 0) waitUntil(realStart, Duration.between(simulatedStart, at));
                checkInterrupted();
                clock.set(at);
                beforeAction.run();
                checkInterrupted();
                task.run();
            }
            checkInterrupted();
        } finally {
            actions.clear();
        }
    }

    private void waitUntil(long realStart, Duration simulatedDelay) throws InterruptedException {
        long targetNanos = (long) Math.ceil(simulatedDelay.toNanos() / speed);
        long remainingNanos;
        while ((remainingNanos = targetNanos - (System.nanoTime() - realStart)) > 0)
            TimeUnit.NANOSECONDS.sleep(remainingNanos);
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("Traffic playback interrupted");
    }
}
