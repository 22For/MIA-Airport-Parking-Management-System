/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.nio.file.Path;
import java.time.*;
import java.util.UUID;
import mia.parking.core.persistence.JdbcCoreStore;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.DeviceEventType;

/** Test-only child process: all JDBC writes finish before abrupt termination without shutdown hooks. */
public final class CrashRecoveryWorker {
    public static void main(String[] args) throws Exception {
        var store = new JdbcCoreStore(MySqlRecoveryTest::connection, args[0]);
        var clock = Clock.fixed(MySqlRecoveryTest.START, ZoneOffset.UTC);
        var core = EntryParkingService.initialize(store, AirportLayout.load(MySqlRecoveryTest.AIRPORT), clock,
                PricingConfig.load(Path.of("files/config/pricing-standard.json")), Duration.ofMinutes(10), Duration.ofMinutes(15));
        var entry = core.enter(MySqlRecoveryTest.request());
        MySqlRecoveryTest.register(core, entry);
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), "sensor-" + entry.spaceId(), DeviceEventType.SPACE_ARRIVED,
                clock.instant(), entry.sessionId(), entry.spaceId(), null, null));
        System.out.println("Committed parked session " + entry.sessionId());
        System.out.flush();
        Runtime.getRuntime().halt(23);
    }
}
