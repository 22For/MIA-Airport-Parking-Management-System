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
import mia.parking.dto.*;
import mia.parking.gui.ParkingViewListener;
import mia.parking.service.*;
import mia.parking.core.pricing.ConfiguredPricingService;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.core.persistence.*;

/** Core state with optional transactional persistence. Existing constructors retain isolated in-memory demos. */
public final class EntryParkingService implements ParkingService, DeviceEventHandler, mia.parking.device.DeviceStatusReporter {
    private final Map<String, DeviceView> devices = new LinkedHashMap<>();

    @Override public List<ZoneView> getZones() { return layout.zones(); }
    @Override public List<String> getGateIds() { return layout.gates(); }

    @Override public synchronized List<DeviceView> getDevices() { return List.copyOf(devices.values()); }

    @Override public void reportDeviceStatus(DeviceView device) {
        List<ParkingViewListener> observers;
        synchronized (this) {
            devices.put(device.deviceId(), device);
            observers = List.copyOf(listeners);
        }
        for (ParkingViewListener listener : observers) {
            try { listener.onDeviceStatusChanged(device); }
            catch (RuntimeException ex) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Device status listener failed", ex);
            }
        }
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
    private final Map<UUID,Accepted> accepted = new HashMap<>();
    private final Map<UUID, DeviceEvent> processedEvents = new HashMap<>();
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
        Objects.requireNonNull(store);
        var core = new EntryParkingService(layout, clock, pricing, arrivalWindow, exitGrace, Optional.empty());
        core.storedRevision = store.initialize(new ParkingSnapshot(ParkingSnapshot.CURRENT_VERSION,
                layout.toJson(), pricing.toJson(), arrivalWindow, exitGrace, List.copyOf(core.states.values()),
                List.of(), List.of(), List.of()));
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
                    snapshot.arrivalWindow(), snapshot.exitGrace(), Optional.empty());
            core.states.clear();
            snapshot.spaces().forEach(s -> core.states.put(s.spaceId(), s));
            snapshot.sessions().forEach(s -> core.sessions.put(s.sessionId(), s));
            snapshot.entries().forEach(e -> core.accepted.put(e.request().requestId(), new Accepted(e.request(), e.result())));
            snapshot.events().forEach(e -> core.processedEvents.put(e.eventId(), e));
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
            PricingConfig.DurationOption tariff = pricing == null ? null : pricing.resolveOption(request);
            if (pricing == null && request.selectedTariffOptionId() != null)
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "No pricing configuration is connected");
            if (!halls().contains(request.hall()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown hall: " + request.hall());
            UUID userId = null;
            if (request.membershipNumber() != null) {
                if (memberships == null || !memberships.isValid(request.membershipNumber()))
                    throw new ParkingException(ErrorCode.INVALID_REQUEST, "Membership could not be validated");
                userId = memberships.findRegisteredUser(request.membershipNumber()).map(RegisteredUser::userId).orElse(null);
            }
            // Selection and reservation share one lock: two callers cannot claim the same free bay.
            AirportLayout.Bay bay = layout.bays().stream().filter(b -> available(b, request))
                    .min(Comparator.<AirportLayout.Bay>comparingInt(b -> b.group().distancesToHalls().get(request.hall().id()))
                            .thenComparing(b -> b.space().spaceId()))
                    .orElseThrow(() -> new ParkingException(ErrorCode.NO_SPACE_AVAILABLE, "No matching enabled free space"));
            String id = bay.space().spaceId();
            Instant now = clock.instant(), deadline = now.plus(arrivalWindow);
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
            persist(new CoreStore.Change(reserved, session, new ParkingSnapshot.AcceptedEntry(request, result), null));
            states.put(id, reserved);
            sessions.put(visit, session);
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
        publish();
        for (ParkingViewListener listener : listeners) {
            try { listener.onDeviceEvent(event); }
            catch (RuntimeException ex) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Device event listener failed", ex);
            }
        }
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
                s.exitTime(), pricing == null ? BigDecimal.ZERO : pricing.calculateCharge(s, asOf), currency);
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
        return new DashboardView(now, spaces, sessions.values().stream().map(s -> view(s, now)).toList());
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
        throw new ParkingException(ErrorCode.INVALID_STATE, "Payment is unavailable in the entry milestone");
    }
}
