<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# Geographic parking configuration

The official project description (Parking Zones, page 2) describes geographical areas near halls. Each area contains the different parking categories in the same proportions. A Zone is not a synonym for an employee, commercial or long-stay category.

`files/config/airport-geographic.json` provides a mixed-use example without changing the configuration format or public contracts. It has 96 bays, 39 groups, six halls and the existing IN/OUT vehicle gates.

The GUI's default large deployment uses `airport-10000.json` with the same geography and 39 groups: A has 4,000 bays, B and C have 3,000 each. The categories keep equal proportions across zones; their exact proportions differ from this small example so all counts are integers and the total is exactly 10,000. See [large-airport configuration and validation](LARGE_AIRPORT_VALIDATION.md).

| Zone | Nearby halls | Floor | Bays | Groups |
| --- | --- | --- | --- | --- |
| A | H1, H2 | 0 (ground) | 32 | 13 |
| B | H3, H4 | 1 | 32 | 13 |
| C | H5, H6 | -1 (basement) | 32 | 13 |

The floor values are illustrative deployment data, not floors mandated by the assignment. Each Zone has one floor in the existing schema. Distances to every Hall and Gate remain explicit in metres; nearby halls are preferences, not exclusive access restrictions.

Each zone has the same mix: 12 general car bays, 3 motorcycle bays, 4 airport-employee bays, 4 airline-staff bays, 4 commercial-vehicle bays and 5 long-stay bays. These counts include accessible bays (2, 1, 1, 1, 1 and 1 respectively). Charging is available in the configured groups. General cars and motorcycles have separate groups; employee/airline and long-stay groups retain their configured permitted vehicle types.

The group represents nearby bays sharing distances. Its ID is arbitrary and does not grant eligibility: `operations.groups` defines permitted use and vehicle kinds, while `accessible` and `chargingAvailable` define the physical capabilities. Every generated bay retains its own occupancy and operating state.

Core first filters out unavailable, disabled, unsuitable or capacity-suspended candidates. It then ranks eligible zones by the distance of their nearest suitable free bay to the destination hall. Early-flight/far-bay preferences and simultaneous-arrival dispersion apply inside the chosen nearby area. If that area has no suitable available bay, another eligible area is considered. Charging, membership, accessibility, long-stay rules and the atomic reservation lock are preserved.

## Compatibility and ownership

- The old 62-bay `airport-operations.json` remains a focused policy-test/demo fixture; it is not the geographical showcase. Its IDs and the original 7-bay personal configuration are unchanged.
- Zone A retains `NEAR-001` and `ACCESS-001`, and the new layout retains H1/H2 and IN/OUT. B's existing `traffic-scenario.json` therefore remains valid without modifications. Its H1/H2 flows chiefly exercise Zone A; use C's manual entry form with H3/H4 or H5/H6 to demonstrate B/C zones. A map change must not invent simulator traffic.
- The existing scenario deliberately includes no-show, wrong-bay, late-exit and device-fault cases. A retained cancelled or awaiting-exit visit is not necessarily a UI failure.
- The checked-in flight times are sample data. The default memory launcher shifts the timetable to launch time and db.sql shifts it on first import. Existing databases retain their published schedule. Use Settings > Flight Timetable or FlightScheduleDemo demo-now to refresh an expired demo timetable.
- New deployments may load this JSON. Existing MySQL deployments recover their saved layout and must not be reset or silently replaced merely because the GUI default changes. No data migration is introduced.

`GeographicAirportTest` checks equal category mixtures, all six hall destinations, early-flight and long-stay locality, dispersion without duplicate allocation, fallback when a nearby area is disabled, and employee/airline/commercial/accessibility rules. It reproduces the previous cross-zone far-bay/dispersion problem and verifies its correction.
