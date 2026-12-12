<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# 10,000-space airport: configuration and A/C validation

The official project context describes approximately 10,000 parking spaces. `files/config/airport-10000.json` creates exactly 10,000 independent bays using the existing schema. This is a capacity configuration; it does not mean 10,000 simultaneous vehicle journeys.

Member A owns the airport configuration, allocation, billing, state and persistence. Member C owns the GUI's counts, filtering, paging and responsiveness. Member B owns device/traffic simulation. This change does not modify B's implementation or traffic scenario.

| Geographic zone | Nearby halls | Floor | Groups | Bays |
| --- | --- | --- | --- | --- |
| A | H1/H2 | 0 | 13 | 4,000 |
| B | H3/H4 | 1 | 13 | 3,000 |
| C | H5/H6 | -1 | 13 | 3,000 |
| Total | Six halls | Configured per zone | 39 | 10,000 |

Every zone uses the same category proportions, even though their total capacities differ:

| Category (including accessible variants) | Share in each zone | Total bays |
| --- | --- | --- |
| General cars | 36% | 3,600 |
| Motorcycles | 8% | 800 |
| Airport employees | 12% | 1,200 |
| Airline staff | 12% | 1,200 |
| Commercial vehicles | 12% | 1,200 |
| Long stay | 20% | 2,000 |

Accessible bays are included in these counts, not added again. Group IDs, distances, gates IN/OUT, halls, policies and sample flight times follow the smaller geographic example. The sample flight schedule is fixed, not automatically updated each day. Floors and names remain configurable examples. See [geographic layout semantics](GEOGRAPHIC_LAYOUT.md).

## Tests and what they establish

- `LargeAirportTest`: exactly 10,000 unique bay IDs and equal category proportions; 1,000 entry requests submitted through 16 workers, producing 1,000 unique reservations across all three zones; 120 occupancy-history points and zone totals; sample arrival/departure, payment and independent disabled-bay state.
- `MySqlRecoveryTest.tenThousandBaysAndMixedVisitStatesSurviveMySqlRecovery`: creates 10,000 actual rows under a disposable table prefix in a real MySQL test database, records mixed reserved/parked/released visits and a payment, recovers a new Core, and compares every bay and visit by identity plus zone totals and payments. Recovery order is not assumed to match insertion order.
- `LargeAirportGuiTest`: uses real Core and Swing, without starting Devices. It pages through every bay exactly once, verifies at most 8/50 tile buttons, checks a later-page bay's Disable/Enable actions and full-airport availability, then applies 200 live admissions while probing the EDT and checking selection, totals and zone statistics.
- `UiRedesignTest`: opens all 14 pages at 1440×940, 1100×760 and 980×640 using the default 10,000-bay layout. Existing small-fixture workflow tests remain in place.

The scale tests print `SCALE Core`, `SCALE MySQL` and `SCALE GUI` timing lines. They are observations from one development machine, not guaranteed production performance. The GUI responsiveness test rejects a two-second EDT stall during its bounded workload. This does not certify 10,000 active vehicles or 20,000 live bay devices; those device/traffic workloads require a separate integration run with B.

```text
mvn -Dtest=LargeAirportTest,LargeAirportGuiTest,DashboardApplicationTest,MySqlRecoveryTest#tenThousandBaysAndMixedVisitStatesSurviveMySqlRecovery test
```

Use a graphical desktop for Swing. MySQL tests require `MIA_TEST_DB_URL`, `MIA_TEST_DB_USER` and `MIA_TEST_DB_PASSWORD` for a separate test database. The test cleans only its generated table prefix; it never resets an existing application deployment.

## Viewing the large airport

On `ui-redesign`, run `mia.parking.gui.ParkingDashboardApp` without arguments from the repository root. The default uses `airport-10000.json`, `pricing-operations.json` and the existing `traffic-scenario.json`. The top-level total is 10,000; Dashboard pages at most 8 bays and Parking Spaces at most 50 within the selected zone/group. A page is only a view into the complete airport.

The old `airport-geographic.json` remains the 96-bay teaching example. To run it, pass that file as the first GUI argument. The 62-bay policy fixture, the 1,000-bay regression layout and the original personal seven-bay configuration are also preserved.

An existing MySQL deployment still restores its stored layout. Changing the default JSON does not resize or overwrite that database. For a new, separate 10,000-bay database, initialize it once using `RecoveryDemo init files/config/airport-10000.json files/config/pricing-operations.json`, then launch the GUI with that database's environment variables. Never run initialization over an existing deployment.

B's unchanged traffic file references compatible IN/OUT, H1/H2, NEAR-001 and ACCESS-001. Its flows mainly exercise Zone A. Manual entry for H3/H4 or H5/H6 can exercise B/C zones; displaying all zones does not invent missing traffic scenarios.
