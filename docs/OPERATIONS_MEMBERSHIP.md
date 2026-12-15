<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Timeouts, incidents and monthly purchase

The approved additions are `ParkingService.getAlerts()`, the separate
`MembershipManagementService`, and the DTOs described below. EntryRequest, SessionView,
parking Payment records and DeviceEvent signatures are unchanged. Use the same Core instance
for the GUI, membership administration, B's status reporter and event handler.

## Demonstrate in IntelliJ

Working directory: the repository root. Both demos run in memory with an accelerated UTC clock,
need no database credentials, and print numbered sections separated by blank lines.

| Main class | Empty Program arguments demonstrate |
| --- | --- |
| `mia.parking.demo.MembershipManagementDemo` | Create account, decline, purchase, replay, early renewal, suspend/re-enable, a covered visit, expiry |
| `mia.parking.demo.OperationsDemo` | No-show cancellation, bay reuse, parking overtime, B sensor fault/self-test, manual reactivation, exit timeout |

Both accept `[airport-json] [pricing-json]`. Monthly management defaults to the **new**
`files/config/pricing-operations.json` (V2, `ROLLING_MONTH`); the timeout demo defaults to the
original V1 Standard tariff. Both use the seven-bay classroom layout in `files/config/airport-config.json`.
The monthly demo needs a monthly plan and a planned-duration option that cover at least two hours.
The original `DeviceSimulationDemo` and `PaymentExitDemo` still compare both V1 tariffs.

Suggested explanation:

> 我现在把会员资格和已购买的月包分开管理。账户审核通过后，还要成功购买月包，运输用户才可入场。
> 月包按购买时刻加一个月计算，提前续费从原到期时间顺延；失败或重复请求不会多扣钱或重复加一个月。
> 超时也分情况：未到位释放预留，已经停车保留占用并告警，离位后等待真实出口事件。
> 设备故障会停用对应车位，但保留里面的车辆；维修后还需要操作员确认重新启用。

> Verified membership and paid monthly coverage are separate. Transport entry requires both.
> A purchase lasts one month from its start; early renewal extends the existing expiry.
> Failed or repeated requests do not add coverage or collect another payment.
> No-shows release reservations; parked vehicles keep their occupied bays when overdue.
> A device fault disables its bay without deleting the vehicle, and reactivation needs an operator.

## Monthly rules decided by the team leader

The new sample retains the existing Standard V2 parking rates and EUR 180 monthly demonstration
price, changing the scheme ID and monthly period to `ROLLING_MONTH`. Original V1 and V2 examples
are preserved. This is a project policy choice, not an additional rule claimed from the assignment.

- UTC date/time arithmetic. New or expired coverage starts at the successful purchase time.
- Add **one calendar month**, keeping the time of day. Clamp a missing day to the next month's
  last day: 31 January 2027 08:30 UTC -> 28 February 2027 08:30 UTC. This is not a fixed 30 days.
- Early renewal starts at the current expiry and adds one month to that date. Thus that February
  expiry renews to **28 March**, rather than remembering an original 31st-day anchor.
- Intervals are `[start, end)`: start included, exact expiry excluded. No automatic renewal.
- Full configured price per purchase/renewal; no proration, refund or real bank collection.
- Legacy V2 `CALENDAR_MONTH` is still supported: a new purchase ends at next month's first day,
  00:00 UTC; early renewal extends to the following month boundary. Existing config/deployments
  are never silently converted. V1 continues to accept only its original calendar-month format.
- An unexpired plan cannot change to a different plan ID. Account validity must cover the full
  interval. A paid interval cannot be shortened by a profile edit; disabling the account can
  suspend access while retaining its paid history. This does not create a refund.
- Existing visits keep entry-time eligibility. Later edits, suspension or renewal affect future
  entries; they do not recalculate an existing visit's discount or extend its captured monthly end.
- The configured per-visit limit and parking-end-before-expiry rule remain enforced. With the
  supplied config, monthly parking coverage is limited to 24 hours per visit. Planned-duration
  overtime is still separate; the monthly fee is not a parking-payment record.

Teacher-created tariffs: copy `pricing-operations.json`, give it a distinct `schemeId`, then edit
the validated prices, options, limits and `subscriptions[].period`. Use exactly `ROLLING_MONTH`
or `CALENDAR_MONTH` in V2. All existing V2 field requirements still apply; see
[MEMBER_PRICING.md](MEMBER_PRICING.md). The loader rejects unknown fields/period values,
duplicate IDs, missing defaults and invalid monetary/duration values.

