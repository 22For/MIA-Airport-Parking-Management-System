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

    void play(Runnable beforeAction) throws InterruptedException {
        Instant simulatedStart = clock.instant();
        long realStart = System.nanoTime();
        while (!actions.isEmpty()) {
            if (Thread.interrupted()) throw new InterruptedException("Traffic playback interrupted");
            Action action = actions.remove();
            if (speed > 0) {
                long targetNanos = (long) Math.ceil(Duration.between(simulatedStart, action.at()).toNanos() / speed);
                long remainingNanos;
                while ((remainingNanos = targetNanos - (System.nanoTime() - realStart)) > 0)
                    TimeUnit.NANOSECONDS.sleep(remainingNanos);
            }
            clock.set(action.at());
            beforeAction.run();
            action.task().run();
        }
    }
}
