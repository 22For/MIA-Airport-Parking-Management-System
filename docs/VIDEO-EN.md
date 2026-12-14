# MIA recording guide · 16 minutes 30 seconds

B → A → C. Each speaker has six 55-second shots, or 5 minutes 30 seconds. Rehearse at about 100 words per minute. Introduce the team, demonstrate the application, upload to Youku and include the URL in project-report.pdf.

Use a fresh memory airport for each comparison. Film One journey continuously from 00:55 to about 03:00. Capture Compare results before another run. Compare Parking for price and Due for the unpaid balance.

Use New airport → warning and then a separate suspension airport. Each loads its own plan. Start each at 10× and allow about 26–28 seconds. Label cuts and distinct instances. The 302-vehicle load is a separate stress test. Page 4 requires the two zone thresholds. Staff commercial refusals reflect our current policy and configuration. For recovery use a backed-up, isolated MySQL deployment and stop only its test JVM.

## 00:00–00:55  B · Zhuoyan Zhu  ·  The team and one visit  (89 words)

**On screen**  Introduce all three members. Start the default in-memory airport. Apply One journey and select 1×. Press Start simulation at the cut.

Welcome to our airport parking project. I’m Zhuoyan Zhu. I’ll follow one driver through our Java Swing application. Yanli Zhang will compare parking decisions and charges, and Meizhu Pan will show how the control room responds to changing conditions. We start with ten thousand free spaces. We already have flights, accounts and historical visits, but no vehicle is parked right now. This plan contains one visitor. We’ll run it at normal speed so you can see what the cameras, sensors and barriers do, and when each decision is made.

## 00:55–01:50  B · Zhuoyan Zhu  ·  Arrival and parking  (90 words)

**On screen**  Stay on the same vehicle. Show four seconds of gate passage and the assigned bay at about 24 seconds.

Watch the entrance barrier. The camera supplies the plate and the simulated dimensions. The driver gives a destination. There’s no membership badge here, so this visit uses the visitor rate. The system checks the available spaces and gives this driver a specific bay. While the vehicle is moving, that bay is reserved. Another driver cannot take the same assignment. Now the vehicle has reached its bay. The sensor detects it and the camera confirms the plate. The status changes to parked. This is the moment that starts the parking charge.

## 01:50–02:45  B · Zhuoyan Zhu  ·  Leaving the bay  (93 words)

**On screen**  Between seconds 55 and 110 show the bay briefly. Return before second 99 for departure.

Here is the same bay on the parking map. The individual space and the overall count come from the same operating state. Our visitor stays for seventy-five seconds. That short stay lets us watch the whole process in real time. The rate still comes from the airport’s pricing rules. Now watch the vehicle move away. The departure event releases the bay for another driver and stops the parking clock. We still have an open visit because the vehicle has not passed the exit. Travel time outside the bay is excluded from the fee.

## 02:45–03:40  B · Zhuoyan Zhu  ·  Physical exit  (91 words)

**On screen**  Keep the exit visible for 15 seconds. After closure select the row in Charges, then show Outcomes.

Here comes the vehicle. At the exit the camera reads the plate again. The service checks the balance and accepts a digital payment. The barrier opens, the vehicle passes, and the exit sensor confirms the crossing. Only now does the visit close. Let’s check the evidence. The parking charge is four euros and the outstanding balance is zero. We can also check the time spent in the space. If we need to inspect a particular moment, the recorded journey is still available. Replaying it cannot charge the driver a second time.

## 03:40–04:35  B · Zhuoyan Zhu  ·  A wrong bay and a patrol observation  (96 words)

**On screen**  After filming the previous replay, start Wrong bay & patrol · 1 at 10×. Pause near the wrong bay. Show SIM-PATROL-01 under Reports.

Now I’ll introduce a violation. This driver has an assigned space but stops in a different bay. Watch the observed bay number and compare it with the assigned one. The sensor and camera identify a mismatch. In this plan we also simulate a patrol officer observing the vehicle. Here is the resulting report. It identifies the simulated officer, the observed space, the vehicle and the time. The system links this field observation to the same incident. The control team can review the two sources of evidence together without creating a second penalty for the same observation.

## 04:35–05:30  B · Zhuoyan Zhu  ·  Review and blocked exit  (93 words)