In an existing database the installed JSON remains authoritative. Point a **new, empty**
deployment's `RecoveryDemo init` at the new tariff to install it; do not rerun init over the
existing V1 classroom database. Live tariff migration remains separate work.

## C's integration: member administration

`EntryParkingService` implements `MembershipManagementService` for a Core-managed V2 deployment.
V1 or an external custom MembershipService reports `INVALID_STATE` for these admin methods.
These are trusted operator operations; visitor entry must never accept a self-declared discount
category or paid interval. Authentication/role enforcement for the eventual administration screen
still belongs to the application integration.

| Method | GUI use |
| --- | --- |
| `getMembers()` / `findMember(number)` | Read immutable account projections |
| `updateMember(request)` | Create with expectedVersion=0; edit/suspend/re-enable with the displayed version |
| `monthlyPlans()` | Read plan IDs, price, currency, period and maximum single-visit duration |
| `purchaseOrRenew(request)` | Submit a plan, exact displayed price/currency, CARD, and displayed member version |
| `getSubscriptionPurchases(number)` | Read immutable successful and failed outcomes for that account |

`MemberAccountView`: membershipNumber, optional RegisteredUser, category, qualification
validFrom/validUntil, enabled, version, optional monthlyPlanId/monthlyStart/monthlyEnd.
Qualification and paid coverage are separate. A transport account without coverage cannot enter.
Registered user ID cannot be reassigned to another number or removed from an existing linked
account. Numbers are case-sensitive and cannot contain leading/trailing whitespace.

`MemberUpdateRequest`: requestId, membershipNumber, optional user, category, validFrom,
validUntil, enabled, expectedVersion. Monthly dates are not submitted by the GUI.

`SubscriptionPurchaseRequest`: requestId, membershipNumber, planId, expectedMemberVersion,
amount, currency, method. Only simulated CARD is supported. Validate before requesting payment;
an unknown plan, suspended/unqualified account, stale version or mismatched amount is rejected.

`SubscriptionPurchaseResult`: requestId, transactionId, membershipNumber, planId, status, amount,
currency, optional periodStart/periodEnd/receipt, memberVersion. `PAID` reports the simulated
collected amount and newly purchased interval. `FAILED` reports zero collected, no interval or
receipt, and the unchanged member version. Receipts start with `SIMULATED-MONTHLY/`.

Generate one UUID for an operation and reuse **the exact request** if its outcome is unknown.
Replays return the original outcome even if the account subsequently changes. Changed content
or reusing a UUID across member update/purchase operations gives `DUPLICATE_CONFLICT`.
A declined attempt needs a new UUID to try payment again. Refresh on a version conflict.
Two distinct purchases using the same displayed account version cannot both extend coverage.
Member request keys are separate from entry/parking-payment request keys.

Legacy `members-demo.json` remains an installation seed for already-verified/paid entitlements.
For legacy transport profiles, the old interval represents paid coverage, so import gives that
account an open-ended qualification (`Instant.MAX`) and preserves the original paid interval.
An operator can set explicit qualification dates later, subject to the paid-interval rule.
Original installation profiles remain immutable evidence; later overrides and their audit ledger
are saved separately. Nontransport legacy qualification dates are preserved as-is.

## B/C's integration: incidents and lifecycle

`ParkingService.getAlerts()` defaults to an empty immutable list for old GUI mocks. Core returns
history including resolved incidents. AlertView contains alertId, type, raisedAt, optional
resolvedAt/sessionId/spaceId/deviceId, message; `active()` means resolvedAt is absent. Times are
Core detection/resolution times, not replacements for the sensor's observation timestamps.
Condition resolution is distinct from an operator acknowledging an alert. No manual acknowledge
or no-show security-clearance endpoint is introduced in this milestone.

| Incident | Business effect and resolution |
| --- | --- |
| ARRIVAL_TIMEOUT | Strictly after arrivalDeadline, ASSIGNED -> CANCELLED and its reservation -> FREE atomically. Keep disabled status and full visit history. Remains active for security follow-up. |
| PARKING_OVERTIME | Strictly after parkingStart + plannedDuration. Remain PARKED/OCCUPIED; configured overtime pricing applies. Resolve on SPACE_LEFT. |
| EXIT_TIMEOUT | Strictly after exitDeadline. Remain AWAITING_EXIT; no travel charge added and automatic opening blocked. Resolve on actual EXIT_DETECTED. |
| DEVICE_FAULT | One active incident per device episode. A SPACE_SENSOR or CAMERA bound to a configured bay disables that bay while preserving occupancy and session. Resolve on fresh ONLINE. |
| GATE_FAILURE | Rejected OPEN/CLOSE is visible. Resolve when the corresponding command/retry succeeds. Preserve recorded physical exits even if closure fails. |

