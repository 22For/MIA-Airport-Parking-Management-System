/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.*;
import mia.parking.domain.*;
import mia.parking.dto.*;
import mia.parking.service.ParkingException;
import mia.parking.simulation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class PaymentExitTest {
    static final Instant START = Instant.parse("2026-11-29T08:00:00Z");
    final AtomicReference<Instant> time = new AtomicReference<>(START);
    final Clock clock = new Clock() {
        @Override public Instant instant() { return time.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    };
    EntryParkingService core;
    SimulatedGateDevice gate;
    SimulatedExitSensor exit;
    final List<ParkingDevice> devices = new ArrayList<>();

    void setup(String scheme) throws Exception {
        core = new EntryParkingService(AirportLayout.load(Path.of("src/test/resources/six-bay-airport.json")), clock,
                PricingConfig.load(Path.of("files/config/pricing-" + scheme + ".json")),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        gate = new SimulatedGateDevice("gate-EAST", "EAST", clock, core);
        exit = new SimulatedExitSensor("exit-EAST", "EAST", clock, core);
        core.bindExitGate("EAST", gate, exit);
        devices.add(gate); devices.add(exit);
        gate.start(); exit.start();
    }
    @AfterEach void stop() { devices.forEach(ParkingDevice::stop); }
    EntryResult enter() {
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("PAY-" + UUID.randomUUID(), "US"),
                "F1", new Hall("H1"), "Air", null, null, false, false));
        core.reportDeviceStatus(new DeviceView("sensor-" + entry.spaceId(), DeviceView.DeviceType.SPACE_SENSOR,
                entry.spaceId(), DeviceView.Status.ONLINE, clock.instant(), null));
        return entry;
    }
    void arrive(EntryResult entry) { core.onDeviceEvent(bayEvent(entry, DeviceEventType.SPACE_ARRIVED)); }
    void leave(EntryResult entry) { core.onDeviceEvent(bayEvent(entry, DeviceEventType.SPACE_LEFT)); }
    EntryResult completedParking() {
        var entry = enter(); time.set(time.get().plusSeconds(300)); arrive(entry);
        time.set(time.get().plus(Duration.ofHours(3)).plusSeconds(60)); leave(entry); return entry;
    }
    DeviceEvent bayEvent(EntryResult entry, DeviceEventType type) {
        return new DeviceEvent(UUID.randomUUID(), "sensor-" + entry.spaceId(), type, clock.instant(), entry.sessionId(), entry.spaceId(), null, null);
    }
    DeviceEvent exitEvent(EntryResult entry) {
        return new DeviceEvent(UUID.randomUUID(), exit.deviceId(), DeviceEventType.EXIT_DETECTED, clock.instant(), entry.sessionId(), null, null, null);
    }
    SessionView visit(EntryResult entry) { return core.findSession(entry.sessionId()).orElseThrow(); }
    PaymentRequest payment(EntryResult entry) {
        var visit = visit(entry);
        return new PaymentRequest(UUID.randomUUID(), entry.sessionId(), visit.amountDue(), visit.currency(), PaymentMethod.CARD);
    }
    void rejects(ErrorCode code, Runnable action) { assertEquals(code, assertThrows(ParkingException.class, action::run).code()); }

    @ParameterizedTest @CsvSource({"standard,15.00", "flexible,12.00"})
    void paymentOpeningAndPhysicalExitAreThreeSeparateSteps(String scheme, String charge) throws Exception {
        setup(scheme); var entry = completedParking(); var request = payment(entry);
        assertEquals(new BigDecimal(charge), visit(entry).amountDue());
        rejects(ErrorCode.PAYMENT_REQUIRED, () -> core.requestExit(entry.sessionId(), "EAST"));
        assertFalse(gate.isOpen());
        rejects(ErrorCode.INVALID_STATE, () -> core.payAtExit(request, "EAST"));
        core.readExitPlate("EAST", visit(entry).plateNumber(), "US");
        rejects(ErrorCode.INVALID_STATE, () -> core.payAtExit(request, "WEST"));
        var result = core.payAtExit(request, "EAST");
        assertEquals(PaymentStatus.PAID, result.status()); assertTrue(result.receipt().startsWith("SIMULATED"));
        assertEquals(new BigDecimal("0.00"), visit(entry).amountDue());
        assertFalse(gate.isOpen()); assertNull(visit(entry).exitTime());
        core.readExitPlate("EAST", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(entry.sessionId(), "EAST");
        assertTrue(gate.isOpen()); assertEquals(SessionStatus.AWAITING_EXIT, visit(entry).status());
        time.set(time.get().plusSeconds(10)); var physical = exitEvent(entry); core.onDeviceEvent(physical);
        assertFalse(gate.isOpen()); assertEquals(SessionStatus.CLOSED, visit(entry).status());
        assertEquals(physical.occurredAt(), visit(entry).exitTime()); assertTrue(core.dashboard().activeSessions().isEmpty());
        assertEquals(result, core.pay(request)); core.onDeviceEvent(physical);
        assertEquals(1, core.getPayments(entry.sessionId()).size());
        assertEquals(new BigDecimal(charge), core.getPayments(entry.sessionId()).getFirst().amount());
        assertThrows(UnsupportedOperationException.class, () -> core.getPayments(entry.sessionId()).clear());
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(entry.sessionId(), "EAST"));
    }

    @Test void invalidPaymentsCannotChangeTheBalanceOrHistory() throws Exception {
        setup("standard"); var entry = enter();
        rejects(ErrorCode.INVALID_STATE, () -> core.pay(payment(entry)));
        arrive(entry); rejects(ErrorCode.INVALID_STATE, () -> core.pay(payment(entry))); leave(entry);
        var valid = payment(entry);
        for (PaymentMethod method : List.of(PaymentMethod.CASH, PaymentMethod.MEMBERSHIP))
            rejects(ErrorCode.INVALID_REQUEST, () -> core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), valid.amount(), valid.currency(), method)));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), valid.amount(), Currency.getInstance("USD"), PaymentMethod.CARD)));
        for (String wrong : List.of("0", "1.00", "100.00"))
            rejects(ErrorCode.INVALID_REQUEST, () -> core.pay(new PaymentRequest(UUID.randomUUID(), entry.sessionId(), new BigDecimal(wrong), valid.currency(), PaymentMethod.CARD)));
        assertTrue(core.getPayments(entry.sessionId()).isEmpty()); assertEquals(new BigDecimal("7.00"), visit(entry).amountDue());
        rejects(ErrorCode.NOT_FOUND, () -> core.pay(new PaymentRequest(UUID.randomUUID(), UUID.randomUUID(), valid.amount(), valid.currency(), PaymentMethod.CARD)));
        core.pay(valid); rejects(ErrorCode.INVALID_STATE, () -> core.pay(payment(entry)));
    }

    @Test void declinedRequestReplaysItsOriginalOutcomeAndRetryNeedsANewId() throws Exception {
        setup("standard"); var entry = completedParking(); var request = payment(entry);
        AtomicInteger attempts = new AtomicInteger();
        core.setCardPaymentSimulator(r -> attempts.incrementAndGet() > 1);
        var failure = core.pay(request);
        assertEquals(PaymentStatus.FAILED, failure.status()); assertNull(failure.receipt());
        assertEquals(failure.remainingDue(), visit(entry).amountDue());
        assertEquals(failure, core.pay(request)); assertEquals(1, attempts.get());
        rejects(ErrorCode.PAYMENT_REQUIRED, () -> core.requestExit(entry.sessionId(), "EAST"));
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.pay(new PaymentRequest(request.requestId(), entry.sessionId(), BigDecimal.ONE, request.currency(), request.method())));
        time.set(time.get().plusSeconds(1)); assertEquals(PaymentStatus.PAID, core.pay(payment(entry)).status());
        assertEquals(List.of(PaymentStatus.FAILED, PaymentStatus.PAID), core.getPayments(entry.sessionId()).stream().map(Payment::status).toList());
        assertEquals(2, attempts.get());
    }

    @Test void concurrentPaymentRequestsCannotSettleTheVisitTwice() throws Exception {
        setup("standard"); var entry = completedParking(); var first = payment(entry); var second = payment(entry);
        AtomicInteger attempts = new AtomicInteger(); core.setCardPaymentSimulator(r -> { attempts.incrementAndGet(); return true; });
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<Object>> results = new ArrayList<>();
            for (var request : List.of(first, second)) results.add(executor.submit(() -> {
                start.await(); try { return core.pay(request); } catch (ParkingException ex) { return ex.code(); }
            }));
            start.countDown(); List<Object> outcomes = new ArrayList<>();
            for (var result : results) outcomes.add(result.get(5, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(PaymentResult.class::isInstance).count());
            assertTrue(outcomes.contains(ErrorCode.INVALID_STATE));
        }
        assertEquals(1, attempts.get()); assertEquals(1, core.getPayments(entry.sessionId()).size());
    }

    @Test void exitPermissionChecksDeadlineAndFreshDeviceBindings() throws Exception {
        setup("standard"); var entry = completedParking(); core.pay(payment(entry));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.requestExit(entry.sessionId(), "WEST"));
        gate.stop(); rejects(ErrorCode.DEVICE_FAILURE, () -> core.requestExit(entry.sessionId(), "EAST")); gate.start();
        exit.reportFault("camera failure"); rejects(ErrorCode.DEVICE_FAILURE, () -> core.requestExit(entry.sessionId(), "EAST"));
        exit.stop(); exit.start();
        core.reportDeviceStatus(new DeviceView(exit.deviceId(), DeviceView.DeviceType.EXIT_SENSOR, "WEST", DeviceView.Status.ONLINE, clock.instant(), null));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.requestExit(entry.sessionId(), "EAST"));
        core.reportDeviceStatus(new DeviceView(exit.deviceId(), DeviceView.DeviceType.EXIT_SENSOR, "EAST", DeviceView.Status.ONLINE, clock.instant(), null));
        time.set(visit(entry).exitDeadline());
        core.readExitPlate("EAST", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(entry.sessionId(), "EAST"); assertTrue(gate.isOpen());
        time.set(time.get().plusNanos(1)); rejects(ErrorCode.DEADLINE_EXCEEDED, () -> core.requestExit(entry.sessionId(), "EAST"));
        core.onDeviceEvent(exitEvent(entry)); assertEquals(SessionStatus.CLOSED, visit(entry).status());
        assertTrue(core.exitObservation(entry.sessionId()).orElseThrow().afterDeadline());
    }

    @Test void actualUnpaidLateExitIsRecordedWithoutInventingPaymentOrTravelCharges() throws Exception {
        setup("standard"); var entry = completedParking(); time.set(time.get().plus(Duration.ofMinutes(20)));
        var event = exitEvent(entry); core.onDeviceEvent(event);
        assertEquals(SessionStatus.CLOSED, visit(entry).status()); assertEquals(new BigDecimal("15.00"), visit(entry).amountDue());
        var evidence = core.exitObservation(entry.sessionId()).orElseThrow();
        assertEquals(new BigDecimal("15.00"), evidence.unpaidAtExit()); assertTrue(evidence.afterDeadline());
        assertTrue(core.getPayments(entry.sessionId()).isEmpty());
        // Same clock instant: audit ordering still proves settlement happened after the exit.
        core.pay(payment(entry)); assertEquals(new BigDecimal("0.00"), visit(entry).amountDue());
        assertEquals(evidence, core.exitObservation(entry.sessionId()).orElseThrow());
    }

    @Test void delayedExitUsesPaymentEvidenceAtThePhysicalObservationTime() throws Exception {
        setup("standard"); var entry = completedParking(); var physical = exitEvent(entry);
        time.set(time.get().plusSeconds(5)); core.pay(payment(entry));
        core.onDeviceEvent(physical);
        assertEquals(new BigDecimal("0.00"), visit(entry).amountDue());
        assertEquals(new BigDecimal("15.00"), core.exitObservation(entry.sessionId()).orElseThrow().unpaidAtExit());
    }

    @Test void exitAndPaymentDoNotTouchAReallocatedBay() throws Exception {
        setup("standard"); var first = completedParking(); var second = enter();
        assertEquals(first.spaceId(), second.spaceId());
        var before = core.getParkingSpaces("A").stream().filter(b -> b.spaceId().equals(second.spaceId())).findFirst().orElseThrow();
        core.pay(payment(first)); var event = exitEvent(first); core.onDeviceEvent(event); core.onDeviceEvent(event);
        assertEquals(before, core.getParkingSpaces("A").stream().filter(b -> b.spaceId().equals(second.spaceId())).findFirst().orElseThrow());
        assertEquals(SessionStatus.ASSIGNED, visit(second).status()); assertEquals(1, core.dashboard().activeSessions().size());
    }

    @Test void invalidExitEventsCannotCloseAVisit() throws Exception {
        setup("standard"); var entry = completedParking();
        var base = exitEvent(entry);
        for (var event : List.of(
                new DeviceEvent(UUID.randomUUID(), "unknown", base.type(), base.occurredAt(), entry.sessionId(), null, null, null),
                new DeviceEvent(UUID.randomUUID(), base.deviceId(), base.type(), base.occurredAt().plusSeconds(1), entry.sessionId(), null, null, null),
                new DeviceEvent(UUID.randomUUID(), base.deviceId(), base.type(), visit(entry).leaveSpaceTime().minusSeconds(1), entry.sessionId(), null, null, null),
                new DeviceEvent(UUID.randomUUID(), base.deviceId(), base.type(), base.occurredAt(), entry.sessionId(), entry.spaceId(), null, null),
                new DeviceEvent(UUID.randomUUID(), base.deviceId(), base.type(), base.occurredAt(), entry.sessionId(), null, new Vehicle("WRONG", "US"), null)))
            rejects(ErrorCode.INVALID_REQUEST, () -> core.onDeviceEvent(event));
        assertEquals(SessionStatus.AWAITING_EXIT, visit(entry).status());
        core.onDeviceEvent(base);
        rejects(ErrorCode.DUPLICATE_CONFLICT, () -> core.onDeviceEvent(new DeviceEvent(base.eventId(), base.deviceId(), base.type(), base.occurredAt(), entry.sessionId(), null, null, "changed")));
        rejects(ErrorCode.INVALID_STATE, () -> core.onDeviceEvent(exitEvent(entry)));
    }

    @Test void clockMovingBackDoesNotMakeAnAlreadyPaidVisitPayableAgain() throws Exception {
        setup("standard"); var entry = completedParking(); Instant left = clock.instant();
        time.set(left.plusSeconds(5)); core.pay(payment(entry)); time.set(left);
        assertEquals(new BigDecimal("0.00"), visit(entry).amountDue());
        rejects(ErrorCode.INVALID_STATE, () -> core.pay(payment(entry)));
    }

    @Test void authorizationRequiresTheCurrentLaneReadingAndPhysicalPassageRemainsSeparate() throws Exception {
        setup("standard");
        var first = settledShortStay();
        var other = settledShortStay();
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(first.sessionId(), "EAST"));
        assertFalse(gate.isOpen());
        assertEquals(first.sessionId(), core.readExitPlate("EAST", visit(first).plateNumber(), "US").sessionId());
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(other.sessionId(), "EAST"));
        rejects(ErrorCode.INVALID_REQUEST, () -> core.readExitPlate("EAST", "UNKNOWN", "US"));
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(first.sessionId(), "EAST"));
        core.readExitPlate("EAST", visit(first).plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST");
        assertTrue(gate.isOpen()); assertEquals(SessionStatus.AWAITING_EXIT, visit(first).status());
        core.onDeviceEvent(exitEvent(first));
        assertFalse(gate.isOpen()); assertEquals(SessionStatus.CLOSED, visit(first).status());
    }

    @Test void gateCannotAuthorizeTwoUnconfirmedVehicles() throws Exception {
        setup("standard"); var first = enter(); arrive(first); var second = enter(); arrive(second);
        leave(first); leave(second); core.pay(payment(first)); core.pay(payment(second));
        core.readExitPlate("EAST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST");
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(second.sessionId(), "EAST"));
        core.onDeviceEvent(exitEvent(first));
        core.readExitPlate("EAST", core.findSession(second.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(second.sessionId(), "EAST"); assertTrue(gate.isOpen());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void expiredAuthorizationReleasesGateAfterConfirmedClose(boolean restartGate) throws Exception {
        setup("standard"); var first = settledShortStay();
        core.readExitPlate("EAST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST");
        if (restartGate) { gate.stop(); gate.start(); assertFalse(gate.isOpen()); }
        var second = enter(); arrive(second);
        time.set(time.get().plus(Duration.ofMinutes(5))); leave(second); core.pay(payment(second));
        time.set(visit(first).exitDeadline().plusNanos(1));

        core.readExitPlate("EAST", core.findSession(second.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(second.sessionId(), "EAST");

        assertTrue(gate.isOpen()); assertEquals(SessionStatus.AWAITING_EXIT, visit(first).status());
        assertNull(visit(first).exitTime()); assertTrue(core.exitObservation(first.sessionId()).isEmpty());
        assertEquals(1, core.getPayments(first.sessionId()).size());
        rejects(ErrorCode.DEADLINE_EXCEEDED, () -> core.requestExit(first.sessionId(), "EAST"));
        core.onDeviceEvent(exitEvent(second)); assertEquals(SessionStatus.CLOSED, visit(second).status());
        assertFalse(gate.isOpen());
    }

    @Test void reconnectRetainsUnexpiredAuthorizationIncludingItsExactDeadline() throws Exception {
        setup("standard"); var first = settledShortStay(); var second = settledShortStay();
        core.readExitPlate("EAST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST"); gate.stop(); gate.start(); assertFalse(gate.isOpen());
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(second.sessionId(), "EAST"));
        time.set(visit(first).exitDeadline());
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(second.sessionId(), "EAST"));
        core.readExitPlate("EAST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST"); assertTrue(gate.isOpen());
        core.onDeviceEvent(exitEvent(first));
        core.readExitPlate("EAST", core.findSession(second.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(second.sessionId(), "EAST"); assertTrue(gate.isOpen());
    }

    @Test void differentVehicleCrossingKeepsPendingAuthorization() throws Exception {
        setup("standard"); var first = settledShortStay(); var second = enter(); arrive(second); leave(second);
        var third = settledShortStay();
        core.readExitPlate("EAST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST");
        var physical = exitEvent(second); core.onDeviceEvent(physical); core.onDeviceEvent(physical);

        assertEquals(SessionStatus.CLOSED, visit(second).status()); assertFalse(gate.isOpen());
        assertEquals(new BigDecimal("7.00"), core.exitObservation(second.sessionId()).orElseThrow().unpaidAtExit());
        assertEquals(SessionStatus.AWAITING_EXIT, visit(first).status());
        assertNull(visit(first).exitTime()); assertTrue(core.exitObservation(first.sessionId()).isEmpty());
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(third.sessionId(), "EAST"));
        core.readExitPlate("EAST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST"); assertTrue(gate.isOpen());
        core.onDeviceEvent(exitEvent(first));
        core.readExitPlate("EAST", core.findSession(third.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(third.sessionId(), "EAST"); assertTrue(gate.isOpen());
        // A replay of the earlier, different crossing cannot revoke the new owner's authorization.
        core.onDeviceEvent(physical); assertTrue(gate.isOpen());
    }

    @Test void crossingElsewhereReleasesOnlyTheObservedVisitsAuthorizations() throws Exception {
        setup("standard"); var first = settledShortStay(); var second = settledShortStay(); var third = settledShortStay();
        var westGate = new SimulatedGateDevice("gate-WEST", "WEST", clock, core);
        var westExit = new SimulatedExitSensor("exit-WEST", "WEST", clock, core);
        devices.add(westGate); devices.add(westExit); core.bindExitGate("WEST", westGate, westExit);
        westGate.start(); westExit.start();
        core.readExitPlate("EAST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "EAST");
        core.readExitPlate("WEST", visit(second).plateNumber(), "US");
        core.requestExit(second.sessionId(), "WEST");

        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), westExit.deviceId(), DeviceEventType.EXIT_DETECTED,
                clock.instant(), first.sessionId(), null, null, null));

        assertEquals(SessionStatus.CLOSED, visit(first).status());
        assertEquals(SessionStatus.AWAITING_EXIT, visit(second).status());
        assertFalse(gate.isOpen()); assertFalse(westGate.isOpen());
        assertEquals("WEST", core.exitObservation(first.sessionId()).orElseThrow().gateId());
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(third.sessionId(), "WEST"));
        core.readExitPlate("EAST", core.findSession(third.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(third.sessionId(), "EAST"); assertTrue(gate.isOpen());
        core.readExitPlate("WEST", core.findSession(second.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(second.sessionId(), "WEST"); assertTrue(westGate.isOpen());
    }

    @Test void failedCloseKeepsExpiredAuthorizationUntilAConfirmedRetry() throws Exception {
        setup("standard"); AtomicBoolean failClose = new AtomicBoolean(true);
        var hardware = new SimulatedGateDevice("gate-WEST", "WEST", clock, core);
        GateDevice flaky = new GateDevice() {
            @Override public String deviceId() { return hardware.deviceId(); }
            @Override public mia.parking.service.Subscription subscribe(DeviceEventListener listener) { return hardware.subscribe(listener); }
            @Override public void start() { hardware.start(); }
            @Override public void stop() { hardware.stop(); }
            @Override public void command(GateCommand command) {
                if (command == GateCommand.CLOSE && failClose.get()) throw new IllegalStateException("Injected close failure");
                hardware.command(command);
            }
        };
        var westExit = new SimulatedExitSensor("exit-WEST", "WEST", clock, core);
        devices.add(flaky); devices.add(westExit); core.bindExitGate("WEST", flaky, westExit); flaky.start(); westExit.start();
        var first = settledShortStay();
        core.readExitPlate("WEST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "WEST");
        var second = enter(); arrive(second);
        time.set(time.get().plus(Duration.ofMinutes(5))); leave(second); core.pay(payment(second));
        time.set(visit(first).exitDeadline().plusNanos(1));

        rejects(ErrorCode.DEVICE_FAILURE, () -> core.readExitPlate("WEST", visit(second).plateNumber(), "US"));
        rejects(ErrorCode.DEVICE_FAILURE, () -> core.requestExit(second.sessionId(), "WEST"));
        assertTrue(hardware.isOpen()); assertTrue(core.exitObservation(first.sessionId()).isEmpty());
        assertEquals(SessionStatus.AWAITING_EXIT, visit(second).status());
        failClose.set(false);
        core.readExitPlate("WEST", core.findSession(second.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(second.sessionId(), "WEST"); assertTrue(hardware.isOpen());
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), westExit.deviceId(), DeviceEventType.EXIT_DETECTED,
                clock.instant(), second.sessionId(), null, null, null));
        assertFalse(hardware.isOpen()); assertEquals(SessionStatus.AWAITING_EXIT, visit(first).status());
    }

    private EntryResult settledShortStay() {
        var entry = enter(); arrive(entry); leave(entry); core.pay(payment(entry)); return entry;
    }

    @Test void monitorRetriesFailedPhysicalClosureOnlyWhenNoOtherVehicleOwnsTheGate() throws Exception {
        setup("standard"); AtomicBoolean failClose = new AtomicBoolean(true);
        var hardware = new SimulatedGateDevice("retry-WEST", "WEST", clock, core);
        GateDevice flaky = new GateDevice() {
            @Override public String deviceId() { return hardware.deviceId(); }
            @Override public mia.parking.service.Subscription subscribe(DeviceEventListener listener) { return hardware.subscribe(listener); }
            @Override public void start() { hardware.start(); }
            @Override public void stop() { hardware.stop(); }
            @Override public void command(GateCommand command) {
                if (command == GateCommand.CLOSE && failClose.get()) throw new IllegalStateException("Injected retry failure");
                hardware.command(command);
            }
        };
        var sensor = new SimulatedExitSensor("retry-exit-WEST", "WEST", clock, core);
        devices.add(flaky); devices.add(sensor); core.bindExitGate("WEST", flaky, sensor); flaky.start(); sensor.start();
        var first = settledShortStay();
        core.readExitPlate("WEST", core.findSession(first.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(first.sessionId(), "WEST");
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), sensor.deviceId(), DeviceEventType.EXIT_DETECTED, clock.instant(), first.sessionId(), null, null, null));
        assertEquals(SessionStatus.CLOSED, visit(first).status()); core.checkTimeouts();
        assertTrue(core.getAlerts().stream().anyMatch(a -> a.type() == AlertView.Type.GATE_FAILURE && a.active()));
        var next = settledShortStay();
        core.readExitPlate("WEST", core.findSession(next.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(next.sessionId(), "WEST"); failClose.set(false);
        core.checkTimeouts(); assertTrue(hardware.isOpen()); // Old failure must not close the next vehicle's opening.
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), sensor.deviceId(), DeviceEventType.EXIT_DETECTED, clock.instant(), next.sessionId(), null, null, null));
        core.checkTimeouts(); assertFalse(hardware.isOpen());
        assertTrue(core.getAlerts().stream().noneMatch(a -> a.type() == AlertView.Type.GATE_FAILURE && a.active()));
    }

    @Test void aPhysicalCrossingElsewhereAlsoClosesTheVisitsPreviouslyAuthorizedGate() throws Exception {
        setup("standard"); var entry = completedParking(); core.pay(payment(entry));
        var westGate = new SimulatedGateDevice("gate-WEST", "WEST", clock, core);
        var westExit = new SimulatedExitSensor("exit-WEST", "WEST", clock, core);
        devices.add(westGate); devices.add(westExit); core.bindExitGate("WEST", westGate, westExit);
        westGate.start(); westExit.start();
        core.readExitPlate("EAST", core.findSession(entry.sessionId()).orElseThrow().plateNumber(), "US");
        core.requestExit(entry.sessionId(), "EAST");
        rejects(ErrorCode.INVALID_STATE, () -> core.requestExit(entry.sessionId(), "WEST"));
        core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), westExit.deviceId(), DeviceEventType.EXIT_DETECTED,
                clock.instant(), entry.sessionId(), null, null, null));
        assertFalse(gate.isOpen()); assertFalse(westGate.isOpen());
        assertEquals("WEST", core.exitObservation(entry.sessionId()).orElseThrow().gateId());
    }

    @Test void aRejectedGateCommandDoesNotBecomeAnExitAndCloseFailureDoesNotErasePhysicalEvidence() throws Exception {
        setup("standard"); var entry = completedParking(); core.pay(payment(entry));
        GateDevice broken = new GateDevice() {
            @Override public String deviceId() { return "broken-WEST"; }
            @Override public mia.parking.service.Subscription subscribe(DeviceEventListener listener) { return () -> {}; }
            @Override public void start() {}
            @Override public void stop() {}
            @Override public void command(GateCommand command) { throw new IllegalStateException("Injected command failure"); }
        };
        var westExit = new SimulatedExitSensor("exit-WEST", "WEST", clock, core); devices.add(westExit);
        core.bindExitGate("WEST", broken, westExit); westExit.start();
        core.reportDeviceStatus(new DeviceView(broken.deviceId(), DeviceView.DeviceType.GATE, "WEST", DeviceView.Status.ONLINE, clock.instant(), null));
        core.readExitPlate("WEST", visit(entry).plateNumber(), "US");
        rejects(ErrorCode.DEVICE_FAILURE, () -> core.requestExit(entry.sessionId(), "WEST"));
        assertEquals(SessionStatus.AWAITING_EXIT, visit(entry).status()); assertNull(visit(entry).exitTime());
        assertDoesNotThrow(() -> core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), westExit.deviceId(), DeviceEventType.EXIT_DETECTED,
                clock.instant(), entry.sessionId(), null, null, null)));
        assertEquals(SessionStatus.CLOSED, visit(entry).status()); assertTrue(core.exitObservation(entry.sessionId()).isPresent());
    }
}
