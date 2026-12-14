/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;

/** Shared virtual clock. Pass the same instance to services, schedulers and the GUI. */
public final class SimulationClock extends Clock {
    private final Clock source;
    private Instant virtualAnchor;
    private Instant realAnchor;
    private double speedFactor;
    private boolean paused;

    public synchronized boolean isPaused() { return paused; }

    public synchronized void pause() {
        virtualAnchor = instant();
        paused = true;
    }

    public synchronized void resume() {
        if (!paused) return;
        realAnchor = source.instant();
        paused = false;
    }

    public SimulationClock(Clock source, Instant virtualStart, double speedFactor) {
        this.source = Objects.requireNonNull(source, "source");
        this.virtualAnchor = Objects.requireNonNull(virtualStart, "virtualStart");
        this.realAnchor = source.instant();
        setSpeedFactor(speedFactor);
    }

    @Override public synchronized Instant instant() {
        if (paused) return virtualAnchor;
        long elapsedMillis = Duration.between(realAnchor, source.instant()).toMillis();
        double scaledMillis = elapsedMillis * speedFactor;
        if (scaledMillis >= Long.MAX_VALUE || scaledMillis <= Long.MIN_VALUE)
            throw new ArithmeticException("Simulation clock overflow");
        return virtualAnchor.plusMillis(Math.round(scaledMillis));
    }

    @Override public ZoneId getZone() { return source.getZone(); }

    @Override public synchronized SimulationClock withZone(ZoneId zone) {
        if (getZone().equals(zone)) return this;
        var copy = new SimulationClock(source.withZone(zone), instant(), speedFactor);
        if (paused) copy.pause();
        return copy;
    }

    public synchronized void setVirtualStart(Instant virtualStart) {
        virtualAnchor = Objects.requireNonNull(virtualStart, "virtualStart");
        realAnchor = source.instant();
    }

    public synchronized void setSpeedFactor(double speedFactor) {
        if (!Double.isFinite(speedFactor) || speedFactor <= 0)
            throw new IllegalArgumentException("Speed factor must be a positive finite number");
        if (virtualAnchor != null) virtualAnchor = instant();
        realAnchor = source.instant();
        this.speedFactor = speedFactor;
    }

    public synchronized double speedFactor() { return speedFactor; }

    /** Converts a simulation-time delay to a real scheduler delay in milliseconds. */
    public synchronized long toRealDelayMillis(Duration simulationDelay) {
        Objects.requireNonNull(simulationDelay, "simulationDelay");
        if (simulationDelay.isNegative() || simulationDelay.isZero()) return 0;
        double realMillis = simulationDelay.toMillis() / speedFactor;
        if (!Double.isFinite(realMillis) || realMillis >= Long.MAX_VALUE) return Long.MAX_VALUE;
        return (long) Math.ceil(realMillis);
    }
}
