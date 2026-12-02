/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import mia.parking.domain.*;
import mia.parking.device.DeviceEvent;
import mia.parking.device.GateDevice;
import mia.parking.device.ExitSensor;
import mia.parking.dto.*;
import mia.parking.gui.ParkingViewListener;
import mia.parking.service.*;
import mia.parking.core.pricing.ConfiguredPricingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.core.pricing.ChargeBreakdown;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.persistence.*;
import mia.parking.core.payment.CardPaymentSimulator;

/** Core state with optional transactional persistence. Existing constructors retain isolated in-memory demos. */
public final class EntryParkingService implements ParkingService, DeviceEventHandler, mia.parking.device.DeviceStatusReporter {
    private final Map<String, DeviceView> devices = new LinkedHashMap<>();

    @Override public List<ZoneView> getZones() { return layout.zones(); }
    @Override public List<String> getGateIds() { return layout.gates(); }

    @Override public synchronized List<DeviceView> getDevices() { return List.copyOf(devices.values()); }

    @Override public synchronized void reportDeviceStatus(DeviceView device) {
        devices.put(device.deviceId(), device);
    }
    private record Accepted(EntryRequest request, EntryResult result) {}
    private final AirportLayout layout;
    private final Clock clock;
    private final Duration defaultDuration;
    private final Duration arrivalWindow;
    private final Duration exitGrace;
    private final Currency currency;
    private final ConfiguredPricingService pricing;
    private CoreStore store;
    private long storedRevision;
    private boolean persistenceFailed;
    private final MembershipService memberships;
    private final Map<String,ParkingSpaceState> states = new LinkedHashMap<>();
    private final Map<UUID,ParkingSession> sessions = new LinkedHashMap<>();
    private final Map<UUID, MembershipEligibility> sessionEligibility = new LinkedHashMap<>();
    private final Map<UUID,Accepted> accepted = new HashMap<>();
    private final Map<UUID, DeviceEvent> processedEvents = new HashMap<>();
    private final Map<UUID, ParkingSnapshot.AcceptedPayment> payments = new LinkedHashMap<>();
    private final Map<UUID, ParkingSnapshot.ObservedExit> exits = new LinkedHashMap<>();
    private long financialSequence;
    private record ExitBinding(GateDevice gate, ExitSensor sensor) {}
    private final Map<String, ExitBinding> exitBindings = new LinkedHashMap<>();
    private final Map<String, UUID> openPassages = new HashMap<>();
    private CardPaymentSimulator paymentSimulator = CardPaymentSimulator.approving();
    private final List<ParkingViewListener> listeners = new CopyOnWriteArrayList<>();

    /** Pass Optional.empty() for the standalone visitor-only demonstration. */
    public EntryParkingService(AirportLayout layout, Clock clock, Duration defaultDuration,
            Duration arrivalWindow, Currency currency, Optional<MembershipService> memberships) {
        this(layout, clock, defaultDuration, arrivalWindow, Duration.ofMinutes(15), currency, memberships);
    }

    /** Exit grace starts at the sensor's departure time, including for delayed reports. */
    public EntryParkingService(AirportLayout layout, Clock clock, Duration defaultDuration,
            Duration arrivalWindow, Duration exitGrace, Currency currency, Optional<MembershipService> memberships) {
        this(layout, clock, defaultDuration, arrivalWindow, exitGrace, currency, memberships, null);
    }

    /** Configured visitor billing; reuse this instance for GUI and device callbacks. */
    public EntryParkingService(AirportLayout layout, Clock clock, PricingConfig pricingConfig,
            Duration arrivalWindow, Duration exitGrace, Optional<MembershipService> memberships) {
        this(layout, clock, pricingConfig.defaultOption().duration(), arrivalWindow, exitGrace,
                pricingConfig.currency(), memberships, pricingConfig);
    }

    private EntryParkingService(AirportLayout layout, Clock clock, Duration defaultDuration,
            Duration arrivalWindow, Duration exitGrace, Currency currency, Optional<MembershipService> memberships,
            PricingConfig pricingConfig) {
        this.exitGrace = positive(exitGrace);
        this.layout = Objects.requireNonNull(layout);
        this.clock = Objects.requireNonNull(clock);
        this.defaultDuration = positive(defaultDuration);
        this.arrivalWindow = positive(arrivalWindow);
        this.currency = Objects.requireNonNull(currency);
        this.pricing = pricingConfig == null ? null : new ConfiguredPricingService(pricingConfig);
        this.memberships = memberships.orElse(null);
        for (AirportLayout.Bay bay : layout.bays()) {
            String id = bay.space().spaceId();
            states.put(id, new ParkingSpaceState(id, OccupancyStatus.FREE,
                    OperationalStatus.ENABLED, null, 0, clock.instant()));
        }
    }

