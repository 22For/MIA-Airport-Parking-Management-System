/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;

/** Deterministic composition-root demo: the same sensor journey under two external pricing files. */
public final class PricingDemo {
    private PricingDemo() {}

    public static void main(String[] args) throws Exception {
        List<String> files = args.length == 0
                ? List.of("files/config/pricing-standard.json", "files/config/pricing-flexible.json")
                : List.of(args);
        for (String file : files) run(Path.of(file));
    }

    private static void run(Path path) throws Exception {
        PricingConfig config = PricingConfig.load(path);
        AtomicReference<Instant> time = new AtomicReference<>(Instant.parse("2026-11-29T08:00:00Z"));
        Clock clock = demoClock(time, ZoneOffset.UTC);
        EntryParkingService core = new EntryParkingService(AirportLayout.load(Path.of("files/config/airport-config.json")),
                clock, config, Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        EntryResult entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("PRICE-DEMO", "US"),
                "DEMO101", core.halls().get(0), "Demo Air", null, null, false, false));
        String sensor = "sensor-" + entry.spaceId();
        core.reportDeviceStatus(new DeviceView(sensor, DeviceView.DeviceType.SPACE_SENSOR,
                entry.spaceId(), DeviceView.Status.ONLINE, null, null));
        time.updateAndGet(t -> t.plus(Duration.ofMinutes(5))); // Travel is not billable.
        core.onDeviceEvent(event(sensor, DeviceEventType.SPACE_ARRIVED, clock.instant(), entry));
        time.updateAndGet(t -> t.plus(Duration.ofHours(3)).plus(Duration.ofMinutes(1)));
        core.onDeviceEvent(event(sensor, DeviceEventType.SPACE_LEFT, clock.instant(), entry));
        SessionView atDeparture = core.findSession(entry.sessionId()).orElseThrow();
        time.updateAndGet(t -> t.plus(Duration.ofMinutes(20))); // Quote must now remain frozen.
        SessionView later = core.findSession(entry.sessionId()).orElseThrow();
        System.out.println(config.schemeId() + ": default=" + config.defaultOptionId()
                + ", bays=" + core.dashboard().spaces().size() + ", parked=PT3H1M, due="
                + atDeparture.amountDue().toPlainString() + " " + atDeparture.currency()
                + ", after exit travel=" + later.amountDue().toPlainString() + ", status=" + later.status());
    }

    private static DeviceEvent event(String sensor, DeviceEventType type, Instant when, EntryResult entry) {
        return new DeviceEvent(UUID.randomUUID(), sensor, type, when, entry.sessionId(), entry.spaceId(), null, null);
    }

    private static Clock demoClock(AtomicReference<Instant> time, ZoneId zone) {
        return new Clock() {
            @Override public ZoneId getZone() { return zone; }
            @Override public Clock withZone(ZoneId newZone) { return demoClock(time, Objects.requireNonNull(newZone)); }
            @Override public Instant instant() { return time.get(); }
        };
    }
}
