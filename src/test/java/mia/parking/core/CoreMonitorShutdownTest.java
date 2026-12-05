/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import mia.parking.core.persistence.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import org.junit.jupiter.api.Test;

class CoreMonitorShutdownTest {
    @Test void closeWaitsForAnAlreadyStartedCommitWithoutInterruptingIt() throws Exception {
        var now = new AtomicReference<>(Instant.parse("2026-12-05T08:00:00Z"));
        Clock clock = new Clock() {
            public Instant instant() { return now.get(); }
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
        };
        var committing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        CoreStore store = new CoreStore() {
            public Optional<Stored> load() { return Optional.empty(); }
            public long initialize(ParkingSnapshot value) { return 0; }
            public long commit(long revision, Change change) {
                if (!change.operations().alerts().isEmpty()) {
                    committing.countDown();
                    try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Commit not released"); }
                    catch (InterruptedException ex) { interrupted.set(true); throw new IllegalStateException(ex); }
                }
                return revision + 1;
            }
        };
        var core = EntryParkingService.initialize(store, AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")),
                clock, PricingConfig.load(Path.of("files/config/pricing-standard.json")), Duration.ofSeconds(5), Duration.ofMinutes(15));
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("MONITOR-CLOSE", "US"),
                null, new Hall("H1"), null, null, null, false, false));
        now.updateAndGet(value -> value.plusSeconds(10));
        var monitor = new CoreMonitor(core, Duration.ofMillis(10));
        var closed = new CountDownLatch(1);
        Thread closer = new Thread(() -> { monitor.close(); closed.countDown(); });
        try {
            assertTrue(committing.await(3, TimeUnit.SECONDS));
            closer.start();
            assertFalse(closed.await(150, TimeUnit.MILLISECONDS), "Close must not abandon an in-flight database commit");
            release.countDown();
            assertTrue(closed.await(3, TimeUnit.SECONDS));
            assertFalse(interrupted.get());
            assertEquals(SessionStatus.CANCELLED, core.findSession(entry.sessionId()).orElseThrow().status());
        } finally {
            release.countDown(); monitor.close(); closer.join(3000);
        }
    }
}
