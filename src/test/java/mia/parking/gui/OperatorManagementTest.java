/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;
import static org.junit.jupiter.api.Assertions.*;
import static mia.parking.gui.GuiTestSupport.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import org.junit.jupiter.api.Test;

class OperatorManagementTest {
    EntryParkingService core(TestClock clock) throws Exception {
        return new EntryParkingService(AirportLayout.load(AIRPORT), clock, PricingConfig.load(PRICE),
                Duration.ofMinutes(10),Duration.ofMinutes(15),Optional.empty());
    }
    void idle(Object panel) throws Exception { await(() -> edt(() -> !(boolean)field(panel,"busy"))); }
    @Test void memberFormAndPurchaseCommandsUseCoreVersionsAndAvoidDoublePurchase() throws Exception {
        var clock = new TestClock(); var core = core(clock);
        try(var tasks = new GuiTasks()) {
            var panel = edt(() -> new MemberManagementPanel(core,tasks,clock)); idle(panel);
            edt(() -> {
                ((JTextField)field(panel,"number")).setText("GUI-M");
                ((JTextField)field(panel,"name")).setText("Operator test");
                ((UtcDateTimePicker)field(panel,"from")).setInstant(START.minusSeconds(60));
                ((UtcDateTimePicker)field(panel,"until")).setInstant(START.plus(Duration.ofDays(730)));
                ((JComboBox<?>)field(panel,"category")).setSelectedItem(MemberCategory.PROFESSIONAL_TRANSPORT);
                ((JButton)field(panel,"save")).doClick(); return null;
            });
            await(() -> core.findMember("GUI-M").isPresent()); idle(panel);
            var plan = core.monthlyPlans().getFirst(); var member = core.findMember("GUI-M").orElseThrow();
            var purchase = new SubscriptionPurchaseRequest(UUID.randomUUID(),"GUI-M",plan.id(),member.version(),plan.price(),plan.currency(),PaymentMethod.CARD);
            edt(() -> { panel.submitPurchase(purchase); panel.submitPurchase(purchase); return null; });
            await(() -> core.getSubscriptionPurchases("GUI-M").size()==1); idle(panel);
            var firstEnd = core.findMember("GUI-M").orElseThrow().monthlyEnd();
            edt(() -> { panel.submitPurchase(purchase); return null; }); idle(panel);
            assertEquals(1,core.getSubscriptionPurchases("GUI-M").size());
            assertEquals(firstEnd,core.findMember("GUI-M").orElseThrow().monthlyEnd());
            core.setSubscriptionPaymentSimulator(r -> false);
            var renewal = new SubscriptionPurchaseRequest(UUID.randomUUID(),"GUI-M",plan.id(),core.findMember("GUI-M").orElseThrow().version(),plan.price(),plan.currency(),PaymentMethod.CARD);
            edt(() -> { panel.submitPurchase(renewal); return null; }); idle(panel);
            assertEquals(firstEnd,core.findMember("GUI-M").orElseThrow().monthlyEnd());
            assertTrue(text(panel,"message").contains("FAILED"));
            core.setSubscriptionPaymentSimulator(r -> true);
            var retry = new SubscriptionPurchaseRequest(UUID.randomUUID(),"GUI-M",plan.id(),core.findMember("GUI-M").orElseThrow().version(),plan.price(),plan.currency(),PaymentMethod.CARD);
            edt(() -> { panel.submitPurchase(retry); return null; }); idle(panel);
            assertTrue(core.findMember("GUI-M").orElseThrow().monthlyEnd().isAfter(firstEnd));
            edt(() -> { ((JCheckBox)field(panel,"enabled")).setSelected(false); ((JButton)field(panel,"save")).doClick(); return null; }); idle(panel);
            assertFalse(core.findMember("GUI-M").orElseThrow().enabled());
            assertEquals(3,edt(() -> ((DefaultTableModel)field(panel,"purchases")).getRowCount()));
        }
    }
    @Test void incidentDecisionIsPersistedByCoreAndStaleVersionIsShown() throws Exception {
        var clock = new TestClock(); var core = core(clock);
        core.enter(new EntryRequest(UUID.randomUUID(),new Vehicle("NO-SHOW","FR"),null,new Hall("H1"),null,Duration.ofHours(1),null,false,false,"H1"));
        clock.advance(601); core.checkTimeouts();
        var status = core.getIncidents().stream().filter(i -> i.incident().type()==CoreRecord.IncidentType.NO_SHOW).findFirst().orElseThrow();
        try(var tasks = new GuiTasks()) {
            var panel = edt(() -> new StoredAlertsPanel(core,tasks));
            var request = new IncidentResolutionRequest(UUID.randomUUID(),status.incident().id(),status.version(),CoreRecord.Action.CLEAR,"TEST","Vehicle investigated",null);
            edt(() -> { panel.submitResolution(request); panel.submitResolution(request); return null; });
            await(() -> core.getIncidents().getFirst().cleared());
            await(() -> text(panel,"resultMessage").contains("CLEAR"));
            assertEquals(1,core.getOperationalRecords().stream().filter(CoreRecord.Decision.class::isInstance).count());
            var stale = new IncidentResolutionRequest(UUID.randomUUID(),status.incident().id(),status.version(),CoreRecord.Action.CLEAR,"TEST","stale",null);
            edt(() -> { panel.submitResolution(stale); return null; });
            await(() -> text(panel,"resultMessage").contains("Rejected"));
            assertEquals(1,core.getOperationalRecords().stream().filter(CoreRecord.Decision.class::isInstance).count());
        }
    }

