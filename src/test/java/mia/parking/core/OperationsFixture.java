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
import mia.parking.service.*;
import static org.junit.jupiter.api.Assertions.*;

class OperationsFixture {
    static final Instant START = Instant.parse("2027-01-31T08:30:00Z");
    final AtomicReference<Instant> time = new AtomicReference<>(START);
    final Clock clock = new Clock() {
        @Override public Instant instant() { return time.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    };
    EntryParkingService core;
    void setup(String scheme) throws Exception {
        core = new EntryParkingService(AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")), clock,
                PricingConfig.load(Path.of("files/config/pricing-" + scheme + ".json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
    }
    EntryRequest request(String number) {
        UUID requestId = UUID.randomUUID();
        return new EntryRequest(requestId, new Vehicle("OPS-" + requestId, "US"), "OPS-1", new Hall("H1"), "Air",
                null, number, false, false, "H2");
    }
    DeviceEvent event(EntryResult entry, DeviceEventType type) {
        return new DeviceEvent(UUID.randomUUID(), "s-" + entry.spaceId(), type, time.get(), entry.sessionId(), entry.spaceId(), null, null);
    }
    void register(EntryResult entry) {
        core.reportDeviceStatus(new DeviceView("s-" + entry.spaceId(), DeviceView.DeviceType.SPACE_SENSOR,
                entry.spaceId(), DeviceView.Status.ONLINE, time.get(), null));
    }
    EntryResult parked(String number) {
        var entry = core.enter(request(number)); register(entry); core.onDeviceEvent(event(entry, DeviceEventType.SPACE_ARRIVED)); return entry;
    }
    SessionView visit(EntryResult entry) { return core.findSession(entry.sessionId()).orElseThrow(); }
    SpaceView bay(EntryResult entry) {
        return core.dashboard().spaces().stream().filter(b -> b.spaceId().equals(entry.spaceId())).findFirst().orElseThrow();
    }
    MemberUpdateRequest create(String number, MemberCategory category) {
        return new MemberUpdateRequest(UUID.randomUUID(), number, null, category, START.minus(Duration.ofDays(400)),
                Instant.parse("2035-01-01T00:00:00Z"), true, 0);
    }
    MemberUpdateRequest change(MemberAccountView before, MemberCategory category, boolean enabled) {
        return new MemberUpdateRequest(UUID.randomUUID(), before.membershipNumber(), before.user(), category,
                before.validFrom(), before.validUntil(), enabled, before.version());
    }
    SubscriptionPurchaseRequest purchase(String number) {
        var plan = core.monthlyPlans().getFirst(); var member = core.findMember(number).orElseThrow();
        return new SubscriptionPurchaseRequest(UUID.randomUUID(), number, plan.id(), member.version(), plan.price(), plan.currency(), PaymentMethod.CARD);
    }
    void rejects(ErrorCode code, Runnable work) { assertEquals(code, assertThrows(ParkingException.class, work::run).code()); }
}