Exact deadlines remain inclusive. Repeated checks/status reports do not duplicate incidents.
A late departure or physical exit creates a resolved timeout incident even if no timer tick
previously detected it. A late event cannot reclaim a bay after a no-show was cancelled and the
bay was reassigned; physical reconciliation/security intervention is still required in that case.

B keeps existing DeviceEvent fields. Route DEVICE_FAULT as well as SPACE_ARRIVED, SPACE_LEFT and
EXIT_DETECTED. Report FAULT status first, then the fault event with a nonblank detail, null
sessionId/spaceId/vehicle and an observation time no later than Core's clock. The registered
device location provides the fault's bay binding. The status and event describe **one** incident;
event UUID replay is durable. ENTRY_DETECTED is still deferred for entry capture.

Normal OFFLINE shutdown is not a fault and does not disable all bays. After a successful self-test
or reconnect reports ONLINE, the fault resolves but the bay stays DISABLED. An operator calls
`setSpaceOperation(spaceId, ENABLED)` explicitly; Core refuses while any active bay fault remains.
The GUI must distinguish ENABLED/DISABLED from FREE/RESERVED/OCCUPIED.

Incidents/member changes publish the existing dashboard refresh after commit. C can query
`getAlerts()` and member projections on refresh and dispatch Swing updates to the EDT. B's
DeviceSimulation isolates callback exceptions, so demo routers retain failures and explicitly
check them; successful device method return alone does not prove Core accepted the event.

## Start the timer in application composition

Core constructors deliberately do not start background threads. A long-running application must
own and close one monitor for the shared Core, for example:

```java
try (var monitor = new CoreMonitor(core, Duration.ofSeconds(1))) {
    // Keep the application alive here; bind GUI/devices to this same core.
    // Check monitor.failure() and reopen Core from storage after a persistence failure.
}
```

Do not close the try block immediately after scheduling a Swing window. Retain the monitor for
the window/application lifetime and close it on shutdown. The demos explicitly call
`core.checkTimeouts()` after clock advances; no real-time waiting is needed. Both mechanisms use
the injected clock. Timeout detection occurs on a tick, never before the configured deadline.
The daemon stops on an unexpected failure; close prevents subsequent ticks without interrupting
an in-flight database commit.

Expired gate ownership is cleaned up by the monitor or an otherwise-eligible exit request.
CLOSE must succeed before ownership is released; a failed CLOSE retains it for retry. A crossing
by another vehicle never erases the current owner's permission. Failed closure after a recorded
exit is retried only when that gate has no other pending owner. Rebind gate/sensor roles and
report fresh status after restart; old ONLINE observations or open permissions are not restored.

## Persistence and scope

Storage version **4** adds alerts, managed accounts, member-update audit records and monthly
purchase audit records. Account changes, paid coverage and replay evidence commit atomically;
cancellation and bay release commit with their alert. Recovery reconstructs membership history
and compares it with saved accounts, and checks cancellation/fault evidence against bay state.
Storage failures stop further Core writes until recovery. Unknown commit outcomes are resolved
by recovery plus the same request/event key, never by assuming payment failed.

Old formats 1/2/3 remain readable after createSchema adds missing tables. A successful mutation
upgrades metadata to 4 without resetting prices or parking state. Backups include new records;
an old format-3 archive missing the operations field reads as empty operational history. A
format-4 archive requires the field. Restore still requires empty storage and is atomic.

This milestone provides the Core APIs and two demonstrations. C's member/alert screens and
three-module integration remain to be connected. Real bank payments, automatic monthly debit,
refunds, manual security clearance/fines, zone-capacity alerts and physical reconciliation after
an outage are not supplied by these methods. Existing pricing rules and simulated payment/exit
flow remain separate and usable.

## Message for B and C

本轮 A 新增内容已由组长确认：ParkingService 增加兼容旧实现的 getAlerts()；新增独立
MembershipManagementService 及告警、会员、月包 DTO。EntryRequest、SessionView、停车支付和
DeviceEvent 的字段没有改动。C 请读取套餐价格和账户 version 后提交购买/修改请求，并在刷新时
查询告警；会员类别只能由操作员管理。B 请先上报 FAULT，再转发现有 DEVICE_FAULT 事件。
故障车位保留占用但会停用，自检 ONLINE 后由操作员重新启用。长运行程序需要在接线处保留
CoreMonitor，随应用关闭。月包采用购买日起一个 UTC 月，提前续费从原到期时刻顺延。
请在新 PR 复查接口和联调；旧 PR #2 的批准不代表这些新增内容已经联调完成。