**On screen**  Open the linked incident without deciding it, show Patrol inbox, then resume. Once idle, open Auto closed and show the blocked exit.

This is the linked incident. The patrol inbox shows dispatches going to officers, while the reports tab shows observations coming back. An officer can also submit a report manually. I’ll leave this incident unresolved and resume the run. The driver moves to the correct space, but that does not erase the earlier event. At the exit, the pending review prevents automatic release. The result tells us why the visit remains open. We have deliberately kept this case for an operator to investigate. Yanli will now compare how decisions and fees change across visits.

## 05:30–06:25  A · Yanli Zhang  ·  Comparing batches  (87 words)

**On screen**  Open an empty airport, run Routing & refusals at 60×, acknowledge the deliberate invalid badge and show Outcomes.

I’m Yanli Zhang. We just followed one vehicle. Now we’ll compare groups, changing one decision at a time. This first group has six requests. One driver gives a hall, two provide flight numbers and another gives an airline. The airport can use these details to find a destination. An unknown flight and an invalid badge give us two refusals. Here they are, alongside the four accepted visits. They have no parking bills because those drivers never entered. We can trace each decision back to a particular request.

## 06:25–07:20  A · Yanli Zhang  ·  Starting conditions and layout  (93 words)

**On screen**  Open Airport Information, choose airport-10000.json, show all three inputs and cancel. Cut to a separately opened smaller layout.

We have ten thousand spaces across three zones. We started with no parked vehicles so you can see the first change clearly. We still have accounts, flights and completed visits. Starting traffic only adds new events. Here is our airport configuration. It defines the zones, the groups of bays and their distances to different halls. I can choose another airport file and pair it with compatible prices and traffic. This opens a separate system in memory. Here is a smaller layout loaded that way. The original airport keeps its own vehicles and records.

## 07:20–08:15  A · Yanli Zhang  ·  Flights and allocation  (93 words)

**On screen**  Return to the main window. Import flights-example.json into the draft, compare View published, reload the published version, then point to destination inputs.

Now let’s look at the flight timetable. I’m importing six flights together. The table is a draft, so the published schedule still serves arriving drivers. We check for duplicate flight numbers and unknown halls before replacing the draft. Publishing requires an operator and a reason. I’ll keep our current schedule. At the entrance, a driver can give a flight number, a hall or an airline. The system resolves a destination and considers distance, the requested stay and the kind of space needed. The driver receives an assignment rather than choosing any free bay.

## 08:15–09:10  A · Yanli Zhang  ·  Member credentials and rules  (97 words)

**On screen**  Select a transport account, show Purchase history and Pricing Plans. Apply Member pricing · 5, set 60× and start traffic.

A licence plate tells us which vehicle we’re looking at. It doesn’t tell us whether its driver is an employee. A badge or barcode supplies a membership number, and the system checks the account when the driver enters. Here we can see a transport operator and the purchase that gives them monthly coverage. The pricing page shows the rules for this installation. Let’s compare five drivers on the same short stay. We’ll run the five arrivals together at sixty times normal speed, then inspect the bills. This keeps the parking duration comparable across all five user categories.

## 09:10–10:05  A · Yanli Zhang  ·  Five accounts  (91 words)

**On screen**  Compare Parking, Discount, Monthly and Due in the five-row Charges table.

All five visits start with the same base fee of four euros. Our visitor pays the full amount. The subscriber receives a twenty percent discount, leaving three euros and twenty cents. Each of the two employees receives a half-price stay here. The transport operator has a valid monthly plan covering the whole fee. Notice that several balances read zero. That alone cannot tell us what happened. The parking total shows the price, the reduction columns explain why it changed, and the remaining balance tells us what still needs to be collected.

## 10:05–11:00  A · Yanli Zhang  ·  Time boundaries  (89 words)

**On screen**  Use Compare stays for rows 3–8 and 12. Cut to the recorded Deadlines outcomes.

We use an isolated event clock to test longer stays without advancing the live airport. One second past an hour, this one-hour booking costs seven euros plus four for overtime. At twenty-four hours the airport employee loses the discount. The airline employee keeps it. Transport coverage lasts through twenty-four hours, but not one second beyond. Sixteen days cost two weekly rates and a two-day rate. Finally, compare these missed deadlines. Late arrival cancels an assignment, while late exit blocks automatic release. Meizhu will show how operators spot these differences.