    /** First installation only. Duplicate initialization fails without replacing the existing deployment. */
    public static EntryParkingService initialize(CoreStore store, AirportLayout layout, Clock clock,
            PricingConfig pricing, Duration arrivalWindow, Duration exitGrace) {
        return initialize(store, layout, clock, pricing, arrivalWindow, exitGrace, new MemberDirectory(List.of(), clock));
    }

    /** Install verified member data once; later restarts restore it and per-visit evidence from MySQL. */
    public static EntryParkingService initialize(CoreStore store, AirportLayout layout, Clock clock,
            PricingConfig pricing, Duration arrivalWindow, Duration exitGrace, MemberDirectory members) {
        Objects.requireNonNull(store);
        members.validateAgainst(pricing);
        var core = new EntryParkingService(layout, clock, pricing, arrivalWindow, exitGrace, Optional.of(members));
        core.storedRevision = store.initialize(new ParkingSnapshot(ParkingSnapshot.CURRENT_VERSION,
                layout.toJson(), pricing.toJson(), arrivalWindow, exitGrace, List.copyOf(core.states.values()),
                List.of(), List.of(), List.of(), List.of(), List.of(), members.profiles(), List.of()));
        core.store = store;
        return core;
    }

    /** Normal/crash restart reads only committed database data, including the original tariff evidence. */
    public static EntryParkingService recover(CoreStore store, Clock clock) {
        var saved = Objects.requireNonNull(store).load().orElseThrow(() ->
                new PersistenceException("No deployment exists; initialize it explicitly first"));
        ParkingSnapshot snapshot = saved.snapshot();
        try {
            AirportLayout layout = AirportLayout.fromJson(snapshot.airportJson());
            PricingConfig pricing = PricingConfig.fromJson(snapshot.pricingJson());
            SnapshotValidator.validate(snapshot, layout, pricing);
            var core = new EntryParkingService(layout, clock, pricing,
                    snapshot.arrivalWindow(), snapshot.exitGrace(), Optional.of(new MemberDirectory(snapshot.members(), clock)));
            core.states.clear();
            snapshot.spaces().forEach(s -> core.states.put(s.spaceId(), s));
            snapshot.sessions().forEach(s -> core.sessions.put(s.sessionId(), s));
            snapshot.sessionEligibility().forEach(e -> core.sessionEligibility.put(e.sessionId(), e.eligibility()));
            snapshot.entries().forEach(e -> core.accepted.put(e.request().requestId(), new Accepted(e.request(), e.result())));
            snapshot.events().forEach(e -> core.processedEvents.put(e.eventId(), e));
            snapshot.payments().forEach(p -> core.payments.put(p.request().requestId(), p));
            snapshot.exits().forEach(e -> core.exits.put(e.sessionId(), e));
            core.financialSequence = Math.max(snapshot.payments().stream().mapToLong(ParkingSnapshot.AcceptedPayment::sequence).max().orElse(0),
                    snapshot.exits().stream().mapToLong(ParkingSnapshot.ObservedExit::sequence).max().orElse(0));
            core.storedRevision = saved.revision();
            core.store = store;
            // Devices must report fresh status after reconnecting; old ONLINE reports are never restored.
            return core;
        } catch (Exception ex) { throw new PersistenceException("Saved deployment is invalid; no parking state was reset", ex); }
    }

    private void ensureUsable() {
        if (persistenceFailed) throw new PersistenceException("Storage outcome requires recovery; reopen Core before continuing");
    }

    private void persist(CoreStore.Change change) {
        if (store == null) return;
        try { storedRevision = store.commit(storedRevision, change); }
        catch (RuntimeException ex) {
            // A network failure during COMMIT may have an unknown outcome. Do not guess or keep mutating a stale cache.
            persistenceFailed = true;
            throw ex;
        }
    }

    private static Duration positive(Duration value) {
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException("Expected positive duration");
        return value;
    }

    public List<Hall> halls() { return layout.halls(); }

    @Override public Optional<PricingCatalogView> pricingCatalog() {
        return pricing == null ? Optional.empty() : Optional.of(pricing.catalog());
    }

