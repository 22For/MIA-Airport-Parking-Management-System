/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/** Advances the standalone demonstration clock and optionally paces its playback. */
final class TrafficTimeline {
    private final OperationsDemoClock clock;
    private final double speed;
    private final TrafficSchedule schedule;

    TrafficTimeline(OperationsDemoClock clock, double speed, TrafficSchedule schedule) {
        this.clock = clock;
        this.speed = speed;
        this.schedule = schedule;
    }

    void play(Runnable beforeAction, Duration selfTestInterval, Runnable selfTest) throws InterruptedException {
        Instant simulatedStart = clock.instant();
        long realStart = System.nanoTime();
        try {
            Instant nextSelfTest = selfTestInterval.isZero() ? null : simulatedStart.plus(selfTestInterval);
            for (Instant next = schedule.nextTime(); next != null; next = schedule.nextTime()) {
                checkInterrupted();
                Instant at;
                Runnable task;
                // A self-test at the same instant samples device health before that instant's scenario events.
                if (nextSelfTest != null && !nextSelfTest.isAfter(next)) {
                    at = nextSelfTest;
                    task = selfTest;
                    nextSelfTest = nextSelfTest.plus(selfTestInterval);
                } else {
                    at = next;
                    task = schedule.take();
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
            schedule.clear();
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
