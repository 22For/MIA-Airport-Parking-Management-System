# Multiple gates and price references

The airport JSON owns Gate IDs and each bay group's distance to every gate.
The traffic JSON assigns their entrance/exit roles. No role is guessed from
a Gate ID's spelling. Each ID has exactly one role, matching the existing Core bindings.

The separate `airport-multigate.json` example contains six bays and four gates.
It leaves the standard 10,000-bay airport and local seven-bay demo unchanged.
Run from the project root (or the extracted installation folder):

```text
java -jar project.jar files/config/airport-multigate.json files/config/pricing-operations.json files/config/traffic-multigate.json
```

In IntelliJ, run `mia.parking.gui.ParkingDashboardApp` with those same three file paths.
For this isolated example, omit `MIA_DB_URL` from that terminal/run configuration.
With `MIA_DB_URL` set, the launcher recovers the database's existing airport instead;
passing a different airport file does not replace that stored layout. Alternatively,
use the GUI's deployment import to select these files and **Open in memory**.

## Traffic configuration

```json
{
  "speed": 0,
  "entranceGateId": "WEST",
  "exitGateId": "EAST",
  "entranceGateIds": ["WEST", "NORTH"],
  "exitGateIds": ["EAST", "SOUTH"],
  "gatePassageSeconds": 4,
  "flows": [
    {
      "count": 2,
      "hallId": "H1",
      "vehicleKind": "CAR",
      "entranceGateId": "NORTH",
      "exitGateId": "SOUTH",
      "toBaySeconds": 5,
      "parkingSeconds": 30,
      "toExitSeconds": 5
    }
  ]
}
```

- The two plural lists cover all airport gates without duplicates or overlap.
  Every bay group must also supply a distance to every gate in the airport JSON.
- Singular top-level IDs are the default route. A flow can override either ID.
  Omitted plural lists mean one entrance and one exit, preserving existing files.
- Devices are connected once per runtime. Changing roles or adding/removing a gate
  requires restarting with the new airport/traffic files. While idle, routes and
  defaults can change among the existing connected lanes.
- Waiting vehicles retain their order at each entrance. A busy entrance does not
  block another entrance; `maxConcurrentVehicles` applies across all lanes.
  Exits also queue independently. Stop & drain discards new admissions and lets
  scheduled journeys finish; a refused release remains available for operator review.
- The last authorization check and physical exit observation remain atomic with
  Core's review decisions. A withdrawal at one gate does not release that vehicle
  or block a different gate.
- Pending-admission checkpoints retain gate lists and per-flow routes. Recovered
  reservations use their recorded entrance. For a recovered departing visit, read
  its plate at the selected exit before paying or confirming passage.

## GUI and integration

**New parking session** passes its entrance choice through the existing
`EntryRequest.entranceGateId`. A guided visit can select its exit as well.
**Sessions & Billing** lists all connected exits and uses the selected lane for
plate reading, payment, authorization and passage. **Simulation Center** follows
the selected visit's own route; **Live Traffic** shows each entrance's waiting count.

The public Core services, shared DTOs, database structure and event fields are unchanged.
`TrafficSimulationRuntime` retains its old methods and adds these concrete runtime overloads:

| Method | Use |
|---|---|
| `entranceGateIds()`, `exitGateIds()` | Connected role-specific lane IDs, available before device startup |
| `entranceGateId()`, `exitGateId()` | Current defaults |
| `guide(request, options, exitGateId)` | Guided arrival using the request's entrance and selected exit |
| `exitGateId(sessionId)` | The visit's current route, or the default before selection/recovery scan |
| `scanExit(gateId, plate, country)` | Read the actual approach plate at that exit |
| `passExit(sessionId, expectedStatus, gateId)` | Recheck a departing visit and confirm it through that lane's sensor |
| `entranceOpen(sessionId)`, `exitOpen(sessionId)` | Animate that visit's own gates |
| `admissionQueues()` | Immutable, worker-published per-entrance queue snapshots |

The old `admissionQueue()` keeps its aggregate waiting count for existing callers.
Use `admissionQueues()` for a per-gate display.

## Prices

The option selector and Pricing Plans page show **reference price at the planned
duration, before discounts and extra charges**. This is not a payment or a promise
that every stay costs that amount. Core's existing configuration determines the bill:

- V1: configured fixed package plus applicable overtime.
- V2: elapsed week/day/hour calculation, applicable member/vehicle rules and extras.
  For `pricing-operations.json`, H4's reference is EUR 12.00, while a 30-minute
  visitor stay costs EUR 4.00.

Sessions & Billing remains authoritative for the calculated charge and unpaid balance.
The GUI does not infer billing mode from a scheme name or duplicate fee calculations.
