/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;
import java.time.*;
/** Deterministic classroom time, never a real sleep. */
public final class OperationsDemoClock extends Clock {
    private Instant current = Instant.parse("2027-01-31T08:30:00Z");
    @Override public Instant instant() { return current; }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return Clock.fixed(current, zone); }
    public void advance(Duration duration) { current = current.plus(duration); }
    public void set(Instant instant) { current = instant; }
}
