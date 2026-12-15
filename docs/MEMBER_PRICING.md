<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Verified membership and version 2 pricing

The team leader approved this extension and will notify B/C of the shared additions below.
The two original V1 files and their EUR 15.00 / EUR 12.00 visitor demonstration are preserved.
Two additional V2 files express elapsed-hour/day/week rates, conditional member reductions and
already-active transport subscriptions. All prices are demonstration data chosen by the group.

## Run the classroom demonstration

Run `mia.parking.demo.MemberPricingDemo` with the repository root as the working directory and
no arguments. It runs `pricing-standard-v2.json` and `pricing-flexible-v2.json`, using the current
airport layout and `members-demo.json`. Every row starts fresh Core and B's simulated bay sensor;
time advances immediately. The local seven-bay edit works without changing Java.

Optional arguments are `[airport-json] [v2-pricing-json] [members-json]`. One airport argument
still compares both bundled V2 tariffs; supplying a tariff runs that one file. For a teacher's
different catalog, use `PricingConfigDemo` to validate arbitrary option IDs and rates. The member
classroom scenario needs options for 12 hours, 24 hours and 16 days, and looks up their configured
IDs by duration; it does not require a particular spelling such as `DAYS_16`.

| Output column | Meaning / 中文 |
| --- | --- |
| `Park fee` | Full parking charge for the actual stay / 实际停车时长的原价 |
| `Discount` | Reduction due to verified category / 经核实的会员或员工折扣金额 |
| `Monthly` | Amount covered by an already-active monthly plan / 已生效月包承担的停车费 |
| `Extra` | Additional fee for exceeding the selected planned duration / 超过所选预计时长的额外费用 |
| `Due` | `Park fee - Discount - Monthly + Extra` / 本次应付费用；演示尚未支付 |

The four sections show equal two-hour stays, the exact 24-hour boundary, 16 days, and overtime /
monthly expiry. Each row also verifies that 20 minutes after bay departure does not change its fee.
The visits finish at AWAITING_EXIT. `PaymentExitDemo` demonstrates simulated payment and physical
exit separately; real-MySQL tests also cover discounted payment, exit and recovery together.

| Example, before payments | Standard V2 | Flexible V2 |
| --- | ---: | ---: |
| Visitor, 2 h | EUR 7.00 | EUR 9.00 |
| Subscriber, 2 h | EUR 5.60 | EUR 7.20 |
| Airport employee / airline staff, 2 h | EUR 3.50 | EUR 4.50 |
| Active transport plan, 2 h | EUR 0.00 | EUR 0.00 |
| Airport employee, exactly 24 h (planned 24 h) | EUR 25.00 | EUR 22.00 |
| Airline staff, exactly 24 h (planned 24 h) | EUR 12.50 | EUR 11.00 |
| Visitor, 16 days (planned 16 days) | EUR 245.00 | EUR 210.00 |

## Billing choices and boundaries

The assigned bay is billed from sensor arrival to departure. For new admissions, Core also counts
wrong-bay intervals closed by a sensor when the arrival or departure identifies the same vehicle.
Overlaps count once. Gaps between bays and travel to either gate are excluded. A patrol report alone
can support a security decision. Metering requires the paired physical readings. A confirmed
zero-length stay in the assigned bay starts the minimum hourly band.

A card receipt or member posting settles the parking measured so far. Additional verified parking
after settlement is priced as a new period. Overtime and visit-duration limits use the total
occupied time for the visit. The physical exit closes the parking bill.

In an airport with automatic member billing, airport and airline staff defer discounted parking
to month end and pay overtime and confirmed security fines at exit. For an H2 stay of 3 h 1 min
under the standard operations tariff, EUR 6.00 is deferred and EUR 8.00 is due at the exit.

V2 first takes complete seven-day weeks, then the cheapest combination of **exactly** the
remaining whole days using the one-, two- and three-day prices, then a covering hourly band for
the remaining fraction of a day. A day is 24 elapsed hours, not a calendar date. It does not buy
an unused week early to cap a shorter stay. Standard examples: 4 days = 3 + 1 = EUR 85;
6 days = 3 + 3 = EUR 120; 7 days = EUR 100; 16 days = 2 x EUR 100 + EUR 45 = EUR 245.
An hourly band includes its upper boundary; the next nanosecond enters the next applicable band.