    @Test void patrolFormRecordsAndOpensTheLinkedIncident() throws Exception {
        var clock = new TestClock();
        var core = core(clock);
        var before = core.dashboard().spaces();
        var incident = new AtomicReference<UUID>();
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new PatrolReportsPanel(core, tasks, clock, incident::set));
            edt(() -> {
                ((JTextField) field(panel, "officer")).setText("OPS-1");
                ((JTextField) field(panel, "bay")).setText(before.getFirst().spaceId());
                ((JTextField) field(panel, "note")).setText("Verified clear");
                return null;
            });
            clock.advance(120);
            click(panel, "now");
            click(panel, "submit");
            await(() -> incident.get() != null);
            var report = core.getSecurityReports().getFirst();
            assertEquals(incident.get(), report.incidentId());
            assertEquals(clock.instant(), report.request().observedAt());
            assertEquals(before, core.dashboard().spaces());
            assertFalse(StoredAlertsPanel.canConfirmFine(core.getIncidents().getFirst(), report.request().type()));
            await(() -> enabled(panel, "submit"));
            edt(() -> {
                ((JTextField) field(panel, "note")).setText("Verified clear");
                return null;
            });
            incident.set(null);
            click(panel, "submit");
            await(() -> incident.get() != null);
            assertEquals(report.incidentId(), incident.get());
            assertEquals(1, core.getSecurityReports().size());
        }
    }

    @Test void patrolFormPreservesAnOfficerMessageOnAnExistingSensorCase() throws Exception {
        var clock = new TestClock();
        var core = core(clock);
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("PATROL-GUI", "US"), null,
                core.halls().getFirst(), null, null, null, false, false));
        String bay = core.dashboard().spaces().stream().filter(s -> !s.spaceId().equals(entry.spaceId())).findFirst().orElseThrow().spaceId();
        core.reportDeviceStatus(new DeviceView("bay-reader", DeviceView.DeviceType.SPACE_SENSOR, bay, DeviceView.Status.ONLINE, clock.instant(), null));
        core.onDeviceEvent(new mia.parking.device.DeviceEvent(UUID.randomUUID(), "bay-reader", DeviceEventType.SPACE_ARRIVED,
                clock.instant(), entry.sessionId(), bay, null, null));
        var original = core.getIncidents().stream().filter(i -> i.incident().type() == CoreRecord.IncidentType.WRONG_BAY)
                .findFirst().orElseThrow().incident().id();
        var opened = new AtomicReference<UUID>();
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> { var form = new PatrolReportsPanel(core, tasks, clock, opened::set); form.refreshData(); return form; });
            await(() -> enabled(panel, "submit"));
            edt(() -> {
                ((JComboBox<?>) field(panel, "visit")).setSelectedIndex(1);
                ((JComboBox<?>) field(panel, "type")).setSelectedItem(SecurityReportRequest.Type.WRONG_BAY);
                ((JTextField) field(panel, "officer")).setText("Officer B");
                ((JTextField) field(panel, "bay")).setText(bay);
                ((JTextField) field(panel, "note")).setText("Vehicle observed by patrol");
                return null;
            });
            click(panel, "submit");
            await(() -> opened.get() != null);
            assertEquals(original, opened.get());
            assertEquals("Vehicle observed by patrol", core.getSecurityReports().getFirst().request().note());
        }
    }

    @Test void clearedBayStillShowsInActiveReviewsUntilSecurityDecides() throws Exception {
        var clock = new TestClock();
        var core = core(clock);
        var entry = core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("REVIEW-GUI", "US"), null,
                core.halls().getFirst(), null, null, null, false, false));
        var report = core.reportSecurityObservation(new SecurityReportRequest(UUID.randomUUID(), clock.instant(),
                "Officer B", entry.sessionId(), "ACCESS-001", SecurityReportRequest.Type.ACCESSIBILITY_MISUSE, "Check permit"));
        core.resolveIncident(new IncidentResolutionRequest(UUID.randomUUID(), report.incidentId(), 0,
                CoreRecord.Action.CLEAR, "Control", "Bay is free", null));
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new StoredAlertsPanel(core, tasks));
            edt(() -> { panel.refreshData(); return null; });
            await(() -> edt(() -> {
                var table = (JTable) field(panel, "table");
                return table.getRowCount() == 1 && table.getValueAt(0, 3).equals("REVIEW · CLEARED");
            }));
            edt(() -> {
                panel.submitResolution(new IncidentResolutionRequest(UUID.randomUUID(), report.incidentId(), 1,
                        CoreRecord.Action.WAIVE_FINE, "Control", "Valid permit verified", null));
                return null;
            });
            await(() -> edt(() -> ((JTable) field(panel, "table")).getRowCount() == 0));
            assertTrue(core.getIncidents().getFirst().fineWaived());
        }
    }

    @Test void timetablePublishesTheCompleteDraftAndKeepsItOnVersionConflict() throws Exception {
        var clock = new TestClock();
        var core = core(clock);
        var original = core.getFlightSchedule();
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new FlightTimetablePanel(core, core.halls(), tasks, clock, () -> {}));
            edt(() -> { panel.refreshData(); return null; });
            await(() -> enabled(panel, "add"));
            addDraftFlight(panel, "OPS-101");
            click(panel, "publish");
            await(() -> core.getFlightSchedule().version() == original.version() + 1);
            await(() -> enabled(panel, "add"));
            var first = core.getFlightSchedule();
            assertTrue(first.flights().containsAll(original.flights()));
            assertTrue(first.flights().stream().anyMatch(flight -> flight.flightNumber().equals("OPS-101")));

            addDraftFlight(panel, "OPS-102");
            core.updateFlightSchedule(new FlightScheduleUpdateRequest(UUID.randomUUID(), first.version(),
                    original.flights(), "OTHER", "Concurrent revision"));
            click(panel, "publish");
            await(() -> text(panel, "version").contains("review required"));
            assertFalse(enabled(panel, "publish"));
            assertTrue(enabled(panel, "showPublished"));
            assertEquals(first.flights().size() + 1,
                    edt(() -> ((JTable) field(panel, "table")).getRowCount()));
            assertEquals(original.flights(), core.getFlightSchedule().flights());
        }
    }

    @Test void aClearedWrongBayIncidentRemainsEligibleForFineReview() {
        var incident = new CoreRecord.Incident(UUID.randomUUID(), START, 1, CoreRecord.IncidentType.WRONG_BAY,
                UUID.randomUUID(), UUID.randomUUID(), "BAY-001", "sensor", new Vehicle("CASE", "US"), "Wrong bay");
        assertTrue(StoredAlertsPanel.canConfirmFine(new CoreOperationsView.IncidentStatus(
                incident, 1, true, false, java.math.BigDecimal.ZERO), null));
        assertFalse(StoredAlertsPanel.canConfirmFine(new CoreOperationsView.IncidentStatus(
                incident, 2, true, true, java.math.BigDecimal.TEN), null));
    }

    private static void addDraftFlight(FlightTimetablePanel panel, String code) throws Exception {
        edt(() -> {
            ((JTextField) field(panel, "number")).setText(code);
            ((JTextField) field(panel, "airline")).setText("Demo Air");
            ((JTextField) field(panel, "operator")).setText("OPS-1");
            ((JTextField) field(panel, "reason")).setText("Publish an updated flight");
            ((UtcDateTimePicker) field(panel, "scheduled")).setInstant(START.plusSeconds(3600));
            return null;
        });
        click(panel, "add");
    }
}

