/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Objects;
import javax.swing.*;
import javax.swing.border.EmptyBorder;

/** Native Swing calendar and time selectors. The boundary to Core remains an exact UTC Instant. */
final class UtcDateTimePicker extends JPanel {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM uuuu", Locale.ENGLISH);
    private final JButton dateButton = UiTheme.button("", false);
    private final JComboBox<String> hour = numbers(24), minute = numbers(60), second = numbers(60);
    private final JPopupMenu popup = new JPopupMenu();
    private final JPanel days = new JPanel(new GridLayout(7, 7, 3, 3));
    private final JComboBox<String> month = new JComboBox<>();
    private final JSpinner year = new JSpinner(new SpinnerNumberModel(2026, Year.MIN_VALUE, Year.MAX_VALUE, 1));
    private final JButton previous = UiTheme.button("<", false), next = UiTheme.button(">", false);
    private LocalDate selectedDate;
    private YearMonth visibleMonth;
    private int nanos;
    private boolean updatingCalendar;

    UtcDateTimePicker(String label, Instant initial) {
        super(new UiTheme.WrapLayout(8, 4)); setOpaque(false);
        dateButton.setPreferredSize(new Dimension(155, 34)); dateButton.setIcon(new LineIcon("Calendar"));
        dateButton.getAccessibleContext().setAccessibleName(label + " date");
        dateButton.setToolTipText("Choose a date from the calendar (UTC)");
        add(dateButton);
        JPanel time = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0)); time.setOpaque(false);
        for (var item : new Object[][]{{hour, "hour"}, {minute, "minute"}, {second, "second"}}) {
            var choice = (JComboBox<?>) item[0];
            choice.getAccessibleContext().setAccessibleName(label + " " + item[1] + " (UTC)");
            choice.setToolTipText("Choose " + item[1] + " (UTC, 24-hour clock)");
        }
        time.add(hour); time.add(new JLabel(":")); time.add(minute); time.add(new JLabel(":")); time.add(second);
        JLabel utc = new JLabel("UTC"); utc.setForeground(UiTheme.MUTED); time.add(utc); add(time);

        JPanel calendar = new JPanel(new BorderLayout(0, 8)); calendar.setBackground(Color.WHITE);
        calendar.setBorder(new EmptyBorder(10, 10, 10, 10));
        JPanel navigation = new JPanel(new FlowLayout(FlowLayout.CENTER, 5, 0)); navigation.setOpaque(false);
        for (Month value : Month.values()) month.addItem(value.getDisplayName(TextStyle.FULL, Locale.ENGLISH));
        month.getAccessibleContext().setAccessibleName(label + " calendar month");
        year.setEditor(new JSpinner.NumberEditor(year, "#"));
        ((JSpinner.DefaultEditor) year.getEditor()).getTextField().setEditable(false);
        year.setPreferredSize(new Dimension(85, 32));
        year.getAccessibleContext().setAccessibleName(label + " calendar year");
        previous.getAccessibleContext().setAccessibleName("Previous month"); next.getAccessibleContext().setAccessibleName("Next month");
        navigation.add(previous); navigation.add(month); navigation.add(year); navigation.add(next);
        calendar.add(navigation, BorderLayout.NORTH); days.setOpaque(false); calendar.add(days);
        JLabel help = new JLabel("Choose a day. Times remain in UTC."); help.setForeground(UiTheme.MUTED);
        calendar.add(help, BorderLayout.SOUTH); popup.add(calendar);
        previous.addActionListener(e -> { visibleMonth = visibleMonth.minusMonths(1); renderCalendar(); });
        next.addActionListener(e -> { visibleMonth = visibleMonth.plusMonths(1); renderCalendar(); });
        month.addActionListener(e -> changeMonth()); year.addChangeListener(e -> changeMonth());
        dateButton.addActionListener(e -> {
            visibleMonth = YearMonth.from(selectedDate); renderCalendar();
            popup.show(dateButton, 0, dateButton.getHeight());
        });
        setInstant(initial);
    }

    private static JComboBox<String> numbers(int count) {
        JComboBox<String> values = new JComboBox<>();
        for (int i = 0; i < count; i++) values.addItem(String.format(Locale.ROOT, "%02d", i));
        values.setPreferredSize(new Dimension(58, 34)); return values;
    }

    private Runnable edited = () -> {};
    void onEdit(Runnable listener) {
        edited = listener;
        for (var field : java.util.List.of(hour, minute, second))
            field.addActionListener(event -> edited.run());
    }

    void setInstant(Instant value) {
        var utc = Objects.requireNonNull(value).atOffset(ZoneOffset.UTC);
        selectedDate = utc.toLocalDate(); nanos = utc.getNano();
        hour.setSelectedIndex(utc.getHour()); minute.setSelectedIndex(utc.getMinute()); second.setSelectedIndex(utc.getSecond());
        dateButton.setText(DATE.format(selectedDate));
        visibleMonth = YearMonth.from(selectedDate); renderCalendar();
    }

    Instant getInstant() {
        // Keep sub-second precision when an existing profile is displayed and saved again.
        return selectedDate.atTime(hour.getSelectedIndex(), minute.getSelectedIndex(), second.getSelectedIndex(), nanos)
                .toInstant(ZoneOffset.UTC);
    }

    private void changeMonth() {
        if (updatingCalendar) return;
        visibleMonth = YearMonth.of((Integer) year.getValue(), month.getSelectedIndex() + 1); renderCalendar();
    }

    private void renderCalendar() {
        updatingCalendar = true;
        try { month.setSelectedIndex(visibleMonth.getMonthValue() - 1); year.setValue(visibleMonth.getYear()); }
        finally { updatingCalendar = false; }
        previous.setEnabled(!visibleMonth.equals(YearMonth.of(Year.MIN_VALUE, 1)));
        next.setEnabled(!visibleMonth.equals(YearMonth.of(Year.MAX_VALUE, 12)));
        days.removeAll();
        for (String name : new String[]{"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"}) {
            JLabel heading = new JLabel(name, SwingConstants.CENTER); heading.setForeground(UiTheme.MUTED); days.add(heading);
        }
        int offset = visibleMonth.atDay(1).getDayOfWeek().getValue() - 1;
        for (int cell = 0; cell < 42; cell++) {
            int day = cell - offset + 1;
            if (day < 1 || day > visibleMonth.lengthOfMonth()) { days.add(new JLabel()); continue; }
            LocalDate date = visibleMonth.atDay(day);
            JButton choose = UiTheme.button(Integer.toString(day), date.equals(selectedDate));
            choose.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(date.equals(selectedDate) ? UiTheme.BLUE : UiTheme.BORDER),
                    new EmptyBorder(4, 2, 4, 2)));
            choose.setPreferredSize(new Dimension(40, 32));
            choose.getAccessibleContext().setAccessibleName("Choose " + DATE.format(date));
            choose.addActionListener(e -> {
                selectedDate = date; dateButton.setText(DATE.format(date));
                popup.setVisible(false); dateButton.requestFocusInWindow(); edited.run();
            }); days.add(choose);
        }
        days.revalidate(); days.repaint(); popup.pack();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (dateButton == null) return;
        dateButton.setEnabled(enabled); hour.setEnabled(enabled); minute.setEnabled(enabled); second.setEnabled(enabled);
        if (!enabled) popup.setVisible(false);
    }
}
