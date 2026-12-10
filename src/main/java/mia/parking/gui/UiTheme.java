/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import java.time.Duration;
import java.util.*;
import javax.swing.*;
import javax.swing.border.*;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.table.DefaultTableCellRenderer;

/** Shared Swing presentation primitives; no business state or third-party look-and-feel. */
final class UiTheme {
    static final Color NAVY = new Color(0x1D3557), BLUE = new Color(0x3B76C0), CANVAS = new Color(0xF3F6FA);
    static final Color INK = new Color(0x1E293B), MUTED = new Color(0x64748B), BORDER = new Color(0xE2E8F0);
    static final Color GREEN = new Color(0x14A38B), ORANGE = new Color(0xE6A23C), RED = new Color(0xDC2626);
    static final Color FREE = new Color(0xE7F5EF), PENDING = new Color(0xFFF1D6), OCCUPIED = new Color(0xDDEBFA);
    static final Color DISABLED = new Color(0xE2E8F0), UNAUTHORIZED = new Color(0xFEE2E2);
    private UiTheme() {}

    static void install() {
        Font font = new Font("Segoe UI", Font.PLAIN, 13);
        for (String key : new String[]{"defaultFont", "Label.font", "Button.font", "TextField.font", "TextArea.font",
                "ComboBox.font", "CheckBox.font", "Table.font", "TableHeader.font", "List.font", "TabbedPane.font", "Spinner.font"}) UIManager.put(key, font);
        UIManager.put("Panel.background", Color.WHITE);
        UIManager.put("Label.foreground", INK);
        UIManager.put("TabbedPane.selected", Color.WHITE);
        UIManager.put("Table.selectionBackground", new Color(0xE5EFFA));
        UIManager.put("Table.selectionForeground", INK);
        UIManager.put("TextField.background", Color.WHITE);
        UIManager.put("TextField.foreground", INK);
        UIManager.put("ComboBox.background", Color.WHITE);
        UIManager.put("ComboBox.foreground", INK);
        UIManager.put("ScrollBar.width", 10);
    }
    static String duration(Duration duration) {
        long seconds = duration.getSeconds();
        java.util.List<String> parts = new ArrayList<>();
        if (seconds / 86400 > 0) parts.add(seconds / 86400 + " d");
        if (seconds % 86400 / 3600 > 0) parts.add(seconds % 86400 / 3600 + " h");
        if (seconds % 3600 / 60 > 0) parts.add(seconds % 3600 / 60 + " min");
        if (seconds % 60 > 0 || duration.getNano() > 0)
            parts.add(java.math.BigDecimal.valueOf(seconds % 60).add(java.math.BigDecimal.valueOf(duration.getNano(), 9)).stripTrailingZeros().toPlainString() + " s");
        return parts.isEmpty() ? "0 min" : String.join(" ", parts);
    }
    static String human(Object value) {
        if (value == null) return "—";
        String s = value.toString();
        if (!s.matches("[A-Z_ ]+")) return s;
        s = s.replace('_', ' ').toLowerCase(Locale.ROOT);
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
    static String html(String text) { return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }
    static JButton button(String text, boolean primary) {
        JButton b = new JButton(text); button(b, primary); return b;
    }
    static void button(JButton b, boolean primary) {
        b.setUI(new BasicButtonUI());
        b.putClientProperty("mia.primary", primary);
        b.setOpaque(true); b.setContentAreaFilled(true); b.setFocusPainted(true);
        b.setBackground(primary ? BLUE : Color.WHITE); b.setForeground(primary ? Color.WHITE : NAVY);
        b.setFont(new Font("Segoe UI", primary ? Font.BOLD : Font.PLAIN, 12));
        b.setBorder(new CompoundBorder(new LineBorder(primary ? BLUE : BORDER, 1, true), new EmptyBorder(8, 12, 8, 12)));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }
    static JPanel card(String title, String subtitle) {
        JPanel card = new JPanel(new BorderLayout(0, 10)); card.setBackground(Color.WHITE);
        card.setBorder(new CompoundBorder(new RoundBorder(), new EmptyBorder(14, 16, 14, 16)));
        JPanel heading = new JPanel(); heading.setOpaque(false); heading.setLayout(new BoxLayout(heading, BoxLayout.Y_AXIS));
        JLabel name = new JLabel(title); name.setFont(new Font("Segoe UI", Font.BOLD, 15)); name.setForeground(INK);
        heading.add(name);
        if (subtitle != null && !subtitle.isBlank()) {
            JLabel note = new JLabel(subtitle); note.setForeground(MUTED); note.setFont(new Font("Segoe UI", Font.PLAIN, 11));
            note.setMaximumSize(new Dimension(Integer.MAX_VALUE, note.getPreferredSize().height));
            heading.add(Box.createVerticalStrut(3)); heading.add(note);
        }
        card.add(heading, BorderLayout.NORTH); return card;
    }
    static void table(JTable table) {
        table.setRowHeight(34); table.setFillsViewportHeight(true); table.setShowVerticalLines(false);
        table.setGridColor(BORDER); table.setIntercellSpacing(new Dimension(0, 1));
        table.setForeground(INK); table.setBackground(Color.WHITE);
        table.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        table.setSelectionBackground(new Color(0xE5EFFA)); table.setSelectionForeground(INK);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setPreferredSize(new Dimension(0, 36));
        table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                super.getTableCellRendererComponent(t, v, s, f, r, c);
                setBackground(CANVAS); setForeground(MUTED); setFont(new Font("Segoe UI", Font.BOLD, 11));
                setBorder(new EmptyBorder(6, 9, 6, 9)); return this;
            }
        });
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                super.getTableCellRendererComponent(t, v instanceof Enum<?> ? human(v) : v, s, f, r, c);
                setBorder(new EmptyBorder(4, 9, 4, 9)); setToolTipText(Objects.toString(v, ""));
                setForeground(s ? t.getSelectionForeground() : INK);
                if (!s) setBackground(r % 2 == 0 ? Color.WHITE : new Color(0xFAFCFE));
                String column = t.getColumnName(c).toLowerCase(Locale.ROOT);
                if (column.equals("status") || column.equals("state")) {
                    String state = Objects.toString(v, "").toUpperCase(Locale.ROOT); setText(human(v));
                    if (!s) {
                        if (state.contains("FAULT") || state.contains("FAIL") || state.contains("ERROR")) { setBackground(UNAUTHORIZED); setForeground(RED); }
                        else if (state.contains("OFFLINE") || state.contains("DISABLED") || state.contains("CANCEL")) { setBackground(DISABLED); setForeground(MUTED); }
                        else if (state.contains("ASSIGNED") || state.contains("PENDING") || state.contains("UNPAID") || state.startsWith("OPEN") || state.startsWith("ACTIVE")) { setBackground(PENDING); setForeground(new Color(0x875B12)); }
                        else if (state.contains("AWAITING") || state.contains("PARKED")) { setBackground(OCCUPIED); setForeground(NAVY); }
                        else { setBackground(FREE); setForeground(new Color(0x157C64)); }
                    }
                }
                return this;
            }
        });
    }
    static void apply(Component c) {
        if (c instanceof JTable t) table(t);
        else if (c instanceof JButton b && b.getClientProperty("mia.custom") == null)
            button(b, Boolean.TRUE.equals(b.getClientProperty("mia.primary")));
        else if (c instanceof JTextField t) {
            t.setFont(new Font("Segoe UI", Font.PLAIN, 13)); t.setForeground(INK); t.setBackground(Color.WHITE);
            t.setBorder(new CompoundBorder(new LineBorder(BORDER, 1, true), new EmptyBorder(7, 9, 7, 9)));
        } else if (c instanceof JComboBox<?> combo) {
            combo.setFont(new Font("Segoe UI", Font.PLAIN, 12)); combo.setBackground(Color.WHITE); combo.setForeground(INK);
            combo.setMinimumSize(new Dimension(90, 32));
        } else if (c instanceof JScrollPane scroll) {
            scroll.getViewport().setBackground(Color.WHITE); scroll.getVerticalScrollBar().setUnitIncrement(20);
            if (scroll.getViewport().getView() instanceof JTable table && table.getClientProperty("mia.widthTracking") == null) {
                table.putClientProperty("mia.widthTracking", true);
                int minimum = java.util.Collections.list(table.getColumnModel().getColumns()).stream().mapToInt(javax.swing.table.TableColumn::getPreferredWidth).sum();
                Runnable resize = () -> table.setAutoResizeMode(scroll.getViewport().getWidth() >= minimum ? JTable.AUTO_RESIZE_ALL_COLUMNS : JTable.AUTO_RESIZE_OFF);
                scroll.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
                    @Override public void componentResized(java.awt.event.ComponentEvent event) { resize.run(); }
                }); resize.run();
            }
        }
        // UI delegates own their arrow/header controls; do not restyle those as ordinary action buttons.
        if (c instanceof Container container && !(c instanceof JComboBox<?>) && !(c instanceof JScrollBar)
                && !(c instanceof JTable) && !(c instanceof JSpinner)) for (Component child : container.getComponents()) apply(child);
    }
    static final class RoundBorder extends AbstractBorder {
        @Override public Insets getBorderInsets(Component c) { return new Insets(1, 1, 1, 1); }
        @Override public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
            Graphics2D p = (Graphics2D) g.create(); p.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            p.setColor(BORDER); p.drawRoundRect(x, y, w - 1, h - 1, 12, 12); p.dispose();
        }
    }
    /** A scrollable flow panel follows viewport width instead of clipping its last bay. */
    static final class WrapPanel extends JPanel implements Scrollable {
        WrapPanel(int horizontal, int vertical) { super(new WrapLayout(horizontal, vertical)); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 24; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) { return Math.max(24, visible.height - 24); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
    static final class VerticalPanel extends JPanel implements Scrollable {
        VerticalPanel() { setLayout(new BoxLayout(this, BoxLayout.Y_AXIS)); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 24; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) { return Math.max(24, visible.height-24); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
    /** Wraps by available width while retaining normal component preferred sizes. */
    static final class WrapLayout extends FlowLayout {
        WrapLayout(int h, int v) { super(LEFT, h, v); }
        @Override public Dimension preferredLayoutSize(Container target) {
            int width = target.getWidth();
            if (width <= 0 && target.getParent() != null) width = target.getParent().getWidth();
            if (width <= 0) width = 600;
            Insets in = target.getInsets(); int max = Math.max(80, width - in.left - in.right - getHgap() * 2);
            int rowWidth = 0, rowHeight = 0, height = getVgap();
            for (Component c : target.getComponents()) if (c.isVisible()) {
                Dimension d = c.getPreferredSize();
                if (rowWidth > 0 && rowWidth + d.width > max) { height += rowHeight + getVgap(); rowWidth = 0; rowHeight = 0; }
                rowWidth += d.width + getHgap(); rowHeight = Math.max(rowHeight, d.height);
            }
            return new Dimension(width, height + rowHeight + getVgap() + in.top + in.bottom);
        }
    }
}