    @Override public EntryResult enter(EntryRequest request) {
        Objects.requireNonNull(request);
        EntryResult result;
        synchronized (this) {
            ensureUsable();
            Accepted prior = accepted.get(request.requestId());
            if (prior != null) {
                if (!prior.request().equals(request))
                    throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "Request ID reused with new data");
                return prior.result();
            }
            Instant now = clock.instant();
            MembershipEligibility eligibility = null;
            UUID userId = null;
            if (request.membershipNumber() != null) {
                if (memberships == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "No verified membership source is connected");
                if (pricing != null) {
                    eligibility = memberships.findEligibility(request.membershipNumber(), now).orElseThrow(() ->
                            new ParkingException(ErrorCode.INVALID_REQUEST, "Membership is unknown, inactive or unverified"));
                    if (!eligibility.validAt(now) || !eligibility.membershipNumber().equals(request.membershipNumber()))
                        throw new ParkingException(ErrorCode.INVALID_REQUEST, "Member source returned mismatched/inactive eligibility");
                    userId = eligibility.userId();
                    if (!Objects.equals(userId, memberships.findRegisteredUser(request.membershipNumber()).map(RegisteredUser::userId).orElse(null)))
                        throw new ParkingException(ErrorCode.INVALID_REQUEST, "Member source returned mismatched registered-user identity");
                } else {
                    if (!memberships.isValid(request.membershipNumber()))
                        throw new ParkingException(ErrorCode.INVALID_REQUEST, "Membership could not be validated");
                    userId = memberships.findRegisteredUser(request.membershipNumber()).map(RegisteredUser::userId).orElse(null);
                }
            }
            PricingConfig.DurationOption tariff = pricing == null ? null : pricing.resolveOption(request, eligibility);
            if (pricing == null && request.selectedTariffOptionId() != null)
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "No pricing configuration is connected");
            if (!halls().contains(request.hall()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown hall: " + request.hall());
            // Selection and reservation share one lock: two callers cannot claim the same free bay.
            AirportLayout.Bay bay = layout.bays().stream().filter(b -> available(b, request))
                    .min(Comparator.<AirportLayout.Bay>comparingInt(b -> b.group().distancesToHalls().get(request.hall().id()))
                            .thenComparing(b -> b.space().spaceId()))
                    .orElseThrow(() -> new ParkingException(ErrorCode.NO_SPACE_AVAILABLE, "No matching enabled free space"));
            String id = bay.space().spaceId();
            Instant deadline = now.plus(arrivalWindow);
            UUID visit = UUID.randomUUID();
            Duration planned = tariff != null ? tariff.duration()
                    : request.requestedDuration() == null ? defaultDuration : request.requestedDuration();
            ParkingSession session = new ParkingSession(visit, request.vehicle(), userId, request.membershipNumber(),
                    request.flightNumber(), request.hall(), request.airline(), planned, request.chargingRequired(),
                    request.accessibilityRequired(), id, SessionStatus.ASSIGNED, now, deadline, null, null, null, null,
                    pricing == null ? null : pricing.catalog().schemeId(), tariff == null ? null : tariff.id());
            result = new EntryResult(visit, id, "Zone " + bay.space().zone() + ", floor " + bay.space().floor()
                    + ", group " + bay.group().groupId() + ", space " + id, deadline, planned);
            ParkingSpaceState reserved = new ParkingSpaceState(id, OccupancyStatus.RESERVED, OperationalStatus.ENABLED,
                    visit, states.get(id).version() + 1, now);
            persist(new CoreStore.Change(reserved, session, new ParkingSnapshot.AcceptedEntry(request, result), null, null, null,
                    eligibility == null ? null : new ParkingSnapshot.SessionEligibility(visit, eligibility)));
            states.put(id, reserved);
            sessions.put(visit, session);
            if (eligibility != null) sessionEligibility.put(visit, eligibility);
            accepted.put(request.requestId(), new Accepted(request, result));
        }
        publish();
        return result;
    }

