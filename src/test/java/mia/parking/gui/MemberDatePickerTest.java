/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static org.junit.jupiter.api.Assertions.*;
import static mia.parking.gui.GuiTestSupport.*;
import java.awt.Component;
import java.time.*;
import java.util.*;
import javax.swing.*;
import mia.parking.core.EntryParkingService;
import mia.parking.domain.*;
import mia.parking.dto.MemberUpdateRequest;
import org.junit.jupiter.api.Test;

class MemberDatePickerTest {
    UtcDateTimePicker picker(Object panel, String name) throws Exception { return (UtcDateTimePicker) field(panel, name); }
    void idle(Object panel) throws Exception { await(() -> edt(() -> !(boolean) field(panel, "busy"))); }
    JButton day(UtcDateTimePicker picker, String number) throws Exception {
        for (Component c : ((JPanel) field(picker, "days")).getComponents())
            if (c instanceof JButton b && b.getText().equals(number)) return b;
        return null;
    }

    @Test void quarterlySubscriberTermIsSavedAsACalendarInterval() throws Exception {
        var clock = new TestClock();
        var core = new OperatorManagementTest().core(clock);
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new MemberManagementPanel(core, tasks, clock));
            idle(panel);
            edt(() -> {
                ((JTextField) field(panel, "number")).setText("TERM");
                ((JComboBox<?>) field(panel, "term")).setSelectedIndex(2);
                return null;
            });
            click(panel, "save");
            await(() -> core.findMember("TERM").isPresent());
            assertEquals(START.atOffset(ZoneOffset.UTC).plusMonths(3).toInstant(),
                    core.findMember("TERM").orElseThrow().validUntil());
        }
    }

    @Test void calendarSelectsRealLeapDaysWithoutChangingTheTimeOrPrecision() throws Exception {
        edt(() -> {
            var picker = new UtcDateTimePicker("Expiry", Instant.parse("2028-01-31T18:30:45.123456789Z"));
            ((JComboBox<?>) field(picker, "month")).setSelectedIndex(1);
            assertNotNull(day(picker, "29")); assertNull(day(picker, "30"));
            day(picker, "29").doClick();
            assertEquals(Instant.parse("2028-02-29T18:30:45.123456789Z"), picker.getInstant());
            ((JSpinner) field(picker, "year")).setValue(2029);
            assertNull(day(picker, "29"));
            day(picker, "28").doClick();
            assertEquals(Instant.parse("2029-02-28T18:30:45.123456789Z"), picker.getInstant());
            return null;
        });
    }

    @Test void utcSelectorsIgnoreTheComputersTimezoneAndDisableWithTheirForm() throws Exception {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
            edt(() -> {
                var value = Instant.parse("2026-11-01T05:30:12.987654321Z");
                var picker = new UtcDateTimePicker("Starts", value); assertEquals(value, picker.getInstant());
                var hour = (JComboBox<?>) field(picker, "hour");
                assertEquals("05", hour.getSelectedItem()); hour.setSelectedIndex(6);
                assertEquals(value.plusSeconds(3600), picker.getInstant());
                picker.setEnabled(false);
                assertFalse(hour.isEnabled()); assertFalse(((JButton) field(picker, "dateButton")).isEnabled());
                picker.setEnabled(true); assertTrue(hour.isEnabled());
                return null;
            });
        } finally { TimeZone.setDefault(previous); }
    }

    @Test void newMemberCanBeSavedWithoutTypingDatesAndResetUsesTheSharedClock() throws Exception {
        var clock = new TestClock(); EntryParkingService core = new OperatorManagementTest().core(clock);
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new MemberManagementPanel(core, tasks, clock)); idle(panel);
            click(panel, "create");
            edt(() -> {
                ((JTextField) field(panel, "number")).setText("PICKER-DEFAULT");
                ((JTextField) field(panel, "name")).setText("Calendar demo"); return null;
            });
            click(panel, "save"); await(() -> core.findMember("PICKER-DEFAULT").isPresent()); idle(panel);
            var saved = core.findMember("PICKER-DEFAULT").orElseThrow();
            assertEquals(START, saved.validFrom());
            assertEquals(START.atOffset(ZoneOffset.UTC).plusYears(1).toInstant(), saved.validUntil());
            click(panel, "back");
            assertTrue(enabled(panel, "edit"));
            click(panel, "edit");
            assertEquals("PICKER-DEFAULT", edt(() -> ((JTextField)field(panel, "number")).getText()));
            click(panel, "back");
            clock.advance(86400); click(panel, "create");
            assertEquals(clock.instant(), edt(() -> picker(panel, "from").getInstant()));
            assertEquals(clock.instant().atOffset(ZoneOffset.UTC).plusYears(1).toInstant(), edt(() -> picker(panel, "until").getInstant()));
            assertFalse(enabled(panel, "buy")); assertTrue(text(panel, "message").contains("New member"));
        }
    }

    @Test void invalidMemberOrReversedDatesGiveAnActionableMessageWithoutCallingCore() throws Exception {
        var clock = new TestClock(); var core = new OperatorManagementTest().core(clock);
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new MemberManagementPanel(core, tasks, clock)); idle(panel);
            click(panel, "save"); assertEquals("Enter a member number before saving.", text(panel, "message"));
            edt(() -> {
                ((JTextField) field(panel, "number")).setText("INVALID-DATES");
                picker(panel, "until").setInstant(START.minusSeconds(1)); return null;
            });
            click(panel, "save"); assertEquals("Valid until must be later than Valid from.", text(panel, "message"));
            assertTrue(core.getMembers().isEmpty());
        }
    }

    @Test void editingAnExistingNameDoesNotRoundOrReplaceStoredEligibilityDates() throws Exception {
        var clock = new TestClock(); var core = new OperatorManagementTest().core(clock);
        var begin = START.minusSeconds(3600).plusNanos(123456789);
        var end = START.plus(Duration.ofDays(365)).plusNanos(987654321);
        core.updateMember(new MemberUpdateRequest(UUID.randomUUID(), "EXISTING",
                new RegisteredUser(UUID.randomUUID(), "Before", "EXISTING"), MemberCategory.SUBSCRIBER, begin, end, true, 0));
        try (var tasks = new GuiTasks()) {
            var panel = edt(() -> new MemberManagementPanel(core, tasks, clock)); idle(panel);
            edt(() -> { ((JTable) field(panel, "table")).setRowSelectionInterval(0, 0); return null; }); idle(panel);
            assertEquals(begin, edt(() -> picker(panel, "from").getInstant()));
            assertEquals(end, edt(() -> picker(panel, "until").getInstant()));
            edt(() -> { ((JTextField) field(panel, "name")).setText("After"); return null; }); click(panel, "save");
            await(() -> core.findMember("EXISTING").orElseThrow().version() == 2); idle(panel);
            var saved = core.findMember("EXISTING").orElseThrow();
            assertEquals("After", saved.user().displayName()); assertEquals(begin, saved.validFrom()); assertEquals(end, saved.validUntil());
        }
    }
}
