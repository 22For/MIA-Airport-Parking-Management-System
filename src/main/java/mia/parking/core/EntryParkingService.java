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
import mia.parking.core.pricing.ObservedParking;
import mia.parking.core.pricing.ParkingTime;
import mia.parking.core.membership.MemberDirectory;
import mia.parking.core.membership.MemberRegistry;
import mia.parking.core.persistence.*;
import mia.parking.core.payment.CardPaymentSimulator;
import mia.parking.core.payment.SubscriptionPaymentSimulator;

/** Core state with optional transactional persistence. Existing constructors retain isolated in-memory demos. */
public final class EntryParkingService implements ParkingService, MembershipManagementService, CoreOperationsService, DeviceEventHandler, mia.parking.device.DeviceStatusReporter {
    private final Map<String, DeviceView> devices = new LinkedHashMap<>();
    private final List<SecurityNotice> pendingSecurityNotices = new ArrayList<>();

    @Override public Optional<String> airportName() { return layout.airportName(); }
    @Override public List<ZoneView> getZones() { return layout.zones(); }
    @Override public List<String> getGateIds() { return layout.gates(); }

    @Override public synchronized List<DeviceView> getDevices() { return List.copyOf(devices.values()); }

    @Override public void reportDeviceStatus(DeviceView device) {
        Objects.requireNonNull(device);
        List<ParkingViewListener> observers;
        boolean notify = false;
        synchronized (this) {
            ensureUsable();
            if (device.operationalStatus() == DeviceView.Status.FAULT) { applyFault(device, null); notify = true; }
            else if (device.operationalStatus() == DeviceView.Status.ONLINE) {
                var resolved = resolveAlerts(AlertView.Type.DEVICE_FAULT, null, device.deviceId(), clock.instant());
                if (!resolved.isEmpty()) { saveAlerts(resolved); notify = true; }
            }
            devices.put(device.deviceId(), device);
            if (device.operationalStatus() != DeviceView.Status.ONLINE)
                exitBindings.forEach((gate, binding) -> {
                    if (binding.sensor().deviceId().equals(device.deviceId()) || binding.gate().deviceId().equals(device.deviceId()))
                        exitApproaches.remove(gate);
                });
            if (device.operationalStatus() == DeviceView.Status.OFFLINE || device.operationalStatus() == DeviceView.Status.FAULT)
                entranceBindings.forEach((id, binding) -> { if (binding.gate().deviceId().equals(device.deviceId())) entrancePassages.remove(id); });
            // Device health has its own callback. Only faults and alert resolution
            // change the parking snapshot during a device status report.
            observers = List.copyOf(listeners);
        }
        if (notify) publish();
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
    private final PricingConfig pricingConfig;
    private CoreStore store;
    private long storedRevision;
    private boolean persistenceFailed;
    private MembershipService memberships;
    private MemberRegistry memberRegistry;
    private SubscriptionPaymentSimulator subscriptionSimulator = SubscriptionPaymentSimulator.approving();
    private final Map<UUID, AlertView> alerts = new LinkedHashMap<>();
    private final Map<String,ParkingSpaceState> states = new LinkedHashMap<>();
    private final Map<UUID,ParkingSession> sessions = new LinkedHashMap<>();
    private final Map<UUID, MembershipEligibility> sessionEligibility = new LinkedHashMap<>();
    private final Map<UUID,EntryRequest> entryBySession = new HashMap<>();
    private final Map<UUID,List<ParkingSnapshot.AcceptedPayment>> paymentsBySession = new HashMap<>();
    private final Map<UUID,Accepted> accepted = new HashMap<>();
    private final Map<UUID, DeviceEvent> processedEvents = new HashMap<>();
    private final Map<UUID, ParkingSnapshot.AcceptedPayment> payments = new LinkedHashMap<>();
    private final Map<UUID, ParkingSnapshot.ObservedExit> exits = new LinkedHashMap<>();
    private long financialSequence;
    private CoreJournal journal = new CoreJournal();
    private ObservedParking observedParking = new ObservedParking();
    private record EntranceBinding(GateDevice gate, String passageDeviceId) {}
    private final Map<String, EntranceBinding> entranceBindings = new LinkedHashMap<>();
    private final Map<String, UUID> entrancePassages = new HashMap<>();
    private java.util.function.Predicate<CoreRecord.Invoice> settlementSimulator = invoice -> true;
    private record ExitBinding(GateDevice gate, ExitSensor sensor) {}
    private final Map<String, ExitBinding> exitBindings = new LinkedHashMap<>();
    private final Map<String, UUID> exitApproaches = new java.util.concurrent.ConcurrentHashMap<>();

    /** Non-blocking display hint only. Payment and passage recheck the match inside Core. */
    public boolean hasExitPlateMatch(String gateId, UUID sessionId) {
        return sessionId != null && gateId != null && sessionId.equals(exitApproaches.get(gateId));
    }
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
        this.pricingConfig = pricingConfig;
        this.memberships = memberships.orElse(null);
        if (pricingConfig != null && (this.memberships == null || this.memberships instanceof MemberDirectory)) {
            this.memberRegistry = new MemberRegistry(this.memberships instanceof MemberDirectory d ? d.profiles() : List.of(), pricingConfig, clock);
            this.memberships = memberRegistry;
        }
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
        return restore(store, saved, clock);
    }

    /** Reuse the validated recovery path for a standalone, nonpersistent installation. */
    public static EntryParkingService fromSnapshot(ParkingSnapshot snapshot, Clock clock) {
        return restore(null, new CoreStore.Stored(0, snapshot), clock);
    }

    private static EntryParkingService restore(CoreStore store, CoreStore.Stored saved, Clock clock) {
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
            snapshot.entries().forEach(e -> core.entryBySession.put(e.result().sessionId(), e.request()));
            snapshot.payments().forEach(p -> core.paymentsBySession.computeIfAbsent(p.payment().sessionId(), k -> new ArrayList<>()).add(p));
            snapshot.entries().forEach(e -> core.accepted.put(e.request().requestId(), new Accepted(e.request(), e.result())));
            snapshot.events().forEach(e -> core.processedEvents.put(e.eventId(), e));
            snapshot.payments().forEach(p -> core.payments.put(p.request().requestId(), p));
            snapshot.exits().forEach(e -> core.exits.put(e.sessionId(), e));
            var ops = snapshot.operations();
            core.journal = new CoreJournal(ops.journal());
            core.observedParking = ObservedParking.restore(snapshot);
            core.memberRegistry = MemberRegistry.restore(snapshot.members(), pricing, clock, ops.accounts(), ops.updates(), ops.purchases());
            core.memberships = core.memberRegistry;
            ops.alerts().forEach(a -> core.alerts.put(a.alertId(), a));
            core.financialSequence = Math.max(snapshot.payments().stream().mapToLong(ParkingSnapshot.AcceptedPayment::sequence).max().orElse(0),
                    snapshot.exits().stream().mapToLong(ParkingSnapshot.ObservedExit::sequence).max().orElse(0));
            core.financialSequence = Math.max(core.financialSequence, core.journal.sequence());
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
        try { if (store != null) storedRevision = store.commit(storedRevision, change); }
        catch (RuntimeException ex) {
            // A network failure during COMMIT may have an unknown outcome. Do not guess or keep mutating a stale cache.
            persistenceFailed = true;
            throw ex;
        }
        change.operations().journal().forEach(journal::add);
        for (var record : change.operations().journal()) if (record instanceof CoreRecord.Accrual a)
            observedParking.recordSettlement(a.sessionId(), a.sequence());
        if (change.payment() != null && change.payment().payment().status() == PaymentStatus.PAID)
            observedParking.recordSettlement(change.payment().payment().sessionId(), change.payment().sequence());
        if (change.exit() != null) observedParking.recordExit(change.exit().sessionId(), change.exit().sequence());
        financialSequence = Math.max(financialSequence, journal.sequence());
        collectNotices(change.operations().alerts(), change.operations().journal(), pendingSecurityNotices, true);
    }

    @Override public synchronized List<SecurityNotice> patrolHistory() {
        var notices = new ArrayList<SecurityNotice>();
        collectNotices(alerts.values(), journal.records(), notices, false);
        return notices.stream().sorted(Comparator.comparing(SecurityNotice::raisedAt).reversed()).limit(100).toList();
    }