    @Override public void onDeviceEvent(DeviceEvent event) {
        Objects.requireNonNull(event);
        synchronized (this) {
            ensureUsable();
            DeviceEvent prior = processedEvents.get(event.eventId());
            if (prior != null) {
                if (prior.equals(event)) return;
                throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "Event ID reused with different data");
            }
            if (event.type() == DeviceEventType.EXIT_DETECTED) {
                applyPhysicalExit(event);
            } else applyBayEvent(event);
        }
        publish();
    }

    private void applyBayEvent(DeviceEvent event) {
        boolean leaving = event.type() == DeviceEventType.SPACE_LEFT;
        if ((!leaving && event.type() != DeviceEventType.SPACE_ARRIVED) || event.sessionId() == null
                || event.spaceId() == null || event.spaceId().isBlank())
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Expected a bay arrival or departure with session and space IDs");
        ParkingSession visit = sessions.get(event.sessionId());
        if (visit == null) throw new ParkingException(ErrorCode.NOT_FOUND, "Unknown parking session");
        DeviceView sensor = devices.get(event.deviceId());
        if (sensor == null || sensor.deviceType() != DeviceView.DeviceType.SPACE_SENSOR
                || !sensor.locationId().equals(event.spaceId()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Sensor is not registered for this space");
        ParkingSpaceState bay = states.get(event.spaceId());
        if (!visit.spaceId().equals(event.spaceId()) || bay == null || !visit.sessionId().equals(bay.sessionId()))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Bay does not belong to this session");
        if (visit.status() != (leaving ? SessionStatus.PARKED : SessionStatus.ASSIGNED)
                || bay.occupancy() != (leaving ? OccupancyStatus.OCCUPIED : OccupancyStatus.RESERVED))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Unexpected event for current parking state");
        Instant observed = event.occurredAt();
        Instant now = clock.instant();
        if (!leaving && observed.isAfter(visit.arrivalDeadline()))
            throw new ParkingException(ErrorCode.DEADLINE_EXCEEDED, "Vehicle arrived after the deadline");
        if (observed.isBefore(leaving ? visit.parkingStartTime() : visit.entryTime()) || observed.isAfter(now))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Sensor timestamp outside observation window");

        // Commit both snapshots together; a replay must not restart the parking clock.
        ParkingSession updatedVisit = new ParkingSession(visit.sessionId(), visit.vehicle(), visit.registeredUserId(),
                visit.membershipNumber(), visit.flightNumber(), visit.hall(), visit.airline(), visit.plannedDuration(),
                visit.chargingRequired(), visit.accessibilityRequired(), visit.spaceId(),
                leaving ? SessionStatus.AWAITING_EXIT : SessionStatus.PARKED, visit.entryTime(), visit.arrivalDeadline(),
                leaving ? visit.parkingStartTime() : observed, leaving ? observed : null,
                leaving ? observed.plus(exitGrace) : null, null, visit.pricingSchemeId(), visit.selectedTariffOptionId());
        ParkingSpaceState updatedBay = new ParkingSpaceState(bay.spaceId(),
                leaving ? OccupancyStatus.FREE : OccupancyStatus.OCCUPIED, bay.operation(),
                leaving ? null : visit.sessionId(), bay.version() + 1, now);
        persist(new CoreStore.Change(updatedBay, updatedVisit, null, event));
        sessions.put(visit.sessionId(), updatedVisit);
        states.put(bay.spaceId(), updatedBay);
        processedEvents.put(event.eventId(), event);
    }

    private boolean available(AirportLayout.Bay bay, EntryRequest request) {
        ParkingSpace space = bay.space();
        ParkingSpaceState state = states.get(space.spaceId());
        return state.operation() == OperationalStatus.ENABLED && state.occupancy() == OccupancyStatus.FREE
                && (!request.chargingRequired() || space.chargingAvailable())
                && (!request.accessibilityRequired() || space.accessible());
    }

    @Override public synchronized Optional<SessionView> findSession(UUID id) {
        ensureUsable();
        Instant now = clock.instant();
        return Optional.ofNullable(sessions.get(id)).map(s -> view(s, now));
    }

    private SessionView view(ParkingSession s, Instant asOf) {
        return new SessionView(s.sessionId(), s.vehicle().plateNumber(), s.spaceId(), s.status(),
                s.entryTime(), s.arrivalDeadline(), s.parkingStartTime(), s.leaveSpaceTime(), s.exitDeadline(),
                s.exitTime(), remainingDue(s, asOf), currency);
    }

    @Override public synchronized DashboardView dashboard() {
        ensureUsable();
        Instant now = clock.instant();
        List<SpaceView> spaces = new ArrayList<>();
        for (AirportLayout.Bay b : layout.bays()) {
            ParkingSpace s = b.space();
            ParkingSpaceState state = states.get(s.spaceId());
            spaces.add(new SpaceView(s.spaceId(), s.hall(), s.zone(), s.floor(), s.chargingAvailable(),
                    s.accessible(), state.occupancy(), state.operation(), state.version(), b.group().groupId()));
        }
        return new DashboardView(now, spaces, sessions.values().stream()
                .filter(s -> s.status() != SessionStatus.CLOSED && s.status() != SessionStatus.CANCELLED)
                .map(s -> view(s, now)).toList());
    }

    @Override public void setSpaceOperation(String id, OperationalStatus operation) {
        synchronized (this) {
            ensureUsable();
            ParkingSpaceState s = states.get(id);
            if (s == null) throw new ParkingException(ErrorCode.NOT_FOUND, "Unknown space: " + id);
            if (s.operation() == operation) return;
            ParkingSpaceState changed = new ParkingSpaceState(id, s.occupancy(), operation, s.sessionId(), s.version()+1, clock.instant());
            persist(new CoreStore.Change(changed, null, null, null));
            states.put(id, changed);
        }
        publish();
    }

    @Override public Subscription subscribe(ParkingViewListener listener) {
        listeners.add(Objects.requireNonNull(listener));
        return () -> listeners.remove(listener);
    }

    private void publish() {
        if (listeners.isEmpty()) return;
        DashboardView snapshot = dashboard();
        for (ParkingViewListener listener : listeners) {
            try { listener.onDashboardChanged(snapshot); }
            catch (RuntimeException ex) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "Dashboard listener failed", ex);
            }
        }
    }

    @Override public PaymentResult pay(PaymentRequest request) {
        Objects.requireNonNull(request);
        PaymentResult result;
        synchronized (this) {
            ensureUsable();
            var prior = payments.get(request.requestId());
            if (prior != null) {
                if (!prior.request().equals(request))
                    throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "Payment request ID reused with new data");
                return prior.result();
            }
            ParkingSession visit = requireSession(request.sessionId());
            if (pricing == null || (visit.status() != SessionStatus.AWAITING_EXIT && visit.status() != SessionStatus.CLOSED))
                throw new ParkingException(ErrorCode.INVALID_STATE, "Payment requires a priced visit after leaving its bay");
            Instant now = clock.instant();
            if (now.isBefore(visit.leaveSpaceTime()))
                throw new ParkingException(ErrorCode.INVALID_STATE, "Clock precedes the bay departure");
            BigDecimal due = remainingDue(visit, now);
            if (due.signum() == 0) throw new ParkingException(ErrorCode.INVALID_STATE, "No unpaid balance");
            if (!currency.equals(request.currency()) || request.amount().compareTo(due) != 0)
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Pay the exact current balance in the configured currency");
            if (request.method() != PaymentMethod.CARD)
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "This visitor simulation accepts CARD only; cash is not accepted");
            boolean approved = paymentSimulator.approve(request);
            UUID id = UUID.randomUUID();
            PaymentStatus status = approved ? PaymentStatus.PAID : PaymentStatus.FAILED;
            Payment payment = new Payment(id, visit.sessionId(), due, currency, PaymentMethod.CARD, status,
                    approved ? now : null, "SIMULATED-" + (approved ? "APPROVED-" : "DECLINED-") + request.requestId());
            result = new PaymentResult(id, status, approved ? due.subtract(due) : due, currency,
                    approved ? "SIMULATED CARD RECEIPT " + id + " | " + currency + " " + due.toPlainString() : null);
            var acceptedPayment = new ParkingSnapshot.AcceptedPayment(request, payment, result, now, Math.incrementExact(financialSequence));
            persist(new CoreStore.Change(null, null, null, null, acceptedPayment, null));
            payments.put(request.requestId(), acceptedPayment);
            financialSequence = acceptedPayment.sequence();
        }
        publish();
        return result;
    }

    /** A-owned classroom hook. It must make a local decision only, never call a real payment provider. */
    public synchronized void setCardPaymentSimulator(CardPaymentSimulator simulator) {
        ensureUsable();
        paymentSimulator = Objects.requireNonNull(simulator);
    }

    @Override public synchronized List<Payment> getPayments(UUID sessionId) {
        ensureUsable(); requireSession(sessionId);
        return payments.values().stream().filter(p -> p.payment().sessionId().equals(sessionId))
                .sorted(Comparator.comparingLong(ParkingSnapshot.AcceptedPayment::sequence))
                .map(ParkingSnapshot.AcceptedPayment::payment).toList();
    }

    /** Composition explicitly assigns an exit role; neither Gate ID spelling nor list position implies one. */
    public synchronized void bindExitGate(String gateId, GateDevice gate, ExitSensor sensor) {
        ensureUsable(); Objects.requireNonNull(gate); Objects.requireNonNull(sensor);
        if (!layout.gates().contains(gateId) || gate.deviceId().equals(sensor.deviceId()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Invalid exit gate/device binding");
        var existing = exitBindings.get(gateId);
        if (existing != null && existing.gate() == gate && existing.sensor() == sensor) return;
        if (existing != null || exitBindings.values().stream().anyMatch(b ->
                b.gate().deviceId().equals(gate.deviceId()) || b.sensor().deviceId().equals(sensor.deviceId())
                || b.gate().deviceId().equals(sensor.deviceId()) || b.sensor().deviceId().equals(gate.deviceId())))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Exit gate/device is already bound");
        exitBindings.put(gateId, new ExitBinding(gate, sensor));
    }

    @Override public synchronized void requestExit(UUID sessionId, String gateId) {
        ensureUsable();
        ParkingSession visit = requireSession(sessionId);
        if (pricing == null || visit.status() != SessionStatus.AWAITING_EXIT)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Exit requires a priced visit awaiting physical exit");
        Instant now = clock.instant();
        if (now.isBefore(visit.leaveSpaceTime()))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Clock precedes the bay departure");
        if (remainingDue(visit, now).signum() > 0)
            throw new ParkingException(ErrorCode.PAYMENT_REQUIRED, "Settle the parking balance before opening the exit gate");
        if (now.isAfter(visit.exitDeadline()))
            throw new ParkingException(ErrorCode.DEADLINE_EXCEEDED, "Exit deadline exceeded; automatic opening is blocked");
        ExitBinding binding = exitBindings.get(gateId);
        if (binding == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "No explicit exit binding for this Gate ID");
        requireDevice(binding.gate().deviceId(), DeviceView.DeviceType.GATE, gateId, true);
        requireDevice(binding.sensor().deviceId(), DeviceView.DeviceType.EXIT_SENSOR, gateId, true);
        UUID inProgress = openPassages.get(gateId);
        if (inProgress != null && now.isAfter(requireSession(inProgress).exitDeadline())) {
            // Reconnection is not an exit observation. Retire expired permission only after CLOSE succeeds.
            try { binding.gate().command(GateCommand.CLOSE); }
            catch (RuntimeException ex) {
                throw new ParkingException(ErrorCode.DEVICE_FAILURE,
                        "Cannot release expired authorization: exit gate rejected CLOSE: " + binding.gate().deviceId());
            }
            openPassages.remove(gateId, inProgress);
            inProgress = null;
        }
        if (inProgress != null && !inProgress.equals(sessionId))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Another passage is already awaiting confirmation at this gate");
        if (openPassages.entrySet().stream().anyMatch(e -> !e.getKey().equals(gateId) && e.getValue().equals(sessionId)))
            throw new ParkingException(ErrorCode.INVALID_STATE, "This visit already has an open passage at another gate");
        try { binding.gate().command(GateCommand.OPEN); }
        catch (RuntimeException ex) {
            throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Exit gate rejected OPEN: " + binding.gate().deviceId());
        }
        openPassages.put(gateId, sessionId);
        // Opening is permission, not evidence that a vehicle actually crossed the exit.
    }

    /** A-owned audit query; unpaid/late physical departures remain visible even after later settlement. */
    public synchronized Optional<ParkingSnapshot.ObservedExit> exitObservation(UUID sessionId) {
        ensureUsable(); requireSession(sessionId);
        return Optional.ofNullable(exits.get(sessionId));
    }

    private ParkingSession requireSession(UUID id) {
        ParkingSession visit = sessions.get(Objects.requireNonNull(id));
        if (visit == null) throw new ParkingException(ErrorCode.NOT_FOUND, "Unknown parking session");
        return visit;
    }

    private BigDecimal remainingDue(ParkingSession visit, Instant asOf) {
        BigDecimal charge = pricing == null ? BigDecimal.ZERO : pricing.calculateCharge(visit, asOf, sessionEligibility.get(visit.sessionId()));
        BigDecimal paid = payments.values().stream().map(ParkingSnapshot.AcceptedPayment::payment)
                .filter(p -> p.sessionId().equals(visit.sessionId()) && p.status() == PaymentStatus.PAID)
                .map(Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return charge.subtract(paid);
    }

    private void requireDevice(String deviceId, DeviceView.DeviceType type, String location, boolean online) {
        DeviceView device = devices.get(deviceId);
        if (device == null || device.deviceType() != type || !device.locationId().equals(location))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Device status does not match the explicit exit binding");
        if (online && device.operationalStatus() != DeviceView.Status.ONLINE)
            throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Exit device is not ONLINE: " + deviceId);
    }

    private void applyPhysicalExit(DeviceEvent event) {
        if (event.sessionId() == null || event.spaceId() != null)
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Expected an exit observation with session ID and no bay ID");
        ParkingSession visit = requireSession(event.sessionId());
        if (visit.status() != SessionStatus.AWAITING_EXIT)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Visit is not awaiting physical exit");
        var bindingEntry = exitBindings.entrySet().stream()
                .filter(e -> e.getValue().sensor().deviceId().equals(event.deviceId())).findFirst()
                .orElseThrow(() -> new ParkingException(ErrorCode.INVALID_REQUEST, "Sensor has no explicit exit binding"));
        String gateId = bindingEntry.getKey();
        requireDevice(event.deviceId(), DeviceView.DeviceType.EXIT_SENSOR, gateId, false);
        Instant observed = event.occurredAt();
        if (observed.isBefore(visit.leaveSpaceTime()) || observed.isAfter(clock.instant())
                || (event.vehicle() != null && !event.vehicle().equals(visit.vehicle())))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Exit observation does not match this visit/time window");
        var closed = new ParkingSession(visit.sessionId(), visit.vehicle(), visit.registeredUserId(),
                visit.membershipNumber(), visit.flightNumber(), visit.hall(), visit.airline(), visit.plannedDuration(),
                visit.chargingRequired(), visit.accessibilityRequired(), visit.spaceId(), SessionStatus.CLOSED,
                visit.entryTime(), visit.arrivalDeadline(), visit.parkingStartTime(), visit.leaveSpaceTime(),
                visit.exitDeadline(), observed, visit.pricingSchemeId(), visit.selectedTariffOptionId());
        BigDecimal paidAtObservation = payments.values().stream().map(ParkingSnapshot.AcceptedPayment::payment)
                .filter(p -> p.sessionId().equals(visit.sessionId()) && p.status() == PaymentStatus.PAID
                        && !p.paidAt().isAfter(observed))
                .map(Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal fee = pricing == null ? BigDecimal.ZERO : pricing.calculateCharge(visit, observed, sessionEligibility.get(visit.sessionId()));
        var evidence = new ParkingSnapshot.ObservedExit(event.eventId(), visit.sessionId(), gateId,
                fee.subtract(paidAtObservation), currency, observed.isAfter(visit.exitDeadline()), Math.incrementExact(financialSequence));
        // Never rewrite the freed bay: it may already belong to a different vehicle.
        persist(new CoreStore.Change(null, closed, null, event, null, evidence));
        sessions.put(visit.sessionId(), closed);
        processedEvents.put(event.eventId(), event);
        exits.put(visit.sessionId(), evidence);
        financialSequence = evidence.sequence();
        Set<String> closeGates = new LinkedHashSet<>();
        closeGates.add(gateId);
        openPassages.forEach((id, pendingVisit) -> { if (pendingVisit.equals(visit.sessionId())) closeGates.add(id); });
        for (String id : closeGates) {
            // Close the observed gate, but a different vehicle's crossing does not revoke its owner's permission.
            openPassages.remove(id, visit.sessionId());
            try { exitBindings.get(id).gate().command(GateCommand.CLOSE); }
            catch (RuntimeException ex) {
                // Physical evidence is durable even if the hardware cannot acknowledge closure.
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Exit recorded, but gate CLOSE failed for " + id, ex);
            }
        }
    }

    /** A-owned explanation for demonstrations/audits. GUI continues to use the approved SessionView balance. */
    public synchronized ChargeBreakdown chargeDetails(UUID sessionId) {
        ensureUsable();
        if (pricing == null) throw new ParkingException(ErrorCode.INVALID_STATE, "No pricing configuration is connected");
        return pricing.explain(requireSession(sessionId), clock.instant(), sessionEligibility.get(sessionId));
    }
}
