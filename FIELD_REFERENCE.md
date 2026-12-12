<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Field reference

All references are non-null unless annotated `@Nullable`. Blank required strings and null list elements are rejected. Records are immutable snapshots. Conditional lifecycle rules are Core responsibilities, not automatic record validation.

Approved Gate-query addition: `ParkingService.getGateIds()` returns `List<String>`.
Configured Core preserves all Gate IDs and their order from the airport configuration, including
when a zone or airport has no bays. The returned list is immutable. Legacy implementations inherit
an empty list. Devices bind a gate-related `locationId` to one of these IDs; direction/role is not
inferred from an ID's spelling. Explicit exit binding is documented in `docs/PAYMENT_EXIT.md`.

Leader-approved membership addition: `MembershipService.findEligibility(String, Instant)` returns
`Optional<MembershipEligibility>`; legacy implementations inherit Optional.empty(). Core requires
verified entry-time eligibility for member billing. Its later pricing uses the saved copy, not
an untrusted category from a customer or a fresh lookup that could rewrite history. See
`docs/MEMBER_PRICING.md` for that earlier milestone. The later approved operations additions
are documented in `docs/CORE_COMPLETION.md`; old source constructors remain available.

Persistence is owned by Core (`mia.parking.core.persistence`); its storage records are not new
GUI/device DTOs. A resumed service preserves the existing shared models, session IDs, timestamps,
state versions and pricing selection. `getDevices()` starts empty after recovery, until devices
report fresh status. See `docs/CORE_PERSISTENCE.md` for initialization and transaction behavior.

