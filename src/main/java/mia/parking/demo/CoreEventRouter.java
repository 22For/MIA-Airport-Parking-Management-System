/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import mia.parking.device.DeviceEvent;
import mia.parking.device.DeviceEventListener;
import mia.parking.service.DeviceEventHandler;

/** Demo wiring only: route supported events and retain diagnostics for explicit verification. */
final class CoreEventRouter implements DeviceEventListener {
    private final DeviceEventHandler core;
    private final AtomicInteger accepted = new AtomicInteger();
    private final ConcurrentLinkedQueue<DeviceEvent> deferred = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<RuntimeException> failures = new ConcurrentLinkedQueue<>();

    CoreEventRouter(DeviceEventHandler core) { this.core = Objects.requireNonNull(core); }

    @Override public void onEvent(DeviceEvent event) {
        Objects.requireNonNull(event, "event");
        switch (event.type()) {
            case ENTRY_DETECTED, ENTRY_PASSED, SPACE_ARRIVED, SPACE_LEFT, EXIT_DETECTED, DEVICE_FAULT -> {
                try {
                    core.onDeviceEvent(event);
                    accepted.incrementAndGet();
                } catch (RuntimeException failure) {
                    // SimulatedDevice isolates listener exceptions. Retain the rejection so the
                    // caller can fail the demo/test instead of mistaking delivery for acceptance.
                    failures.add(new IllegalStateException("Core rejected " + event.type()
                            + " from " + event.deviceId() + " for session " + event.sessionId(), failure));
                }
            }
            default -> deferred.add(event); // Preserved for inspection; not reported as processed.
        }
    }

    int acceptedCount() { return accepted.get(); }
    List<DeviceEvent> deferredEvents() { return List.copyOf(deferred); }

    void verifyNoRejections() {
        RuntimeException first = failures.peek();
        if (first != null) throw first;
    }
}