The selected option describes **planned duration**. Its catalog price is the undiscounted V2
rate at that duration, not a prepaid minimum. Actual parking may be shorter or longer. Overtime
is an additional penalty based on actual parking beyond planned duration, rounded up to started
hours; it is charged in addition to the elapsed parking rate. Reductions cover only parking fees.
For example, Standard subscriber H2 with 3 h 1 min: EUR 12 parking - EUR 2.40 discount +
2 x EUR 4 overtime = EUR 17.60. `SessionView.amountDue` then subtracts successful payments.

| Verified category | Bundled V2 rule |
| --- | --- |
| `SUBSCRIBER` | 20% reduction of parking fee, any duration |
| `AIRPORT_EMPLOYEE` | 50% only when actual parking is strictly below 24 h; exactly 24 h gets no employee reduction |
| `AIRLINE_STAFF` | 50% regardless of parking duration |
| `PROFESSIONAL_TRANSPORT` | An already-active plan covers parking fees for visits at most 24 h, subject to its validity interval |

Qualification is checked at entry and saved with the visit. An unknown, inactive or unverifiable
supplied number is rejected **before reservation**. A driver may explicitly enter as an ordinary
visitor by omitting the membership number. Core never manufactures registration or trusts a
category supplied by GUI. Ordinary member eligibility is fixed at entry, with duration conditions
evaluated at billing time; later directory changes or expiry do not rewrite completed visits.

Transport coverage additionally requires parking end before `validUntil`. The entitlement uses
`[validFrom, validUntil)`; exactly at `validUntil` is expired. A visit longer than the configured
limit, or ending outside the active period, falls back to the **full visitor parking rate for that
visit**, plus any planned-duration overtime. The charge explanation records why coverage failed.
The relevant end is bay departure, not physical exit, so leaving-to-exit travel cannot reprice it.
Monthly coverage does not waive a separate planned-duration overtime penalty.

The source brief specifies discount percentages, employee duration restrictions, monthly visit
limits and week/day composition. Exact remaining-day optimization, expiry fallback and the
separation of parking fees from penalties are the team's explicit implementation choices.
Diagnostic notices do not implement security alerts or a periodic timeout scanner.

## Create a V2 pricing file

Copy `files/config/pricing-standard-v2.json` or `pricing-flexible-v2.json`, assign a new `schemeId`,
then edit the data. These two files have the same schema. The README's numeric, money, ID,
currency and option-duration validation also applies. V1 files omit `schemaVersion`; V2 requires
the integer `2`. Explicit `1`, strings, duplicate keys, unknown fields and trailing documents fail.

| V2 field | Required value or validation |
| --- | --- |
| `schemaVersion` | Integer `2` |
| `schemeId`, `currency`, `defaultOptionId` | Nonblank scheme, Java-supported currency, an existing option below 24 h |
| `durationOptions` | Nonempty unique IDs; positive HOUR/DAY/WEEK quantities resolving to whole seconds; prices equal the V2 rate at each planned duration |
| `billing.startField` / `endField` | `parkingStartTime` / `leaveSpaceTime` |
| `billing.baseCharge` | `ELAPSED_WEEK_DAY_HOUR` |
| `billing.overtime` | `unit: STARTED_HOUR`, nonnegative `feePerUnit` |
| `billing.discountAppliesTo` | `PARKING_FEE_ONLY` |
| `billing.discountCombination` | `HIGHEST_ELIGIBLE_ONLY`; each verified entitlement has one category |
| `billing.roundingMode` / `decimalPlaces` | Supported Java rounding mode except UNNECESSARY; scale equals the currency's fraction digits |
| `discounts[].userType` / `discountPercent` | Unique SUBSCRIBER / AIRPORT_EMPLOYEE / AIRLINE_STAFF; percentage in [0,100] |
| `discounts[].maximumHoursExclusive` | Required field: `null` for no duration bound, otherwise positive hours resolving to whole seconds |
| `subscriptions[].id` / `userType` / `period` | Unique plan ID / `PROFESSIONAL_TRANSPORT` / `CALENDAR_MONTH` or `ROLLING_MONTH` in V2 |
| `subscriptions[].price` | Nonnegative monthly price, not an amount charged again on each visit |
| `subscriptions[].coveredVisitRule` | `ENTRY_AND_PARKING_END_WITHIN_ACTIVE_PERIOD` |
| `subscriptions[].maximumVisitHours` | Positive hours resolving to whole seconds; inclusive limit (bundled value 24) |
| `rates.hourly` | Nonempty `{upToHours, price}` bands; strictly increasing integer boundaries in 1..24, final boundary 24; nondecreasing nonnegative prices |
| `rates.daily` | Exactly one `{days, price}` entry each for 1, 2 and 3 days; nonnegative, nondecreasing prices |
| `rates.weeklyPrice` | Nonnegative whole-week rate |
| `rates.composition` | `FULL_WEEKS_THEN_EXACT_DAYS_THEN_HOURLY_BAND` |