| Field | Java type | Nullable | Contract |
|---|---|---|---|
| `Vehicle.plateNumber` | `String` | No | Nonblank identity supplied by the entry/device flow; comparisons are exact |
| `Vehicle.countryCode` | `String` | No | ISO country code |
| `Vehicle.kind` | `VehicleKind` | No | CAR, MOTORCYCLE or COMMERCIAL; old two-argument constructor defaults to CAR |
| `RegisteredUser.userId` | `UUID` | No | Stable registered user ID |
| `RegisteredUser.displayName` | `String` | No | Nonblank name |
| `RegisteredUser.membershipNumber` | `String` | Yes | Unique when supplied |
| `MembershipEligibility.userId` | `UUID` | Yes | Matches registered user when present; null permits verified membership without a registered-user association |
| `MembershipEligibility.membershipNumber` | `String` | No | Unique verified number; nonblank with no surrounding whitespace |
| `MembershipEligibility.category` | `MemberCategory` | No | SUBSCRIBER, AIRPORT_EMPLOYEE, AIRLINE_STAFF or PROFESSIONAL_TRANSPORT |
| `MembershipEligibility.validFrom` | `Instant` | No | Inclusive start of eligibility |
| `MembershipEligibility.validUntil` | `Instant` | No | Exclusive end; strictly after validFrom |
| `MembershipEligibility.subscriptionPlanId` | `String` | Yes | Required and known for active PROFESSIONAL_TRANSPORT plans; null for other categories |
| `ParkingSpace.spaceId` | `String` | No | Unique stable ID |
| `ParkingSpace.hall` | `Hall` | No | Hall served |
| `ParkingSpace.zone` | `String` | No | Signage zone |
| `ParkingSpace.floor` | `int` | No | Signed floor number |
| `ParkingSpace.chargingAvailable` | `boolean` | No | Charger capability |
| `ParkingSpace.accessible` | `boolean` | No | Accessible bay capability |
| `ParkingSpaceState.spaceId` | `String` | No | References ParkingSpace |
| `ParkingSpaceState.occupancy` | `OccupancyStatus` | No | FREE iff sessionId is null |
| `ParkingSpaceState.operation` | `OperationalStatus` | No | Independent of occupancy |
| `ParkingSpaceState.sessionId` | `UUID` | Yes | Required for RESERVED or OCCUPIED |
| `ParkingSpaceState.version` | `long` | No | Nonnegative optimistic version |
| `ParkingSpaceState.updatedAt` | `Instant` | No | Core clock time |
| `ParkingSession.sessionId` | `UUID` | No | One ID for every visit including occasional visitors |
| `ParkingSession.vehicle` | `Vehicle` | No | Vehicle visiting |
| `ParkingSession.registeredUserId` | `UUID` | Yes | Null for occasional visitors |
| `ParkingSession.membershipNumber` | `String` | Yes | Validated membership if provided; independent of user registration |
| `ParkingSession.flightNumber` | `String` | Yes | Resolved flight; may be absent for hall-only input |
| `ParkingSession.hall` | `Hall` | No | Requested hall |
| `ParkingSession.airline` | `String` | Yes | Resolved airline; may be absent for hall-only input |
| `ParkingSession.plannedDuration` | `Duration` | No | Positive resolved duration; never null |
| `ParkingSession.pricingSchemeId` | `String` | Yes | Required with selectedTariffOptionId in pricing-enabled Core; null only for older unpriced fixtures |
| `ParkingSession.selectedTariffOptionId` | `String` | Yes | Package fixed at entry; preserved through all state transitions |
| `ParkingSession.chargingRequired` | `boolean` | No | Entry requirement |
| `ParkingSession.accessibilityRequired` | `boolean` | No | Entry requirement |
| `ParkingSession.spaceId` | `String` | No | Assigned bay |
| `ParkingSession.status` | `SessionStatus` | No | Lifecycle defined in README |
| `ParkingSession.entryTime` | `Instant` | No | Accepted entry time |
| `ParkingSession.arrivalDeadline` | `Instant` | No | Deadline to reach assigned bay |
| `ParkingSession.parkingStartTime` | `Instant` | Yes | Set only on confirmed space arrival |
| `ParkingSession.leaveSpaceTime` | `Instant` | Yes | Set on confirmed space departure |
| `ParkingSession.exitDeadline` | `Instant` | Yes | Normally set with leaveSpaceTime; a CLOSED unparked no-show retains its arrival deadline as the original overdue boundary |
| `ParkingSession.exitTime` | `Instant` | Yes | Set on confirmed airport exit |
| `Payment.paymentId` | `UUID` | No | Stable ID |
| `Payment.sessionId` | `UUID` | No | Charged visit |
| `Payment.amount` | `BigDecimal` | No | Nonnegative; currency scale via Core rounding policy |
| `Payment.currency` | `Currency` | No | Configured currency |
| `Payment.method` | `PaymentMethod` | No | Payment channel |
| `Payment.status` | `PaymentStatus` | No | PAID only after successful confirmation |
| `Payment.paidAt` | `Instant` | Yes | Present iff PAID |
| `Payment.reference` | `String` | Yes | Provider or receipt reference |
| `EntryRequest.requestId` | `UUID` | No | Idempotency key |
| `EntryRequest.vehicle` | `Vehicle` | No | Required vehicle |
| `EntryRequest.flightNumber` | `String` | Yes | At least one of flightNumber, hall, airline is required; known flight resolves its destination |
| `EntryRequest.hall` | `Hall` | Yes | Configured destination hall; must agree with a supplied catalog flight |
| `EntryRequest.airline` | `String` | Yes | Airline-only input selects its earliest upcoming configured flight |
| `EntryRequest.entranceGateId` | `String` | Yes | Configured Gate ID used for the initial travel budget; old constructors default null |
| `EntryRequest.requestedDuration` | `Duration` | Yes | Legacy input; when pricing is connected it must match exactly one option, or agree with an explicit option ID |
| `EntryRequest.selectedTariffOptionId` | `String` | Yes | Configured package ID; null with null duration means default; unknown/conflicting selection fails before allocation |
| `EntryRequest.membershipNumber` | `String` | Yes | Optional; Core validates eligibility |
| `EntryRequest.chargingRequired` | `boolean` | No | Only matching spaces |
| `EntryRequest.accessibilityRequired` | `boolean` | No | Only matching spaces |
| `EntryResult.sessionId` | `UUID` | No | Created visit ID |
| `EntryResult.spaceId` | `String` | No | Allocated bay |
| `EntryResult.directions` | `String` | No | Human-readable route |
| `EntryResult.arrivalDeadline` | `Instant` | No | Reach bay by this instant |
| `EntryResult.resolvedDuration` | `Duration` | No | Selected/default package duration when pricing is connected; legacy Core resolves the duration policy |
| `PricingCatalogView.schemeId` | `String` | No | Loaded scheme/version label |
| `PricingCatalogView.currency` | `Currency` | No | Currency for all package prices |
| `PricingCatalogView.defaultOptionId` | `String` | No | ID of one listed option |
| `PricingCatalogView.options` | `List<TariffOptionView>` | No | Immutable options in configuration order, unique IDs |
| `TariffOptionView.id` | `String` | No | ID submitted at entry |
| `TariffOptionView.duration` | `Duration` | No | Positive planned duration, used as overtime threshold |
| `TariffOptionView.price` | `BigDecimal` | No | Nonnegative undiscounted V1 package price or V2 rate at the planned duration; actual amount due comes from SessionView |
| `SpaceView.spaceId` | `String` | No | Bay label |
| `SpaceView.hall` | `Hall` | No | Hall |
| `SpaceView.zone` | `String` | No | Zone |
| `SpaceView.floor` | `int` | No | Floor |
| `SpaceView.chargingAvailable` | `boolean` | No | Charger capability |
| `SpaceView.accessible` | `boolean` | No | Accessibility capability |
| `SpaceView.occupancy` | `OccupancyStatus` | No | Live occupancy |
| `SpaceView.operation` | `OperationalStatus` | No | Enablement |
| `SpaceView.version` | `long` | No | State version |
| `SessionView.sessionId` | `UUID` | No | Visit ID |
| `SessionView.plateNumber` | `String` | No | Display plate |
| `SessionView.spaceId` | `String` | No | Assigned bay |
| `SessionView.status` | `SessionStatus` | No | Visit status |
| `SessionView.entryTime` | `Instant` | No | Entry |
| `SessionView.arrivalDeadline` | `Instant` | No | Arrival deadline |
| `SessionView.parkingStartTime` | `Instant` | Yes | Confirmed arrival |
| `SessionView.leaveSpaceTime` | `Instant` | Yes | Confirmed departure |
| `SessionView.exitDeadline` | `Instant` | Yes | Exit deadline |
| `SessionView.exitTime` | `Instant` | Yes | Exit |
| `SessionView.amountDue` | `BigDecimal` | No | Immediate balance: parking plus confirmed fines minus paid/automatic-settled/deferred amounts; unpaid monthly debt is queried separately; parking fee freezes at bay departure |
| `SessionView.currency` | `Currency` | No | Balance currency |
| `DashboardView.generatedAt` | `Instant` | No | Snapshot time |
| `DashboardView.spaces` | `List<SpaceView>` | No | Immutable complete space list |
| `DashboardView.activeSessions` | `List<SessionView>` | No | Immutable nonterminal visit list |
| `PaymentRequest.requestId` | `UUID` | No | Idempotency key |
| `PaymentRequest.sessionId` | `UUID` | No | Visit to pay |
| `PaymentRequest.amount` | `BigDecimal` | No | Exact current unpaid balance after leaving the bay; Core rechecks |
| `PaymentRequest.currency` | `Currency` | No | Must match quote |
| `PaymentRequest.method` | `PaymentMethod` | No | Current visitor simulator supports CARD; CASH and unverified MEMBERSHIP are rejected |
| `PaymentResult.paymentId` | `UUID` | No | Payment ID |
| `PaymentResult.status` | `PaymentStatus` | No | Outcome |
| `PaymentResult.remainingDue` | `BigDecimal` | No | Balance after operation |
| `PaymentResult.currency` | `Currency` | No | Currency |
| `PaymentResult.receipt` | `String` | Yes | Receipt only on success |
| `DeviceEvent.eventId` | `UUID` | No | Deduplication key |
| `DeviceEvent.deviceId` | `String` | No | Configured emitting device |
| `DeviceEvent.type` | `DeviceEventType` | No | Event discriminator |
| `DeviceEvent.occurredAt` | `Instant` | No | Device observation; Core checks clock skew |
| `DeviceEvent.sessionId` | `UUID` | Yes | Required for bay arrival/departure and exit; null for detection; optional only for an unidentified physical ENTRY_PASSED |
| `DeviceEvent.spaceId` | `String` | Yes | Required for space arrival/departure |
| `DeviceEvent.vehicle` | `Vehicle` | Yes | Required for ENTRY_DETECTED and ENTRY_PASSED; if supplied for a known visit it must match |
| `DeviceEvent.detail` | `String` | Yes | Required for device fault; optional diagnostic otherwise |