## 11:00–11:55  C · Meizhu Pan  ·  Control room and live counts  (95 words)

**On screen**  Show C, then a fresh normal installation. Start Daily operations · 24 at 60×. Switch the Dashboard between All occupied and All pending.

I’m Meizhu Pan. I’ll show what the operator can see when several things happen together. This is a separate run starting with one hundred and twenty vehicles already parked. Our daily traffic plan introduces twenty-four new arrivals. Some existing vehicles also leave. That is why the number on the dashboard is different from the number of arrivals. I can switch between occupied and pending spaces without losing the zone overview. This small grid shows only one page. The totals above it cover the entire facility. Let’s find a specific vehicle and check its physical space.

## 11:55–12:50  C · Meizhu Pan  ·  Bay lookup and device faults  (95 words)

**On screen**  Insert a close-up of Show bay and Parking Spaces. In All records locate NEAR-099. Cut to the completed 21/24 result.

From the vehicle view, Show bay takes me to the relevant space. Here I can check its location and its current status. We also simulate equipment failures. In this run, the sensor and camera for the same bay fail at different times. The bay is taken out of service. After both devices pass their checks, it can be enabled again. Here are the recorded alerts and the final traffic result. Twenty-one visits closed automatically. Three need attention for different reasons. One arrival expired, one vehicle used the wrong space, and another missed its exit deadline.

## 12:50–13:45  C · Meizhu Pan  ·  From fifteen to sixty  (94 words)

**On screen**  Show both refusals under Eligibility. Cut to 52 Charges and 60 Outcomes under Space needs.

Five user categories and three vehicle types give us fifteen combinations. Thirteen complete. Under our staff allocation policy, two staff requests involve commercial vehicles with no compatible staff space. We then repeat each pair with four requirements. The driver may need a standard bay, a charger, accessible parking, or both features together. That gives sixty requests. Here are the fifty-two admitted visits and the eight refusals. The results show why a change in identity can affect the space as well as the price. We can inspect the actual assigned bay for each accepted request.

## 13:45–14:40  C · Meizhu Pan  ·  Zone thresholds and diversion  (94 words)

**On screen**  Record two separate airports at 10×. From 13:45 to 14:07 show New airport → warning, then WARNING and NORMAL in Compare results → Zone changes. From 14:07 to 14:40 label the new suspension airport. Show 2,699 → 2,700 → 2,699, highlight SUSPENDED, then select FLOW-2-1 in Outcomes and show the C bay. Keep timestamps visible.

The threshold applies to each zone. Here we have two thousand four hundred and eighty-three vehicles across the airport, but only two thousand three hundred and ninety-nine in B. One more vehicle parks there. That brings B to eighty percent and triggers a warning. When it leaves, the warning clears. Now we switch to a separate airport just below ninety percent. The first car takes B to twenty-seven hundred occupied spaces. New assignments to B stop. The second car gets a space in C. When the first car leaves, B returns to warning status.

## 14:40–15:35  C · Meizhu Pan  ·  Reading the evidence  (95 words)

**On screen**  Return to the normal run. Compare Last 24 h with Last 15 min and Zone B. Highlight both averages and the daily and monthly hall tabs.

The statistics page puts those changes into context. The solid blue line measures spaces physically occupied. The dashed orange line measures assignments where the vehicle has not yet parked. Both use the total capacity of the selected area. I can change the time window or focus on a single zone. Below the chart we measure two journeys separately, from the entrance to the bay and from the bay to the exit. Each average needs both observations. These other tabs count traffic by hall, by day and by month. They help us see when demand shifts.

## 15:35–16:30  C · Meizhu Pan  ·  Recovery and closing  (97 words)

**On screen**  Insert a separate MySQL recording. Show a parked plate and bay, interrupt only that test JVM, reopen the same database without --load, and match the record. End on team credits.

Finally, here is a separate installation connected to MySQL. Remember this plate and its assigned space. We interrupted the running application while the vehicle was parked. Now we’re reopening the same database. The vehicle is still parked in the same space, and its earlier entry is still recorded. Devices reconnect when simulation starts. The system also writes periodic backups. What you just saw verifies restart recovery. Restoring a lost database is a separate procedure. Together, these views let us follow a visit from the entrance through payment, review exceptions, and recover our records. Thank you for watching.