    private void collectNotices(Collection<AlertView> observations, List<CoreRecord> records,
                                List<SecurityNotice> destination, boolean newOnly) {
        for (var alert : observations) {
            if ((!newOnly || !alerts.containsKey(alert.alertId())) && switch (alert.type()) {
                case ARRIVAL_TIMEOUT, PARKING_OVERTIME, EXIT_TIMEOUT -> true;
                default -> false;
            }) {
                var visit = sessions.get(alert.sessionId());
                String subject = Objects.toString(alert.spaceId(), "Exit");
                if (visit != null) subject += " · " + visit.vehicle().plateNumber();
                destination.add(new SecurityNotice(alert.alertId(), alert.raisedAt(), subject, alert.message()));
            }
        }
        for (var record : records) {
            if (record instanceof CoreRecord.Incident incident && incident.type() == CoreRecord.IncidentType.WRONG_BAY) {
                destination.add(new SecurityNotice(incident.id(), incident.at(),
                        incident.spaceId() + " · " + incident.vehicle().plateNumber(), incident.detail()));
            } else if (record instanceof CoreRecord.ZoneChange zone && zone.capacity() != CoreRecord.Capacity.NORMAL) {
                String message = zone.capacity() == CoreRecord.Capacity.SUSPENDED
                        ? "New assignments suspended. Monitor traffic in the area."
                        : "Occupancy warning. Stay available to prevent traffic congestion.";
                destination.add(new SecurityNotice(zone.id(), zone.at(), "Zone " + zone.zoneId(), message));
            }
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
            Vehicle vehicle = request.vehicle();
            boolean unfinished = sessions.values().stream()
                    .filter(s -> s.vehicle().plateNumber().equalsIgnoreCase(vehicle.plateNumber())
                            && s.vehicle().countryCode().equalsIgnoreCase(vehicle.countryCode()))
                    .anyMatch(s -> switch (s.status()) {
                        case ASSIGNED, PARKED, AWAITING_EXIT -> true;
                        case CANCELLED -> journal.of(CoreRecord.Traffic.class).stream()
                                .anyMatch(t -> t.passed() && s.sessionId().equals(t.sessionId()));
                        case CLOSED -> false;
                    });
            if (unfinished)
                throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "This plate already has an unfinished parking visit");
            Instant now = clock.instant();
            var timetable = getFlightSchedule();
            if (timetable.version() > 0 && request.flightNumber() != null
                    && timetable.flights().stream().noneMatch(f -> f.flightNumber().equals(request.flightNumber())))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown flight in the managed timetable");
            var destination = layout.operations().destination(request, layout, now, timetable.flights());
            if (request.entranceGateId() != null && !layout.gates().contains(request.entranceGateId()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown entrance Gate ID");
            if (request.membershipNumber() != null && journal.hasFailedDebt(request.membershipNumber()))
                throw new ParkingException(ErrorCode.PAYMENT_REQUIRED, "An automatic member bill needs a successful retry");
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
            Duration planned = tariff != null ? tariff.duration()
                    : request.requestedDuration() == null ? defaultDuration : request.requestedDuration();
            final MembershipEligibility verified = eligibility;
            Set<String> suspended = new HashSet<>();
            getZoneCapacity().stream().filter(z -> z.capacity() == CoreRecord.Capacity.SUSPENDED).forEach(z -> suspended.add(z.zoneId()));
            // Selection and reservation share one lock: two callers cannot claim the same free bay.
            List<AirportLayout.Bay> candidates = layout.bays().stream().filter(b -> available(b, request)
                            && permitted(b, request, verified, planned) && !suspended.contains(b.space().zone()))
                    .toList();
            // Choose a nearby eligible area first. Far-bay and dispersion preferences apply within it.
            Map<String, Integer> zoneDistances = new HashMap<>();
            candidates.forEach(b -> zoneDistances.merge(b.space().zone(),
                    b.group().distancesToHalls().get(destination.hall().id()), Math::min));
            AirportLayout.Bay bay = candidates.stream()
                    .min(Comparator.<AirportLayout.Bay>comparingInt(b -> zoneDistances.get(b.space().zone()))
                            .thenComparing(allocationOrder(destination, planned, now)))
                    .orElseThrow(() -> new ParkingException(ErrorCode.NO_SPACE_AVAILABLE, "No matching enabled free space"));
            String id = bay.space().spaceId();
            Instant deadline = now.plus(layout.operations().arrivalWindow(bay, request.entranceGateId(), arrivalWindow));
            UUID visit = UUID.randomUUID();
            ParkingSession session = new ParkingSession(visit, request.vehicle(), userId, request.membershipNumber(),
                    destination.flightNumber(), destination.hall(), destination.airline(), planned, request.chargingRequired(),
                    request.accessibilityRequired(), id, SessionStatus.ASSIGNED, now, deadline, null, null, null, null,
                    pricing == null ? null : pricing.catalog().schemeId(), tariff == null ? null : tariff.id());
            result = new EntryResult(visit, id, "Zone " + bay.space().zone() + ", floor " + bay.space().floor()
                    + ", group " + bay.group().groupId() + ", space " + id, deadline, planned);
            ParkingSpaceState reserved = new ParkingSpaceState(id, OccupancyStatus.RESERVED, OperationalStatus.ENABLED,
                    visit, states.get(id).version() + 1, now);
            persist(new CoreStore.Change(reserved, session, new ParkingSnapshot.AcceptedEntry(request, result, timetable.version(), true), null, null, null,
                    eligibility == null ? null : new ParkingSnapshot.SessionEligibility(visit, eligibility))
                    .withJournal(zoneChanges(reserved, financialSequence)));
            states.put(id, reserved);
            sessions.put(visit, session);
            observedParking.enable(visit);
            if (eligibility != null) sessionEligibility.put(visit, eligibility);
            entryBySession.put(visit, request);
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
            } else if (event.type() == DeviceEventType.ENTRY_DETECTED || event.type() == DeviceEventType.ENTRY_PASSED) {
                applyEntrance(event);
            } else if (event.type() == DeviceEventType.DEVICE_FAULT) {
                DeviceView device = devices.get(event.deviceId());
                if (device == null || device.operationalStatus() != DeviceView.Status.FAULT || event.sessionId() != null
                        || event.spaceId() != null || event.vehicle() != null || event.occurredAt().isAfter(clock.instant())
                        || event.detail() == null || event.detail().isBlank())
                    throw new ParkingException(ErrorCode.INVALID_REQUEST, "Fault event requires a registered FAULT device and no visit payload");
                applyFault(device, event);
            } else applyBayEvent(event);
            var zones = zoneChanges(null, financialSequence);
            if (!zones.isEmpty()) persist(new CoreStore.Change(null, null, null, null).withJournal(zones));
            processBilling();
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
        if (bay == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown observed bay");
        if (handleIntrusion(event, visit)) return;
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
        if (event.vehicle() != null && !event.vehicle().equals(visit.vehicle()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Observed vehicle differs from the session vehicle");
        if (!leaving && journal.of(CoreRecord.Traffic.class).stream().anyMatch(t -> t.passed()
                && visit.sessionId().equals(t.sessionId()) && observed.isBefore(t.occurredAt())))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Bay arrival precedes actual entrance crossing");
        if (!leaving && journal.intrusion(event.spaceId()))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Another physical vehicle is recorded in this bay");

        // Commit both snapshots together; a replay must not restart the parking clock.
        var routeBay = leaving && !layout.operations().groups().isEmpty() && !exitBindings.isEmpty() ? layout.bays().stream()
                .filter(b -> b.space().spaceId().equals(visit.spaceId())).findFirst().orElseThrow() : null;
        // Before a driver selects an exit, allow enough time for the farthest bound exit.
        String routeGate = routeBay == null ? null : exitBindings.keySet().stream()
                .max(Comparator.<String>comparingInt(g -> routeBay.group().distancesToGates().get(g))
                        .thenComparing(Comparator.naturalOrder())).orElseThrow();
        ParkingSession updatedVisit = new ParkingSession(visit.sessionId(), visit.vehicle(), visit.registeredUserId(),
                visit.membershipNumber(), visit.flightNumber(), visit.hall(), visit.airline(), visit.plannedDuration(),
                visit.chargingRequired(), visit.accessibilityRequired(), visit.spaceId(),
                leaving ? SessionStatus.AWAITING_EXIT : SessionStatus.PARKED, visit.entryTime(), visit.arrivalDeadline(),
                leaving ? visit.parkingStartTime() : observed, leaving ? observed : null,
                leaving ? observed.plus(layout.operations().arrivalWindow(routeBay, routeGate, exitGrace)) : null,
                null, visit.pricingSchemeId(), visit.selectedTariffOptionId(), routeGate);
        ParkingSpaceState updatedBay = new ParkingSpaceState(bay.spaceId(),
                leaving ? OccupancyStatus.FREE : OccupancyStatus.OCCUPIED, bay.operation(),
                leaving ? null : visit.sessionId(), bay.version() + 1, now);
        var resolved = leaving ? finishVisitAlert(AlertView.Type.PARKING_OVERTIME, visit,
                observed.isAfter(visit.parkingStartTime().plus(visit.plannedDuration())), now) : List.<AlertView>of();
        List<CoreRecord> additions = new ArrayList<>(zoneChanges(updatedBay, financialSequence));
        if (leaving) {
            addMemberAccrual(additions, updatedVisit, now, null);
        }
        persist(new CoreStore.Change(updatedBay, updatedVisit, null, event).withAlerts(resolved).withJournal(additions));
        applyAlerts(resolved);
        sessions.put(visit.sessionId(), updatedVisit);
        states.put(bay.spaceId(), updatedBay);
        processedEvents.put(event.eventId(), event);
    }

    private boolean available(AirportLayout.Bay bay, EntryRequest request) {
        ParkingSpace space = bay.space();
        ParkingSpaceState state = states.get(space.spaceId());
        return state.operation() == OperationalStatus.ENABLED && state.occupancy() == OccupancyStatus.FREE && !journal.intrusion(space.spaceId())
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
                    s.accessible(), journal.intrusion(s.spaceId()) ? OccupancyStatus.OCCUPIED : state.occupancy(), state.operation(), state.version(), b.group().groupId()));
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
            Objects.requireNonNull(operation);
            if (operation == OperationalStatus.ENABLED && alerts.values().stream().anyMatch(a ->
                    a.active() && a.type() == AlertView.Type.DEVICE_FAULT && id.equals(a.spaceId())))
                throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Repair and report ONLINE before re-enabling this space");
            if (operation == OperationalStatus.ENABLED && devices.values().stream().anyMatch(d -> id.equals(d.locationId())
                    && (d.deviceType() == DeviceView.DeviceType.CAMERA || d.deviceType() == DeviceView.DeviceType.SPACE_SENSOR)
                    && d.operationalStatus() == DeviceView.Status.OFFLINE))
                throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Activate the bay devices before enabling this space");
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
        List<SecurityNotice> notices;
        synchronized (this) {
            notices = List.copyOf(pendingSecurityNotices);
            pendingSecurityNotices.clear();
        }
        if (listeners.isEmpty()) return;
        DashboardView snapshot = dashboard();
        for (ParkingViewListener listener : listeners) {
            try { listener.onDashboardChanged(snapshot); }
            catch (RuntimeException ex) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "Dashboard listener failed", ex);
            }
            for (var notice : notices) {
                try { listener.onSecurityNotice(notice); }
                catch (RuntimeException ex) {
                    System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "Patrol notice listener failed", ex);
                }
            }
        }
    }

    @Override public PaymentResult pay(PaymentRequest request) { return pay(request, null); }

    @Override public PaymentResult payAtExit(PaymentRequest request, String gateId) {
        return pay(request, Objects.requireNonNull(gateId));
    }

    private PaymentResult pay(PaymentRequest request, String gateId) {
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
            if (gateId != null && !visit.sessionId().equals(exitApproaches.get(gateId)))
                throw new ParkingException(ErrorCode.INVALID_STATE, "Read the matching plate at this exit before payment");
            var member = sessionEligibility.get(visit.sessionId());
            if (member != null && member.category() == MemberCategory.SUBSCRIBER
                    && journal.credit(visit.sessionId(), Long.MAX_VALUE, clock.instant()).compareTo(journal.accrued(visit.sessionId())) < 0)
                throw new ParkingException(ErrorCode.PAYMENT_REQUIRED, "Retry the subscriber invoice before paying any separate fines");
            if (pricing == null || (visit.status() != SessionStatus.AWAITING_EXIT && visit.status() != SessionStatus.CLOSED && visit.status() != SessionStatus.CANCELLED))
                throw new ParkingException(ErrorCode.INVALID_STATE, "Payment requires a priced visit after leaving its bay");
            Instant now = clock.instant();
            if (now.isBefore(visit.leaveSpaceTime() == null ? visit.arrivalDeadline() : visit.leaveSpaceTime()))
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
            paymentsBySession.computeIfAbsent(payment.sessionId(), k -> new ArrayList<>()).add(acceptedPayment);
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
        return paymentsBySession.getOrDefault(sessionId, List.of()).stream()
                .sorted(Comparator.comparingLong(ParkingSnapshot.AcceptedPayment::sequence))
                .map(ParkingSnapshot.AcceptedPayment::payment).toList();
    }

    /** Composition explicitly assigns an exit role; neither Gate ID spelling nor list position implies one. */
    public synchronized void bindExitGate(String gateId, GateDevice gate, ExitSensor sensor) {
        ensureUsable(); Objects.requireNonNull(gate); Objects.requireNonNull(sensor);
        if (!layout.gates().contains(gateId) || entranceBindings.containsKey(gateId) || gate.deviceId().equals(sensor.deviceId()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Invalid exit gate/device binding");
        var existing = exitBindings.get(gateId);
        if (existing != null && existing.gate() == gate && existing.sensor() == sensor) return;
        if (existing != null || entranceBindings.values().stream().anyMatch(b ->
                b.gate().deviceId().equals(gate.deviceId()) || b.passageDeviceId().equals(gate.deviceId())
                || b.gate().deviceId().equals(sensor.deviceId()) || b.passageDeviceId().equals(sensor.deviceId()))
                || exitBindings.values().stream().anyMatch(b ->
                b.gate().deviceId().equals(gate.deviceId()) || b.sensor().deviceId().equals(sensor.deviceId())
                || b.gate().deviceId().equals(sensor.deviceId()) || b.sensor().deviceId().equals(gate.deviceId())))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Exit gate/device is already bound");
        exitBindings.put(gateId, new ExitBinding(gate, sensor));
    }

    /** The approach reader supplies a plate and country. A session chosen in the GUI is never identity evidence. */
    @Override public synchronized SessionView readExitPlate(String gateId, String plate, String country) {
        ensureUsable();
        var binding = exitBindings.get(gateId);
        if (binding == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown exit lane");
        exitApproaches.remove(gateId);
        requireDevice(binding.sensor().deviceId(), DeviceView.DeviceType.EXIT_SENSOR, gateId, true);
        var matches = sessions.values().stream().filter(s -> s.status() == SessionStatus.AWAITING_EXIT
                || s.status() == SessionStatus.CANCELLED && (journal.exitLimit(s).isAfter(s.arrivalDeadline())
                        || journal.of(CoreRecord.Traffic.class).stream().anyMatch(t -> t.passed() && s.sessionId().equals(t.sessionId()))))
                .filter(s -> s.vehicle().plateNumber().equalsIgnoreCase(plate) && s.vehicle().countryCode().equalsIgnoreCase(country))
                .toList();
        UUID identified = matches.size() == 1 ? matches.getFirst().sessionId() : null;
        var open = openPassages.get(gateId);
        if (open != null && clock.instant().isAfter(journal.exitLimit(requireSession(open)))) {
            retireExpiredPassage(gateId, open);
        } else if (open != null && !open.equals(identified)) {
            closeExit(gateId, open);
            throw new ParkingException(ErrorCode.INVALID_STATE, "Another vehicle is awaiting passage at this exit");
        }
        if (identified == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Plate does not identify one departing visit");
        exitApproaches.put(gateId, identified);
        return findSession(identified).orElseThrow();
    }

    private void closeExit(String gate, UUID sessionId) {
        try { exitBindings.get(gate).gate().command(GateCommand.CLOSE); }
        catch (RuntimeException failure) {
            recordGateFailure(sessionId, exitBindings.get(gate).gate().deviceId(), "Could not close revoked exit authorization");
            throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Exit gate did not acknowledge CLOSE");
        }
    }

    private void retireExpiredPassage(String gateId, UUID sessionId) {
        closeExit(gateId, sessionId);
        openPassages.remove(gateId, sessionId);
        saveAlerts(resolveAlerts(AlertView.Type.GATE_FAILURE, sessionId, exitBindings.get(gateId).gate().deviceId(), clock.instant()));
    }

    @Override public void requestExit(UUID sessionId, String gateId) {
        try { synchronized (this) { requestExitLocked(sessionId, gateId); } }
        finally { if (!persistenceFailed) publish(); }
    }

    private void requestExitLocked(UUID sessionId, String gateId) {
        ensureUsable();
        ParkingSession visit = requireSession(sessionId);
        if (pricing == null || (visit.status() != SessionStatus.AWAITING_EXIT && visit.status() != SessionStatus.CANCELLED))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Exit requires a priced visit awaiting physical exit");
        Instant now = clock.instant();
        processBilling();
        ensureLateExitIncident(visit, now);
        ensureNoShowIncident(visit, now);
        if (now.isBefore(visit.leaveSpaceTime() == null ? visit.arrivalDeadline() : visit.leaveSpaceTime()))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Clock precedes the bay departure");
        if (remainingDue(visit, now).signum() > 0)
            throw new ParkingException(ErrorCode.PAYMENT_REQUIRED, "Settle the parking balance before opening the exit gate");
        if (visit.membershipNumber() != null && journal.hasFailedDebt(visit.membershipNumber()))
            throw new ParkingException(ErrorCode.PAYMENT_REQUIRED, "Member settlement failed; retry the invoice");
        if (journal.incidents().stream().anyMatch(i -> visit.sessionId().equals(i.incident().sessionId())
                && CoreJournal.physical(i.incident().type()) && !i.cleared()))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Security must resolve the physical parking incident");
        if (journal.pendingExitReview(visit))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Security must confirm or waive the reported violation before exit");
        if (now.isAfter(journal.exitLimit(visit)))
            throw new ParkingException(ErrorCode.DEADLINE_EXCEEDED, "Exit deadline exceeded; automatic opening is blocked");
        ExitBinding binding = exitBindings.get(gateId);
        if (binding == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "No explicit exit binding for this Gate ID");
        requireDevice(binding.gate().deviceId(), DeviceView.DeviceType.GATE, gateId, true);
        requireDevice(binding.sensor().deviceId(), DeviceView.DeviceType.EXIT_SENSOR, gateId, true);
        UUID inProgress = openPassages.get(gateId);
        if (inProgress != null && now.isAfter(journal.exitLimit(requireSession(inProgress)))) {
            // Reconnection is not an exit observation. Retire expired permission only after CLOSE succeeds.
            retireExpiredPassage(gateId, inProgress);
            inProgress = null;
        }
        if (inProgress != null && !inProgress.equals(sessionId))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Another passage is already awaiting confirmation at this gate");
        if (openPassages.entrySet().stream().anyMatch(e -> !e.getKey().equals(gateId) && e.getValue().equals(sessionId)))
            throw new ParkingException(ErrorCode.INVALID_STATE, "This visit already has an open passage at another gate");
        if (!sessionId.equals(exitApproaches.get(gateId)))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Read the vehicle plate at this exit before requesting authorization");
        try { binding.gate().command(GateCommand.OPEN); }
        catch (RuntimeException ex) {
            recordGateFailure(sessionId, binding.gate().deviceId(), "Exit gate rejected OPEN");
            throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Exit gate rejected OPEN: " + binding.gate().deviceId());
        }
        openPassages.put(gateId, sessionId);
        saveAlerts(resolveAlerts(AlertView.Type.GATE_FAILURE, sessionId, binding.gate().deviceId(), now));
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
        BigDecimal charge = pricing == null ? BigDecimal.ZERO : chargeAt(visit, asOf).total();
        return charge.add(journal.fines(visit.sessionId(), Long.MAX_VALUE, asOf))
                .subtract(journal.credit(visit.sessionId(), Long.MAX_VALUE, asOf)).subtract(directPayments(visit.sessionId()));
    }

    private BigDecimal directPayments(UUID sessionId) {
        return paymentsBySession.getOrDefault(sessionId, List.of()).stream().map(ParkingSnapshot.AcceptedPayment::payment)
                .filter(p -> p.sessionId().equals(sessionId) && p.status() == PaymentStatus.PAID)
                .map(Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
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
        if (visit.status() != SessionStatus.AWAITING_EXIT && visit.status() != SessionStatus.CANCELLED)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Visit is not awaiting physical exit");
        var bindingEntry = exitBindings.entrySet().stream()
                .filter(e -> e.getValue().sensor().deviceId().equals(event.deviceId())).findFirst()
                .orElseThrow(() -> new ParkingException(ErrorCode.INVALID_REQUEST, "Sensor has no explicit exit binding"));
        String gateId = bindingEntry.getKey();
        requireDevice(event.deviceId(), DeviceView.DeviceType.EXIT_SENSOR, gateId, false);
        Instant observed = event.occurredAt();
        if (observed.isBefore(visit.leaveSpaceTime() == null ? visit.entryTime() : visit.leaveSpaceTime()) || observed.isAfter(clock.instant())
                || (event.vehicle() != null && !event.vehicle().equals(visit.vehicle())))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Exit observation does not match this visit/time window");
        var closed = new ParkingSession(visit.sessionId(), visit.vehicle(), visit.registeredUserId(),
                visit.membershipNumber(), visit.flightNumber(), visit.hall(), visit.airline(), visit.plannedDuration(),
                visit.chargingRequired(), visit.accessibilityRequired(), visit.spaceId(), SessionStatus.CLOSED,
                visit.entryTime(), visit.arrivalDeadline(), visit.parkingStartTime(), visit.leaveSpaceTime(),
                visit.exitDeadline() == null ? visit.arrivalDeadline() : visit.exitDeadline(), observed, visit.pricingSchemeId(), visit.selectedTariffOptionId(), visit.exitRouteGate());
        BigDecimal paidAtObservation = payments.values().stream().map(ParkingSnapshot.AcceptedPayment::payment)
                .filter(p -> p.sessionId().equals(visit.sessionId()) && p.status() == PaymentStatus.PAID
                        && !p.paidAt().isAfter(observed))
                .map(Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal fee = (pricing == null ? BigDecimal.ZERO : chargeAt(visit, observed).total())
                .add(journal.fines(visit.sessionId(), Long.MAX_VALUE, observed)).subtract(journal.credit(visit.sessionId(), Long.MAX_VALUE, observed));
        var evidence = new ParkingSnapshot.ObservedExit(event.eventId(), visit.sessionId(), gateId,
                fee.subtract(paidAtObservation), currency, observed.isAfter(closed.exitDeadline()), Math.incrementExact(financialSequence));
        // Never rewrite the freed bay: it may already belong to a different vehicle.
        var resolved = visit.status() == SessionStatus.CANCELLED ? resolveAlerts(AlertView.Type.ARRIVAL_TIMEOUT, visit.sessionId(), null, clock.instant())
                : finishVisitAlert(AlertView.Type.EXIT_TIMEOUT, visit, observed.isAfter(visit.exitDeadline()), clock.instant());
        persist(new CoreStore.Change(null, closed, null, event, null, evidence).withAlerts(resolved));
        applyAlerts(resolved);
        sessions.put(visit.sessionId(), closed);
        processedEvents.put(event.eventId(), event);
        exits.put(visit.sessionId(), evidence);
        financialSequence = evidence.sequence();
        exitApproaches.remove(gateId);
        exitApproaches.values().removeIf(visit.sessionId()::equals);
        Set<String> closeGates = new LinkedHashSet<>();
        closeGates.add(gateId);
        openPassages.forEach((id, pendingVisit) -> { if (pendingVisit.equals(visit.sessionId())) closeGates.add(id); });
        for (String id : closeGates) {
            // Close the observed gate, but a different vehicle's crossing does not revoke its owner's permission.
            openPassages.remove(id, visit.sessionId());
            try {
                exitBindings.get(id).gate().command(GateCommand.CLOSE);
                saveAlerts(resolveAlerts(AlertView.Type.GATE_FAILURE, visit.sessionId(), exitBindings.get(id).gate().deviceId(), clock.instant()));
            }
            catch (RuntimeException ex) {
                ensureUsable();
                recordGateFailure(visit.sessionId(), exitBindings.get(id).gate().deviceId(), "Physical exit recorded but gate CLOSE failed");
                // Physical evidence is durable even if the hardware cannot acknowledge closure.
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Exit recorded, but gate CLOSE failed for " + id, ex);
            }
        }
    }

    @Override public synchronized List<AlertView> getAlerts() {
        ensureUsable();
        return alerts.values().stream().sorted(Comparator.comparing(AlertView::raisedAt).thenComparing(AlertView::alertId)).toList();
    }

    private AlertView newAlert(AlertView.Type type, ParkingSession visit, String deviceId, String spaceId, String message, Instant now) {
        return new AlertView(UUID.randomUUID(), type, now, null, visit == null ? null : visit.sessionId(), spaceId, deviceId, message);
    }
    private AlertView resolved(AlertView alert, Instant now) {
        return new AlertView(alert.alertId(), alert.type(), alert.raisedAt(), now.isBefore(alert.raisedAt()) ? alert.raisedAt() : now,
                alert.sessionId(), alert.spaceId(), alert.deviceId(), alert.message());
    }
    private List<AlertView> resolveAlerts(AlertView.Type type, UUID sessionId, String deviceId, Instant now) {
        return alerts.values().stream().filter(a -> a.active() && a.type() == type
                && Objects.equals(a.sessionId(), sessionId) && Objects.equals(a.deviceId(), deviceId))
                .map(a -> resolved(a, now)).toList();
    }
    private void applyAlerts(List<AlertView> changed) { changed.forEach(a -> alerts.put(a.alertId(), a)); }
    private void saveAlerts(List<AlertView> changed) {
        if (changed.isEmpty()) return;
        persist(new CoreStore.Change(null, null, null, null).withAlerts(changed)); applyAlerts(changed);
    }
    private boolean hasVisitAlert(AlertView.Type type, UUID visit) {
        return alerts.values().stream().anyMatch(a -> a.type() == type && visit.equals(a.sessionId()));
    }
    private String timeoutMessage(AlertView.Type type) {
        return switch (type) {
            case ARRIVAL_TIMEOUT -> "Arrival deadline passed; reservation cancelled, vehicle exit remains unobserved";
            case PARKING_OVERTIME -> "Planned parking duration exceeded; bay remains occupied and configured overtime applies";
            case EXIT_TIMEOUT -> "Exit deadline passed; automatic opening blocked, parking fee is unchanged";
            default -> throw new IllegalArgumentException("Not a timeout type");
        };
    }
    private List<AlertView> finishVisitAlert(AlertView.Type type, ParkingSession visit, boolean overdue, Instant now) {
        var changed = resolveAlerts(type, visit.sessionId(), null, now);
        if (!changed.isEmpty() || !overdue || hasVisitAlert(type, visit.sessionId())) return changed;
        return List.of(resolved(newAlert(type, visit, null, visit.spaceId(), timeoutMessage(type), now), now));
    }
    private void recordGateFailure(UUID sessionId, String deviceId, String message) {
        if (alerts.values().stream().anyMatch(a -> a.active() && a.type() == AlertView.Type.GATE_FAILURE
                && sessionId.equals(a.sessionId()) && deviceId.equals(a.deviceId()))) return;
        saveAlerts(List.of(newAlert(AlertView.Type.GATE_FAILURE, requireSession(sessionId), deviceId, null, message, clock.instant())));
    }
    private void applyFault(DeviceView device, DeviceEvent event) {
        Instant now = clock.instant();
        boolean bayDevice = device.deviceType() == DeviceView.DeviceType.SPACE_SENSOR || device.deviceType() == DeviceView.DeviceType.CAMERA;
        ParkingSpaceState bay = bayDevice ? states.get(device.locationId()) : null;
        ParkingSpaceState disabled = bay == null || bay.operation() == OperationalStatus.DISABLED ? null
                : new ParkingSpaceState(bay.spaceId(), bay.occupancy(), OperationalStatus.DISABLED, bay.sessionId(), bay.version() + 1, now);
        boolean knownFault = alerts.values().stream().anyMatch(a -> a.active() && a.type() == AlertView.Type.DEVICE_FAULT
                && device.deviceId().equals(a.deviceId()));
        String message = device.lastErrorMessage();
        if (message == null || message.isBlank()) message = "Device reported FAULT";
        var raised = knownFault ? List.<AlertView>of() : List.of(newAlert(AlertView.Type.DEVICE_FAULT, null, device.deviceId(),
                bay == null ? null : bay.spaceId(), message, now));
        if (disabled == null && raised.isEmpty() && event == null) return;
        persist(new CoreStore.Change(disabled, null, null, event).withAlerts(raised));
        if (disabled != null) states.put(disabled.spaceId(), disabled);
        if (event != null) processedEvents.put(event.eventId(), event);
        applyAlerts(raised);
    }

    /** A-owned scheduler hook. Exact deadlines are valid; timeouts start strictly after them. */
    public void checkTimeouts() {
        boolean changed = false;
        synchronized (this) {
            ensureUsable(); Instant now = clock.instant();
            long beforeSequence = financialSequence;
            for (ParkingSession visit : List.copyOf(sessions.values())) {
                AlertView.Type type;
                if (visit.status() == SessionStatus.ASSIGNED && now.isAfter(visit.arrivalDeadline())) type = AlertView.Type.ARRIVAL_TIMEOUT;
                else if (visit.status() == SessionStatus.PARKED && now.isAfter(visit.parkingStartTime().plus(visit.plannedDuration()))) type = AlertView.Type.PARKING_OVERTIME;
                else if (visit.status() == SessionStatus.AWAITING_EXIT && now.isAfter(visit.exitDeadline())) type = AlertView.Type.EXIT_TIMEOUT;
                else continue;
                if (hasVisitAlert(type, visit.sessionId())) continue;
                ParkingSpaceState free = null; ParkingSession cancelled = null;
                if (type == AlertView.Type.ARRIVAL_TIMEOUT) {
                    var bay = states.get(visit.spaceId());
                    free = new ParkingSpaceState(bay.spaceId(), OccupancyStatus.FREE, bay.operation(), null, bay.version() + 1, now);
                    cancelled = new ParkingSession(visit.sessionId(), visit.vehicle(), visit.registeredUserId(), visit.membershipNumber(),
                            visit.flightNumber(), visit.hall(), visit.airline(), visit.plannedDuration(), visit.chargingRequired(),
                            visit.accessibilityRequired(), visit.spaceId(), SessionStatus.CANCELLED, visit.entryTime(), visit.arrivalDeadline(),
                            null, null, null, null, visit.pricingSchemeId(), visit.selectedTariffOptionId());
                }
                var raised = List.of(newAlert(type, visit, null, visit.spaceId(), timeoutMessage(type), now));
                var cancelledEvidence = new ArrayList<CoreRecord>();
                if (cancelled != null) {
                    cancelledEvidence.add(new CoreRecord.Incident(UUID.randomUUID(), now, financialSequence + 1,
                            CoreRecord.IncidentType.NO_SHOW, null, visit.sessionId(), visit.spaceId(), null, visit.vehicle(),
                            "Reservation expired without arrival at the assigned bay; security can verify the vehicle"));
                    addMemberAccrual(cancelledEvidence, cancelled, now, null);
                }
                persist(new CoreStore.Change(free, cancelled, null, null).withAlerts(raised).withJournal(cancelledEvidence));
                if (free != null) states.put(free.spaceId(), free);
                if (cancelled != null) sessions.put(cancelled.sessionId(), cancelled);
                applyAlerts(raised); changed = true;
            }
            for (var passage : List.copyOf(openPassages.entrySet())) {
                var visit = requireSession(passage.getValue());
                if (!now.isAfter(journal.exitLimit(visit))) continue;
                var gate = exitBindings.get(passage.getKey()).gate();
                try {
                    gate.command(GateCommand.CLOSE);
                    openPassages.remove(passage.getKey(), passage.getValue());
                    saveAlerts(resolveAlerts(AlertView.Type.GATE_FAILURE, visit.sessionId(), gate.deviceId(), now));
                } catch (RuntimeException ex) {
                    ensureUsable();
                    recordGateFailure(visit.sessionId(), gate.deviceId(), "Expired authorization could not CLOSE; owner retained for retry");
                }
                changed = true;
            }
            // A failed CLOSE after an already-observed exit is retried only when no other visit owns this gate.
            for (var alert : List.copyOf(alerts.values())) {
                if (!alert.active() || alert.type() != AlertView.Type.GATE_FAILURE
                        || requireSession(alert.sessionId()).status() != SessionStatus.CLOSED) continue;
                var binding = exitBindings.entrySet().stream().filter(e -> e.getValue().gate().deviceId().equals(alert.deviceId())
                        && !openPassages.containsKey(e.getKey())).findFirst();
                if (binding.isEmpty()) continue;
                try { binding.get().getValue().gate().command(GateCommand.CLOSE); }
                catch (RuntimeException ex) { continue; }
                saveAlerts(List.of(resolved(alert, now))); changed = true;
            }
            for (var visit : sessions.values()) { ensureLateExitIncident(visit, now); ensureNoShowIncident(visit, now); }
            expireEntrancePermissions(now);
            processBilling();
            var zoneRecords = zoneChanges(null, financialSequence);
            if (!zoneRecords.isEmpty()) { persist(new CoreStore.Change(null, null, null, null).withJournal(zoneRecords)); changed = true; }
            changed |= financialSequence != beforeSequence;
        }
        if (changed) publish();
    }

    public boolean supportsMemberAdministration() {
        return memberRegistry != null && pricingConfig != null && pricingConfig.schemaVersion() == 2;
    }

    private MemberRegistry managedMembers() {
        ensureUsable();
        if (!supportsMemberAdministration())
            throw new ParkingException(ErrorCode.INVALID_STATE, "Member administration requires the Core registry and V2 pricing");
        return memberRegistry;
    }
    @Override public synchronized List<MemberAccountView> getMembers() { return managedMembers().accounts(); }
    @Override public synchronized Optional<MemberAccountView> findMember(String number) { return managedMembers().find(Objects.requireNonNull(number)); }
    @Override public synchronized List<MonthlyPlanView> monthlyPlans() { return managedMembers().plans(); }
    @Override public synchronized List<SubscriptionPurchaseResult> getSubscriptionPurchases(String number) {
        return managedMembers().purchases(Objects.requireNonNull(number));
    }
    @Override public MemberAccountView updateMember(MemberUpdateRequest request) {
        Objects.requireNonNull(request); MemberAccountView result;
        synchronized (this) {
            var registry = managedMembers(); var prior = registry.replay(request);
            if (prior.isPresent()) return prior.get();
            var update = registry.prepare(request, clock.instant());
            persist(CoreStore.Change.membership(update.result(), update, null));
            registry.apply(update); result = update.result();
        }
        publish(); return result;
    }
    @Override public SubscriptionPurchaseResult purchaseOrRenew(SubscriptionPurchaseRequest request) {
        Objects.requireNonNull(request); SubscriptionPurchaseResult result;
        synchronized (this) {
            var registry = managedMembers(); var prior = registry.replay(request);
            if (prior.isPresent()) return prior.get();
            Instant now = clock.instant(); var plan = registry.prepare(request, now);
            boolean approved = subscriptionSimulator.approve(request);
            var purchase = registry.record(request, now, plan, UUID.randomUUID(), approved);
            persist(CoreStore.Change.membership(approved ? plan.after() : null, null, purchase));
            registry.apply(purchase, plan); result = purchase.result();
        }
        publish(); return result;
    }
    /** Local classroom simulation only; no bank account or external charge is involved. */
    public synchronized void setSubscriptionPaymentSimulator(SubscriptionPaymentSimulator simulator) {
        ensureUsable(); subscriptionSimulator = Objects.requireNonNull(simulator);
    }

    /** A-owned explanation for demonstrations/audits. GUI continues to use the approved SessionView balance. */
    public synchronized ChargeBreakdown chargeDetails(UUID sessionId) {
        ensureUsable();
        if (pricing == null) throw new ParkingException(ErrorCode.INVALID_STATE, "No pricing configuration is connected");
        return chargeAt(requireSession(sessionId), clock.instant());
    }

    private ChargeBreakdown chargeAt(ParkingSession visit, Instant at) {
        return pricing.explain(visit, at, sessionEligibility.get(visit.sessionId()),
                observedParking.intervals(visit.sessionId(), at, Long.MAX_VALUE));
    }

    private boolean permitted(AirportLayout.Bay bay, EntryRequest request, MembershipEligibility member, Duration planned) {
        var rules = layout.operations(); var policy = rules.rule(bay.group().groupId());
        if (!policy.vehicles().contains(request.vehicle().kind())) return false;
        if (rules.groups().isEmpty()) return true; // Legacy configurations have no reserved categories.
        if (bay.space().accessible() && !request.accessibilityRequired()) return false;
        BayUse needed = planned.compareTo(rules.longStayThreshold()) > 0 ? BayUse.LONG_STAY
                : member != null && member.category() == MemberCategory.AIRPORT_EMPLOYEE ? BayUse.AIRPORT_EMPLOYEE
                : member != null && member.category() == MemberCategory.AIRLINE_STAFF ? BayUse.AIRLINE_STAFF : BayUse.GENERAL;
        return policy.use() == needed;
    }
    private Comparator<AirportLayout.Bay> allocationOrder(OperationsRules.Destination destination, Duration planned, Instant now) {
        Map<String, AirportLayout.Bay> byId = new HashMap<>();
        layout.bays().forEach(b -> byId.put(b.space().spaceId(), b));
        Map<String, NavigableSet<Integer>> recent = new HashMap<>();
        if (!layout.operations().groups().isEmpty()) sessions.values().stream().filter(s -> s.status() == SessionStatus.ASSIGNED
                && !s.entryTime().isBefore(now.minus(layout.operations().dispersionWindow())))
                .map(s -> byId.get(s.spaceId()))
                .forEach(b -> recent.computeIfAbsent(b.group().groupId(), key -> new TreeSet<>()).add(b.position()));
        boolean far = destination.preferFar() || (!layout.operations().groups().isEmpty() && planned.compareTo(layout.operations().longStayThreshold()) > 0);
        Comparator<AirportLayout.Bay> distance = Comparator.comparingInt(b -> b.group().distancesToHalls().get(destination.hall().id()) * (far ? -1 : 1));
        Comparator<AirportLayout.Bay> dispersion = Comparator.comparingInt(b -> {
            var positions = recent.get(b.group().groupId());
            return positions == null ? 0 : positions.size();
        });
        return (destination.urgent() ? distance.thenComparing(dispersion) : dispersion.thenComparing(distance))
                .thenComparing(Comparator.<AirportLayout.Bay>comparingInt(b -> {
                    var positions = recent.get(b.group().groupId());
                    if (positions == null) return Integer.MAX_VALUE;
                    var left = positions.floor(b.position());
                    var right = positions.ceiling(b.position());
                    return Math.min(left == null ? Integer.MAX_VALUE : b.position() - left,
                            right == null ? Integer.MAX_VALUE : right - b.position());
                }).reversed()).thenComparing(b -> b.space().spaceId());
    }
    private CoreOperationsView.ZoneCapacity zoneCapacity(String zone, ParkingSpaceState replacement) {
        int total = 0, occupied = 0, reserved = 0, disabled = 0;
        for (var bay : layout.bays()) if (bay.space().zone().equals(zone)) {
            total++; var state = replacement != null && replacement.spaceId().equals(bay.space().spaceId()) ? replacement : states.get(bay.space().spaceId());
            if (state.operation() == OperationalStatus.DISABLED) disabled++;
            if (state.occupancy() == OccupancyStatus.OCCUPIED || journal.intrusion(state.spaceId())) occupied++;
            else if (state.occupancy() == OccupancyStatus.RESERVED) reserved++;
        }
        int committed = occupied + reserved;
        var capacity = layout.operations().capacityFor(total, occupied);
        return new CoreOperationsView.ZoneCapacity(zone, total, occupied, reserved, disabled, committed, capacity);
    }
    private List<CoreRecord> zoneChanges(ParkingSpaceState replacement, long sequence) {
        List<CoreRecord> additions = new ArrayList<>();
        for (var zone : layout.zones()) {
            var count = zoneCapacity(zone.zoneId(), replacement);
            var previous = journal.of(CoreRecord.ZoneChange.class).stream().filter(z -> z.zoneId().equals(zone.zoneId()))
                    .max(Comparator.comparingLong(CoreRecord::sequence)).map(CoreRecord.ZoneChange::capacity).orElse(CoreRecord.Capacity.NORMAL);
            if (previous != count.capacity()) additions.add(new CoreRecord.ZoneChange(UUID.randomUUID(), clock.instant(), ++sequence,
                    zone.zoneId(), count.capacity(), count.total(), count.committed(), count.occupied(), true));
        }
        return additions;
    }
    @Override public synchronized List<FlightView> getFlights() { return getFlightSchedule().flights(); }
    @Override public synchronized FlightScheduleView getFlightSchedule() {
        ensureUsable(); return journal.flightSchedule(layout.operations().flights());
    }
    @Override public FlightScheduleView updateFlightSchedule(FlightScheduleUpdateRequest request) {
        FlightScheduleView result;
        synchronized (this) {
            ensureUsable(); Objects.requireNonNull(request);
            var prior = journal.find(request.requestId());
            if (prior.isPresent()) {
                if (prior.get() instanceof CoreRecord.FlightSchedule f && f.request().equals(request)) return f.view();
                throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "Operational request ID reused");
            }
            if (request.expectedVersion() != getFlightSchedule().version())
                throw new ParkingException(ErrorCode.INVALID_STATE, "Timetable changed; refresh before updating");
            if (request.flights().stream().anyMatch(f -> !layout.halls().contains(f.hall())))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown flight hall");
            Instant now = clock.instant();
            var previous = getFlightSchedule().updatedAt();
            if (previous != null && now.isBefore(previous)) throw new ParkingException(ErrorCode.INVALID_STATE, "Clock precedes the last timetable update");
            var record = new CoreRecord.FlightSchedule(request.requestId(), now, financialSequence + 1, request);
            persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(record)));
            result = record.view();
        }
        publish(); return result;
    }
    @Override public synchronized List<CoreRecord.SecurityReport> getSecurityReports() {
        ensureUsable(); return List.copyOf(journal.of(CoreRecord.SecurityReport.class));
    }
    @Override public CoreRecord.SecurityReport reportSecurityObservation(SecurityReportRequest request) {
        CoreRecord.SecurityReport result;
        synchronized (this) {
            ensureUsable(); Objects.requireNonNull(request);
            var prior = journal.find(request.requestId());
            if (prior.isPresent()) {
                if (prior.get() instanceof CoreRecord.SecurityReport r && r.request().equals(request)) {
                    if (request.sessionId() != null && journal.pendingExitReview(requireSession(request.sessionId())))
                        withdrawExit(request.sessionId());
                    return r;
                }
                throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "Operational request ID reused");
            }
            Instant now = clock.instant();
            if (request.observedAt().isAfter(now)) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Observation cannot be in the future");
            var visit = request.sessionId() == null ? null : requireSession(request.sessionId());
            if (visit != null && (request.observedAt().isBefore(visit.entryTime())
                    || visit.exitTime() != null && request.observedAt().isAfter(visit.exitTime())))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Observation is outside this visit");
            if (request.spaceId() != null && !states.containsKey(request.spaceId()))
                throw new ParkingException(ErrorCode.NOT_FOUND, "Unknown reported space");
            if (request.type() != SecurityReportRequest.Type.GENERAL && (visit == null || request.spaceId() == null))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "A parking violation needs a session and an observed space");
            if (request.type() == SecurityReportRequest.Type.WRONG_BAY && visit.spaceId().equals(request.spaceId()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "The reported space is this visit's assigned bay");
            if (request.type() == SecurityReportRequest.Type.ACCESSIBILITY_MISUSE && layout.bays().stream()
                    .noneMatch(b -> b.space().spaceId().equals(request.spaceId()) && b.space().accessible()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "The reported space is not accessible");
            var linked = journal.reportCase(request);
            UUID caseId = linked.orElseGet(UUID::randomUUID);
            result = new CoreRecord.SecurityReport(request.requestId(), now, financialSequence + 1, request, caseId);
            if (linked.isPresent()) {
                persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(result)));
            } else {
                var incident = new CoreRecord.Incident(caseId, now, financialSequence + 2,
                        CoreRecord.IncidentType.SECURITY_REPORT, null, request.sessionId(), request.spaceId(), null,
                        visit == null ? null : visit.vehicle(), request.type() + " reported by " + request.operator() + ": " + request.note());
                persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(result, incident)));
            }
            if (visit != null && journal.pendingExitReview(visit)) withdrawExit(visit.sessionId());
        }
        publish(); return result;
    }

    private void withdrawExit(UUID sessionId) {
        for (var gate : List.copyOf(openPassages.keySet())) if (sessionId.equals(openPassages.get(gate))) {
            closeExit(gate, sessionId);
            openPassages.remove(gate, sessionId);
            exitApproaches.remove(gate);
        }
    }

    @Override public synchronized List<CoreOperationsView.SpacePolicy> getSpacePolicies() {
        ensureUsable(); return layout.bays().stream().map(b -> {
            var p = layout.operations().rule(b.group().groupId()); return new CoreOperationsView.SpacePolicy(b.space().spaceId(), p.use(), p.vehicles());
        }).toList();
    }
    @Override public synchronized List<CoreOperationsView.ZoneCapacity> getZoneCapacity() {
        ensureUsable(); return layout.zones().stream().map(z -> zoneCapacity(z.zoneId(), null)).toList();
    }
    @Override public synchronized List<CoreRecord> getOperationalRecords() { ensureUsable(); return journal.records(); }

    @Override public synchronized List<CoreOperationsView.GateTraffic> getGateTraffic() {
        ensureUsable();
        Map<String, Long> entered = new HashMap<>(), exited = new HashMap<>();
        for (var crossing : journal.of(CoreRecord.Traffic.class))
            if (crossing.passed()) entered.merge(crossing.gateId(), 1L, Long::sum);
        for (var crossing : exits.values()) exited.merge(crossing.gateId(), 1L, Long::sum);
        return layout.gates().stream().map(gate -> new CoreOperationsView.GateTraffic(gate,
                entered.getOrDefault(gate, 0L), exited.getOrDefault(gate, 0L))).toList();
    }
    @Override public synchronized List<CoreOperationsView.VisitDetails> getVisitHistory(Instant from, Instant to) {
        ensureUsable(); Objects.requireNonNull(from); Objects.requireNonNull(to);
        if (!to.isAfter(from)) throw new IllegalArgumentException("Invalid history range");
        Instant now = clock.instant();
        return sessions.values().stream().filter(s -> !s.entryTime().isBefore(from) && s.entryTime().isBefore(to))
                .sorted(Comparator.comparing(ParkingSession::entryTime).thenComparing(ParkingSession::sessionId))
                .map(s -> visitDetails(s, now)).toList();
    }
    private CoreOperationsView.VisitDetails visitDetails(ParkingSession s, Instant asOf) {
        var entry = entryBySession.get(s.sessionId());
        var crossing = journal.crossing(s.sessionId());
        BigDecimal deferred = journal.of(CoreRecord.Accrual.class).stream().filter(a -> a.sessionId().equals(s.sessionId()) && a.category() != MemberCategory.SUBSCRIBER
                && journal.of(CoreRecord.Invoice.class).stream().noneMatch(i -> i.accrualIds().contains(a.id()) && journal.paid(i.id())))
                .map(CoreRecord.Accrual::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new CoreOperationsView.VisitDetails(s, entry, crossing == null ? null : crossing.gateId(), crossing == null ? null : crossing.occurredAt(),
                exits.containsKey(s.sessionId()) ? exits.get(s.sessionId()).gateId() : null, journal.fines(s.sessionId(), Long.MAX_VALUE, asOf), deferred);
    }
    @Override public synchronized OperationsDetailsView.SessionDetails getSessionDetails(UUID sessionId) {
        ensureUsable();
        var session = requireSession(sessionId); Instant now = clock.instant();
        var visit = visitDetails(session, now); var balance = view(session, now);
        OperationsDetailsView.ChargeDetails charge = null;
        if (pricing != null) {
            var parts = chargeAt(session, now);
            charge = new OperationsDetailsView.ChargeDetails(currency, parts.parkingFee(), parts.discount(), parts.monthlyCoverage(),
                    parts.overtimePenalty(), parts.total(), visit.confirmedFines(), directPayments(sessionId),
                    journal.credit(sessionId, Long.MAX_VALUE, now), visit.deferredAmount(), balance.amountDue(), parts.notices());
        }
        Instant exitLimit = switch (session.status()) {
            case CANCELLED, AWAITING_EXIT, CLOSED -> journal.exitLimit(session);
            default -> null;
        };
        return new OperationsDetailsView.SessionDetails(now, balance, visit, sessionEligibility.get(sessionId), charge, exitLimit,
                getAlerts().stream().filter(a -> a.active() && sessionId.equals(a.sessionId())).toList(),
                journal.of(CoreRecord.Incident.class).stream().filter(i -> sessionId.equals(i.sessionId()))
                        .map(i -> journal.status(i, session)).filter(i -> !i.cleared() || i.exitReviewPending()).toList());
    }
    @Override public synchronized OperationsDetailsView.BayDetails getBayDetails(String spaceId) {
        ensureUsable();
        var bay = layout.bays().stream().filter(b -> b.space().spaceId().equals(spaceId)).findFirst()
                .orElseThrow(() -> new ParkingException(ErrorCode.NOT_FOUND, "Unknown space: " + spaceId));
        Instant now = clock.instant(); var state = states.get(spaceId); var space = bay.space();
        var open = journal.incidents().stream().filter(i -> !i.cleared() && spaceId.equals(i.incident().spaceId())).toList();
        Set<UUID> observedIds = new LinkedHashSet<>();
        if (state.occupancy() == OccupancyStatus.OCCUPIED) observedIds.add(state.sessionId());
        open.stream().filter(i -> CoreJournal.physical(i.incident().type())).map(i -> i.incident().sessionId())
                .filter(Objects::nonNull).forEach(observedIds::add);
        Set<UUID> relatedIds = new HashSet<>(observedIds);
        if (state.sessionId() != null) relatedIds.add(state.sessionId());
        var policy = layout.operations().rule(bay.group().groupId());
        var view = new SpaceView(spaceId, space.hall(), space.zone(), space.floor(), space.chargingAvailable(), space.accessible(),
                journal.intrusion(spaceId) ? OccupancyStatus.OCCUPIED : state.occupancy(), state.operation(), state.version(), bay.group().groupId());
        return new OperationsDetailsView.BayDetails(now, view, new CoreOperationsView.SpacePolicy(spaceId, policy.use(), policy.vehicles()),
                state.sessionId() == null ? null : visitDetails(requireSession(state.sessionId()), now),
                observedIds.stream().map(id -> visitDetails(requireSession(id), now)).toList(),
                getAlerts().stream().filter(a -> a.active() && spaceId.equals(a.spaceId())
                        && (a.sessionId() == null || relatedIds.contains(a.sessionId()))).toList(),
                open.stream().filter(i -> i.incident().sessionId() == null || relatedIds.contains(i.incident().sessionId())).toList());
    }
    @Override public synchronized List<CoreOperationsView.IncidentStatus> getIncidents() {
        ensureUsable();
        return journal.of(CoreRecord.Incident.class).stream()
                .map(i -> journal.status(i, i.sessionId() == null ? null : sessions.get(i.sessionId()))).toList();
    }
    @Override public synchronized CoreOperationsView.Statistics statistics(Instant from, Instant to, Duration step) {
        ensureUsable(); return CoreStatistics.calculate(from, to, step, clock.instant(), layout, sessions.values(), journal, alerts.values());
    }
    @Override public synchronized CoreOperationsView.Statistics statisticsForZone(String zoneId, Instant from, Instant to, Duration step) {
        ensureUsable();
        if (zoneId == null || layout.zones().stream().noneMatch(z -> z.zoneId().equals(zoneId)))
            throw new ParkingException(ErrorCode.NOT_FOUND, "Unknown zone: " + zoneId);
        return CoreStatistics.calculate(from, to, step, clock.instant(), layout, sessions.values(), journal, alerts.values(), zoneId);
    }

    /** Observed wrong-bay occupancy is kept separately from the legitimate reservation owner. */
    private boolean handleIntrusion(DeviceEvent event, ParkingSession visit) {
        var existing = journal.incidents().stream().filter(i -> !i.cleared() && CoreJournal.physical(i.incident().type())
                && event.spaceId().equals(i.incident().spaceId()) && visit.sessionId().equals(i.incident().sessionId())).toList();
        boolean wrong = !event.spaceId().equals(visit.spaceId());
        if (event.type() == DeviceEventType.SPACE_LEFT && !existing.isEmpty()) {
            if (event.occurredAt().isAfter(clock.instant()) || existing.stream().anyMatch(i -> event.occurredAt().isBefore(i.incident().at())))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Intrusion departure time is invalid");
            if (event.vehicle() != null && !event.vehicle().equals(visit.vehicle()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Intrusion departure vehicle does not match");
            List<CoreRecord> decisions = new ArrayList<>(); long seq = financialSequence;
            ObservedParking.Stay stay = null;
            for (var i : existing) {
                decisions.add(new CoreRecord.Decision(UUID.randomUUID(), event.occurredAt(), ++seq, i.incident().id(), i.version(),
                        CoreRecord.Action.CLEAR, "SENSOR:" + event.deviceId(), "Physical departure observed", BigDecimal.ZERO, currency, null));
                if (i.incident().type() == CoreRecord.IncidentType.WRONG_BAY)
                    stay = observedParking.confirmed(i.incident(), processedEvents.get(i.incident().eventId()), event, seq);
            }
            if (stay != null && (visit.status() == SessionStatus.CANCELLED || visit.status() == SessionStatus.AWAITING_EXIT))
                addMemberAccrual(decisions, visit, clock.instant(), stay);
            persist(new CoreStore.Change(null, null, null, event).withJournal(decisions));
            observedParking.add(stay);
            processedEvents.put(event.eventId(), event);
            return true;
        }
        if (!wrong || event.type() != DeviceEventType.SPACE_ARRIVED) return false;
        if (event.occurredAt().isBefore(visit.entryTime()) || event.occurredAt().isAfter(clock.instant())
                || (event.vehicle() != null && !event.vehicle().equals(visit.vehicle())) || visit.status() == SessionStatus.CLOSED)
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Wrong-bay evidence does not match vehicle/time");
        // Reusing an intrusion requires evidence no later than this observation, including after recovery.
        if (existing.stream().anyMatch(i -> event.occurredAt().isBefore(i.incident().at())))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Wrong-bay arrival precedes the recorded intrusion");
        List<CoreRecord> records = new ArrayList<>(); long seq = financialSequence;
        if (existing.isEmpty()) {
            records.add(new CoreRecord.Incident(UUID.randomUUID(), event.occurredAt(), ++seq, CoreRecord.IncidentType.WRONG_BAY,
                    event.eventId(), visit.sessionId(), event.spaceId(), event.deviceId(), visit.vehicle(), "Vehicle observed outside its assigned bay; security review required",
                    journal.patrolCase(visit.sessionId(), event.spaceId(), "WRONG_BAY", event.occurredAt()).orElse(null)));
            boolean accessible = layout.bays().stream().anyMatch(b -> b.space().spaceId().equals(event.spaceId()) && b.space().accessible());
            if (accessible && !visit.accessibilityRequired()) records.add(new CoreRecord.Incident(UUID.randomUUID(), event.occurredAt(), ++seq,
                    CoreRecord.IncidentType.ACCESSIBILITY_MISUSE, event.eventId(), visit.sessionId(), event.spaceId(), event.deviceId(), visit.vehicle(),
                    "Accessible-bay use requires security verification before a fine can be confirmed",
                    journal.patrolCase(visit.sessionId(), event.spaceId(), "ACCESSIBILITY_MISUSE", event.occurredAt()).orElse(null)));
        }
        persist(new CoreStore.Change(null, null, null, event).withJournal(records)); processedEvents.put(event.eventId(), event);
        if (!records.isEmpty()) withdrawExit(visit.sessionId());
        var zones = zoneChanges(null, financialSequence);
        if (!zones.isEmpty()) persist(new CoreStore.Change(null, null, null, null).withJournal(zones));
        return true;
    }
    private void ensureLateExitIncident(ParkingSession visit, Instant now) {
        if (visit.status() != SessionStatus.AWAITING_EXIT || !now.isAfter(visit.exitDeadline())
                || journal.of(CoreRecord.Incident.class).stream().anyMatch(i -> i.type() == CoreRecord.IncidentType.LATE_EXIT && visit.sessionId().equals(i.sessionId()))) return;
        var incident = new CoreRecord.Incident(UUID.randomUUID(), now, financialSequence + 1, CoreRecord.IncidentType.LATE_EXIT,
                null, visit.sessionId(), null, null, visit.vehicle(), "Exit deadline exceeded; control-centre disposition required");
        persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(incident)));
    }
    private void ensureNoShowIncident(ParkingSession visit, Instant now) {
        if (visit.status() != SessionStatus.CANCELLED || journal.of(CoreRecord.Incident.class).stream()
                .anyMatch(i -> i.type() == CoreRecord.IncidentType.NO_SHOW && visit.sessionId().equals(i.sessionId()))) return;
        persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(new CoreRecord.Incident(UUID.randomUUID(), now,
                financialSequence + 1, CoreRecord.IncidentType.NO_SHOW, null, visit.sessionId(), visit.spaceId(), null, visit.vehicle(),
                "Recovered no-show reservation; security may verify the vehicle and authorize exit"))));
    }
    @Override public CoreRecord.Decision resolveIncident(IncidentResolutionRequest request) {
        CoreRecord.Decision result;
        synchronized (this) {
            ensureUsable(); Objects.requireNonNull(request);
            if (request.operator().startsWith("SENSOR:")) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Sensor identity is reserved for physical device evidence");
            var prior = journal.find(request.requestId());
            if (prior.isPresent()) {
                if (prior.get() instanceof CoreRecord.Decision d && d.incidentId().equals(request.incidentId()) && d.expectedVersion() == request.expectedVersion()
                        && d.action() == request.action() && d.operator().equals(request.operator()) && d.note().equals(request.note())
                        && Objects.equals(d.exitPermitUntil(), request.exitPermitUntil())) {
                    if (d.fine().signum() > 0) {
                        var incident = (CoreRecord.Incident) journal.find(d.incidentId()).orElseThrow();
                        var visit = requireSession(incident.sessionId());
                        if (remainingDue(visit, clock.instant()).signum() > 0) withdrawExit(visit.sessionId());
                    }
                    return d;
                }
                throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "Operational request ID reused");
            }
            var incident = journal.find(request.incidentId()).filter(CoreRecord.Incident.class::isInstance).map(CoreRecord.Incident.class::cast)
                    .orElseThrow(() -> new ParkingException(ErrorCode.NOT_FOUND, "Unknown incident"));
            var status = journal.status(incident); Instant now = clock.instant(); BigDecimal fine = BigDecimal.ZERO;
            if (status.version() != request.expectedVersion()) throw new ParkingException(ErrorCode.INVALID_STATE, "Incident version changed; refresh before acting");
            if (request.action() == CoreRecord.Action.CLEAR && status.cleared()) throw new ParkingException(ErrorCode.INVALID_STATE, "Incident is already cleared");
            if (request.action() == CoreRecord.Action.CONFIRM_FINE || request.action() == CoreRecord.Action.WAIVE_FINE) {
                if (incident.reviewId() != null)
                    throw new ParkingException(ErrorCode.INVALID_STATE, "Review the linked patrol case " + incident.reviewId());
                if (incident.sessionId() == null || status.fineConfirmed() || status.fineWaived())
                    throw new ParkingException(ErrorCode.INVALID_STATE, "This case has no outstanding penalty decision");
                if (request.action() == CoreRecord.Action.WAIVE_FINE && !Set.of("WRONG_BAY","ACCESSIBILITY_MISUSE","LATE_EXIT").contains(journal.fineRule(incident)))
                    throw new ParkingException(ErrorCode.INVALID_REQUEST, "This incident has no fine to waive");
                if (request.action() == CoreRecord.Action.CONFIRM_FINE && requireSession(incident.sessionId()).status() == SessionStatus.CLOSED)
                    throw new ParkingException(ErrorCode.INVALID_STATE, "A new exit fine cannot be assessed after physical departure");
            }
            if (request.action() == CoreRecord.Action.CONFIRM_FINE) {
                fine = layout.operations().fines().get(journal.fineRule(incident));
                if (fine == null || fine.signum() <= 0) throw new ParkingException(ErrorCode.INVALID_REQUEST, "No positive fine is configured for this incident type");
                if (fine.stripTrailingZeros().scale() > currency.getDefaultFractionDigits())
                    throw new ParkingException(ErrorCode.INVALID_REQUEST, "Fine precision does not match the pricing currency");
            }
            if (request.action() == CoreRecord.Action.EXTEND_EXIT) {
                var visit = requireSession(incident.sessionId());
                if (!((incident.type() == CoreRecord.IncidentType.LATE_EXIT && visit.status() == SessionStatus.AWAITING_EXIT)
                        || (incident.type() == CoreRecord.IncidentType.NO_SHOW && visit.status() == SessionStatus.CANCELLED))
                        || !request.exitPermitUntil().isAfter(now) || request.exitPermitUntil().isAfter(now.plus(exitGrace)))
                    throw new ParkingException(ErrorCode.INVALID_REQUEST, "A renewed exit permit must expire within one exit-grace window");
            }
            result = new CoreRecord.Decision(request.requestId(), now, financialSequence + 1, incident.id(), request.expectedVersion(),
                    request.action(), request.operator(), request.note(), fine, currency, request.exitPermitUntil());
            persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(result)));
            var zones = zoneChanges(null, financialSequence);
            if (!zones.isEmpty()) persist(new CoreStore.Change(null, null, null, null).withJournal(zones));
            if (fine.signum() > 0) withdrawExit(incident.sessionId());
        }
        publish(); return result;
    }

    private void addMemberAccrual(List<CoreRecord> additions, ParkingSession visit, Instant now, ObservedParking.Stay pending) {
        var member = sessionEligibility.get(visit.sessionId());
        if (!layout.operations().automaticMemberSettlement() || pricing == null || pricingConfig.schemaVersion() != 2 || member == null
                || member.category() == MemberCategory.PROFESSIONAL_TRANSPORT) return;
        var intervals = new ArrayList<>(observedParking.intervals(visit.sessionId(), now, Long.MAX_VALUE));
        if (pending != null) intervals.add(observedParking.interval(pending));
        var parts = pricing.explain(visit, now, member, intervals);
        BigDecimal outstanding = parts.memberSettlement(member.category()).subtract(journal.accrued(visit.sessionId()));
        if (outstanding.signum() <= 0) return;
        Instant end = ParkingTime.lastDeparture(visit, intervals);
        Instant due = member.category() == MemberCategory.SUBSCRIBER ? now
                : end.atZone(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        additions.add(new CoreRecord.Accrual(UUID.randomUUID(), now, financialSequence + additions.size() + 1,
                visit.sessionId(), member.membershipNumber(), member.category(), outstanding, currency, due));
    }
    /** Finish durable obligations after a crash, and collect UTC month-end invoices when the clock reaches their due time. */
    private void processBilling() {
        Instant now = clock.instant();
        Set<UUID> invoiced = new HashSet<>(); journal.of(CoreRecord.Invoice.class).forEach(i -> invoiced.addAll(i.accrualIds()));
        Map<String, List<CoreRecord.Accrual>> groups = new LinkedHashMap<>();
        for (var item : journal.of(CoreRecord.Accrual.class)) if (!item.dueAt().isAfter(now) && !invoiced.contains(item.id())) {
            String key = item.membershipNumber() + "/" + (item.category() == MemberCategory.SUBSCRIBER ? item.sessionId() : item.dueAt());
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(item);
        }
        for (var items : groups.values()) {
            BigDecimal amount = items.stream().map(CoreRecord.Accrual::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            var invoice = new CoreRecord.Invoice(UUID.randomUUID(), now, financialSequence + 1, items.get(0).membershipNumber(),
                    items.stream().map(CoreRecord.Accrual::id).toList(), amount, currency);
            persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(invoice)));
        }
        for (var invoice : journal.of(CoreRecord.Invoice.class)) {
            if (journal.of(CoreRecord.Settlement.class).stream().noneMatch(s -> s.invoiceId().equals(invoice.id())))
                settleInvoiceLocked(UUID.randomUUID(), invoice.id());
        }
    }
    public synchronized void setMemberSettlementSimulator(java.util.function.Predicate<CoreRecord.Invoice> simulator) {
        ensureUsable(); settlementSimulator = Objects.requireNonNull(simulator);
    }
    @Override public synchronized List<CoreOperationsView.InvoiceStatus> getInvoices(String membershipNumber) {
        ensureUsable(); return journal.invoices(Objects.requireNonNull(membershipNumber));
    }
    @Override public CoreRecord.Settlement settleInvoice(UUID requestId, UUID invoiceId) {
        CoreRecord.Settlement result;
        synchronized (this) { ensureUsable(); result = settleInvoiceLocked(requestId, invoiceId); }
        publish(); return result;
    }
    private CoreRecord.Settlement settleInvoiceLocked(UUID requestId, UUID invoiceId) {
        Objects.requireNonNull(requestId); Objects.requireNonNull(invoiceId);
        var prior = journal.find(requestId);
        if (prior.isPresent()) {
            if (prior.get() instanceof CoreRecord.Settlement s && s.invoiceId().equals(invoiceId)) return s;
            throw new ParkingException(ErrorCode.DUPLICATE_CONFLICT, "Settlement request ID reused");
        }
        var invoice = journal.find(invoiceId).filter(CoreRecord.Invoice.class::isInstance).map(CoreRecord.Invoice.class::cast)
                .orElseThrow(() -> new ParkingException(ErrorCode.NOT_FOUND, "Unknown member invoice"));
        if (journal.paid(invoiceId)) throw new ParkingException(ErrorCode.INVALID_STATE, "Invoice already paid");
        var attempt = new CoreRecord.Settlement(requestId, clock.instant(), financialSequence + 1, invoiceId, invoice.amount(), currency, settlementSimulator.test(invoice));
        persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(attempt))); return attempt;
    }

    /** Device roles are explicit. An entry camera/terminal emits ENTRY_PASSED only after actual crossing. */
    public synchronized void bindEntranceGate(String gateId, GateDevice gate, String passageDeviceId) {
        ensureUsable(); Objects.requireNonNull(gate); Objects.requireNonNull(passageDeviceId);
        var previous = entranceBindings.get(gateId);
        if (previous != null && previous.gate() == gate && previous.passageDeviceId().equals(passageDeviceId)) return;
        if (!layout.gates().contains(gateId) || exitBindings.containsKey(gateId) || previous != null || passageDeviceId.isBlank()
                || exitBindings.values().stream().anyMatch(b -> b.gate().deviceId().equals(gate.deviceId()) || b.sensor().deviceId().equals(gate.deviceId())
                        || b.gate().deviceId().equals(passageDeviceId) || b.sensor().deviceId().equals(passageDeviceId))
                || gate.deviceId().equals(passageDeviceId) || entranceBindings.values().stream().anyMatch(b -> b.gate().deviceId().equals(gate.deviceId())
                    || b.passageDeviceId().equals(passageDeviceId)))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Entrance gate/device is unknown or already bound");
        entranceBindings.put(gateId, new EntranceBinding(gate, passageDeviceId));
    }
    @Override public void requestEntrance(UUID sessionId, String gateId) {
        synchronized (this) {
            ensureUsable(); var visit = requireSession(sessionId); Instant now = clock.instant();
            if (visit.status() != SessionStatus.ASSIGNED || now.isAfter(visit.arrivalDeadline()))
                throw new ParkingException(ErrorCode.INVALID_STATE, "Entrance requires a current reservation");
            if (journal.of(CoreRecord.Traffic.class).stream().anyMatch(t -> t.passed() && sessionId.equals(t.sessionId())))
                throw new ParkingException(ErrorCode.INVALID_STATE, "This visit already crossed an entrance");
            String requested = accepted.values().stream().filter(a -> a.result().sessionId().equals(sessionId)).findFirst().orElseThrow().request().entranceGateId();
            if (requested != null && !requested.equals(gateId)) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Entrance differs from entry request");
            var binding = entranceBindings.get(gateId);
            if (binding == null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "No explicit entrance binding");
            requireDevice(binding.gate().deviceId(), DeviceView.DeviceType.GATE, gateId, true);
            requireEntranceObserver(binding.passageDeviceId(), gateId, true);
            expireEntrancePermissions(now);
            UUID owner = entrancePassages.get(gateId);
            if (owner != null && !owner.equals(sessionId)) throw new ParkingException(ErrorCode.INVALID_STATE, "Another vehicle owns this entrance permission");
            if (entrancePassages.entrySet().stream().anyMatch(e -> !e.getKey().equals(gateId) && e.getValue().equals(sessionId)))
                throw new ParkingException(ErrorCode.INVALID_STATE, "This vehicle already has another entrance permission");
            try { binding.gate().command(GateCommand.OPEN); }
            catch (RuntimeException ex) { recordEntryGateFailure(visit, binding.gate().deviceId()); throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Entrance OPEN rejected"); }
            entrancePassages.put(gateId, sessionId);
        }
        publish();
    }
    private void requireEntranceObserver(String deviceId, String gateId, boolean online) {
        DeviceView d = devices.get(deviceId);
        if (d == null || !d.locationId().equals(gateId) || (d.deviceType() != DeviceView.DeviceType.ENTRY_TERMINAL && d.deviceType() != DeviceView.DeviceType.CAMERA))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Entrance observer status has wrong type/location");
        if (online && d.operationalStatus() != DeviceView.Status.ONLINE) throw new ParkingException(ErrorCode.DEVICE_FAILURE, "Entrance observer is not ONLINE");
    }
    private void applyEntrance(DeviceEvent event) {
        DeviceView device = devices.get(event.deviceId());
        if (device == null || !layout.gates().contains(device.locationId()) || event.vehicle() == null || event.spaceId() != null || event.occurredAt().isAfter(clock.instant()))
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Invalid entrance vehicle/time/location evidence");
        String gateId = device.locationId(); requireEntranceObserver(event.deviceId(), gateId, false);
        boolean passed = event.type() == DeviceEventType.ENTRY_PASSED, authorized = false;
        ParkingSession updated = null;
        var binding = entranceBindings.get(gateId);
        if (!passed && event.sessionId() != null) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Detection precedes session submission");
        if (passed) {
            if (binding == null || !binding.passageDeviceId().equals(event.deviceId())) throw new ParkingException(ErrorCode.INVALID_REQUEST, "Crossing device has no explicit entrance binding");
            if (event.sessionId() != null) {
                var visit = requireSession(event.sessionId());
                if (!visit.vehicle().equals(event.vehicle()) || event.occurredAt().isBefore(visit.entryTime())
                        || (visit.parkingStartTime() != null && event.occurredAt().isAfter(visit.parkingStartTime()))
                        || journal.of(CoreRecord.Traffic.class).stream().anyMatch(t -> t.passed() && visit.sessionId().equals(t.sessionId())))
                    throw new ParkingException(ErrorCode.INVALID_REQUEST, "Entrance crossing does not match the visit/time");
                authorized = event.sessionId().equals(entrancePassages.get(gateId)) && !event.occurredAt().isAfter(visit.arrivalDeadline());
                if (visit.status() == SessionStatus.ASSIGNED && !event.occurredAt().isAfter(visit.arrivalDeadline())) {
                    var bay = layout.bays().stream().filter(b -> b.space().spaceId().equals(visit.spaceId())).findFirst().orElseThrow();
                    Instant deadline = event.occurredAt().plus(layout.operations().arrivalWindow(bay, gateId, arrivalWindow));
                    updated = new ParkingSession(visit.sessionId(), visit.vehicle(), visit.registeredUserId(), visit.membershipNumber(), visit.flightNumber(), visit.hall(),
                            visit.airline(), visit.plannedDuration(), visit.chargingRequired(), visit.accessibilityRequired(), visit.spaceId(), visit.status(),
                            visit.entryTime(), deadline, null, null, null, null, visit.pricingSchemeId(), visit.selectedTariffOptionId());
                }
            }
        }
        List<CoreRecord> records = new ArrayList<>();
        records.add(new CoreRecord.Traffic(UUID.randomUUID(), clock.instant(), financialSequence + 1, event.eventId(), event.sessionId(), gateId,
                event.occurredAt(), passed, authorized, updated != null));
        if (passed && !authorized) records.add(new CoreRecord.Incident(UUID.randomUUID(), clock.instant(), financialSequence + 2,
                CoreRecord.IncidentType.UNAUTHORIZED_ENTRY, event.eventId(), event.sessionId(), null, event.deviceId(), event.vehicle(), "Physical entrance observed without live opening authorization"));
        persist(new CoreStore.Change(null, updated, null, event).withJournal(records)); processedEvents.put(event.eventId(), event);
        if (updated != null) sessions.put(updated.sessionId(), updated);
        if (passed) {
            entrancePassages.remove(gateId, event.sessionId());
            try { binding.gate().command(GateCommand.CLOSE); }
            catch (RuntimeException ex) { recordEntryGateFailure(event.sessionId() == null ? null : requireSession(event.sessionId()), binding.gate().deviceId()); }
        }
    }
    private void recordEntryGateFailure(ParkingSession visit, String device) {
        if (journal.incidents().stream().anyMatch(i -> !i.cleared() && i.incident().type() == CoreRecord.IncidentType.ENTRY_GATE_FAILURE && device.equals(i.incident().deviceId()))) return;
        persist(new CoreStore.Change(null, null, null, null).withJournal(List.of(new CoreRecord.Incident(UUID.randomUUID(), clock.instant(), financialSequence + 1,
                CoreRecord.IncidentType.ENTRY_GATE_FAILURE, null, visit == null ? null : visit.sessionId(), null, device, visit == null ? null : visit.vehicle(), "Entrance gate command failed; inspect device before reopening"))));
    }
    private void expireEntrancePermissions(Instant now) {
        for (var permission : List.copyOf(entrancePassages.entrySet())) {
            var visit = requireSession(permission.getValue());
            if (visit.status() == SessionStatus.ASSIGNED && !now.isAfter(visit.arrivalDeadline())) continue;
            var binding = entranceBindings.get(permission.getKey());
            try { binding.gate().command(GateCommand.CLOSE); entrancePassages.remove(permission.getKey(), permission.getValue()); }
            catch (RuntimeException ex) { recordEntryGateFailure(visit, binding.gate().deviceId()); }
        }
    }
}