Entry milestone additions: Hall.id is a nonblank configured identifier. SpaceView.groupId is populated for all configured bays and may be null in older GUI fixtures. ParkingSpace.hall and SpaceView.hall describe the closest hall; EntryRequest.hall and ParkingSession.hall describe the requested destination. Group distance maps use whole metres. See README for the airport JSON schema.

## Approved operational and membership additions

See [operation rules and GUI/device integration](docs/OPERATIONS_MEMBERSHIP.md) for examples.
That milestone retained EntryRequest, SessionView, Payment and DeviceEvent components. The later
operations extension adds EntryRequest.entranceGateId and nullable destination alternatives;
SessionView, Payment and DeviceEvent component lists are still unchanged.

| Record / fields | Meaning |
| --- | --- |
| AlertView.alertId / type / raisedAt | Stable incident UUID, incident kind, Core detection time |
| AlertView.resolvedAt | Nullable resolution time; absent means active, distinct from manual acknowledgement |
| AlertView.sessionId / spaceId / deviceId | Nullable context; visit timeouts bind a visit and bay; device faults bind device and optional bay |
| AlertView.message | Nonblank diagnostic |
| MemberAccountView.membershipNumber / user / category | Verified number, optional RegisteredUser and operator-assigned category |
| MemberAccountView.validFrom / validUntil / enabled / version | Qualification interval `[start,end)`, access switch and optimistic version |
| MemberAccountView.monthlyPlanId / monthlyStart / monthlyEnd | All nullable together; transport paid coverage only, separate from qualification |
| MemberUpdateRequest.requestId / expectedVersion | Replay key and displayed version; zero creates, positive updates |
| MemberUpdateRequest.membershipNumber / user / category / validFrom / validUntil / enabled | Requested operator profile; no client-written paid interval |
| MonthlyPlanView.id / price / currency / period / maximumVisitDuration | Configured plan and full purchase price; V2 CALENDAR_MONTH or ROLLING_MONTH |
| SubscriptionPurchaseRequest.requestId / membershipNumber / planId / expectedMemberVersion | Replay key, target and displayed account version |
| SubscriptionPurchaseRequest.amount / currency / method | Exact configured price/currency; local simulated CARD only |
| SubscriptionPurchaseResult.requestId / transactionId / membershipNumber / planId | Request and independent monthly transaction identifiers |
| SubscriptionPurchaseResult.status / amount / currency | PAID with simulated collected amount, or FAILED with zero collected |
| SubscriptionPurchaseResult.periodStart / periodEnd / receipt / memberVersion | PAID interval and SIMULATED-MONTHLY receipt; nullable interval/receipt on failure; account version after outcome |

ParkingService adds compatible default `getAlerts()`. MembershipManagementService separately
provides getMembers, findMember, updateMember, monthlyPlans, purchaseOrRenew and
getSubscriptionPurchases. Shared method signatures are in the source interfaces; all returned
lists/projections are immutable. Qualification changes never overwrite visit-entry eligibility.
