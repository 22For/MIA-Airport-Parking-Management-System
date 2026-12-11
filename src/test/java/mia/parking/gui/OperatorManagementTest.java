/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;
import static org.junit.jupiter.api.Assertions.*;
import static mia.parking.gui.GuiTestSupport.*;
import java.time.*;
import java.util.*;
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
}