Both `discounts` and `subscriptions` are required arrays; they may be empty. All fields are
required and non-null except the explicitly nullable discount bound. Option IDs are arbitrary;
`DAYS_16` is an example, not a required ID in the loader. After changing rates, update affected
option prices too. The validation error identifies a mismatched option instead of showing an
inconsistent GUI catalog. Validate custom files by running `PricingConfigDemo` with their paths.

Changing a file affects a **new in-memory service or new installation**. A restarted persistent
deployment continues using its saved rules; tariff activation/migration within a live deployment
is not implemented. Do not re-run init over the existing database to switch its prices.

## Verified member data and persistent installation

`files/config/members-demo.json` contains four fictional, verified profiles. It is initial Core
data, not a form on which a customer may choose an employee discount. The root has
`schemaVersion: 1` and `members: [...]`. Each member is:

```json
{
  "user": {
    "userId": "20262480-0000-4000-8000-000000000001",
    "displayName": "Demo Subscriber",
    "membershipNumber": "DEMO-SUBSCRIBER"
  },
  "eligibility": {
    "userId": "20262480-0000-4000-8000-000000000001",
    "membershipNumber": "DEMO-SUBSCRIBER",
    "category": "SUBSCRIBER",
    "validFrom": "2026-01-01T00:00:00Z",
    "validUntil": "2028-01-01T00:00:00Z",
    "subscriptionPlanId": null
  }
}
```

Membership numbers and non-null user IDs must be unique; profile IDs/numbers must agree.
A verified member may have `user: null` and eligibility `userId: null`, preserving the existing
independence between registration and membership. Transport requires a known `subscriptionPlanId`;
other categories require null. Validity must be nonempty. The bundled transport period is
November 2026; the accelerated demo uses fixed dates inside/bordering that period. Adjust trusted
test entitlements for a later real-clock demonstration.

For a **new, separate empty database**, run RecoveryDemo with:

```text
init files/config/airport-config.json files/config/pricing-standard-v2.json files/config/members-demo.json
park DEMO-SUBSCRIBER
resume
leave
pay
exit
resume
```

Each line is a separate JVM with the same local MIA_DB_* environment. After initialization,
members, per-visit eligibility and tariff evidence come from MySQL. `resume` never rereads the
member file. A very short Standard subscriber stay costs EUR 4.00 less 20% = EUR 3.20.
Finish leave/pay/exit within the exit grace. The existing V1 demo database remains usable.

The installation profile still represents a previously verified, already-active entitlement;
loading that fixture does not collect money. The new MembershipManagementService supports
operator account changes and simulated monthly purchase/renewal. `pricing-operations.json`
uses a rolling month from purchase; old V2 examples retain CALENDAR_MONTH. See
[monthly rules and administration APIs](OPERATIONS_MEMBERSHIP.md). C's administration screen
and real bank collection remain to be integrated.

## Shared changes to notify B and C

- Added `MemberCategory` and `MembershipEligibility` to domain. `RegisteredUser` stays unchanged.
- Added default `MembershipService.findEligibility(String, Instant)`, returning Optional.empty()
  in old implementations. An old `isValid() == true` alone cannot grant a priced member entry.
- `EntryRequest` and `SessionView` fields stay unchanged. C submits only the optional membership
  number and selected option ID, and displays Core's amount/currency. C does not calculate discounts.
- `TariffOptionView.price` is a V1 package price or a V2 undiscounted planned-duration reference.
  Label it as a reference for the planned duration; the authoritative amount due is in SessionView.
- A stores the verified entry-time entitlement atomically with reservation. `ChargeBreakdown`,
  MemberDirectory and backup/storage classes are Core-owned, not new GUI/device interfaces.
- B's space/exit events and gate commands are unchanged. Devices and GUI must share the same Core.
- The previously approved payment contract remains: successful payment clears the unpaid balance;
  requestExit authorizes the explicitly bound gate; only observed EXIT_DETECTED closes the visit.

The member-pricing milestone passed 198 tests, including 27 real-MySQL cases. The current total
is reported in README; the additional purchase/operations milestone is described separately.
Member tests cover exact and
sub-second boundaries, both configurations, invalid credentials, immutable visit eligibility,
long stays, monthly expiry, rollback, historical payments and backup restoration.
