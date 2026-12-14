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
    static final Color OVERTIME = new Color(0xFFEDD5), HOVER = new Color(0xEDF3FA);
    private UiTheme() {}

    static Color stateBackground(String state) {
        return switch (state) {
            case "Free" -> FREE;
            case "Pending" -> PENDING;
            case "Occupied" -> OCCUPIED;
            case "Unauthorized" -> UNAUTHORIZED;
            case "Overtime" -> OVERTIME;
            default -> DISABLED;
        };
    }
    static Color stateForeground(String state) {
        return switch (state) {
            case "Free" -> new Color(0x146C54);
            case "Pending" -> new Color(0x80590B);
            case "Occupied" -> NAVY;
            case "Unauthorized" -> new Color(0xB91C1C);
            case "Overtime" -> new Color(0x9A410B);
            default -> new Color(0x475569);
        };
    }

    static void install() {
        Font font = new Font("Segoe UI", Font.PLAIN, 15);
        for (String key : new String[]{"defaultFont", "OptionPane.messageFont", "OptionPane.buttonFont", "RadioButton.font", "FormattedTextField.font", "Label.font", "Button.font", "TextField.font", "TextArea.font",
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
        b.setFont(new Font("Segoe UI", primary ? Font.BOLD : Font.PLAIN, 15));
        b.setBorder(new CompoundBorder(new LineBorder(primary ? BLUE : BORDER, 1, true), new EmptyBorder(7, 10, 7, 10)));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setRolloverEnabled(true);
        if (b.getClientProperty("mia.stateStyle") == null) {
            b.putClientProperty("mia.stateStyle", true);
            b.getModel().addChangeListener(event -> updateButtonColors(b));
        }
        updateButtonColors(b);
    }
    private static void updateButtonColors(JButton button) {
        if (button.getClientProperty("mia.custom") != null) return;
        boolean primary = Boolean.TRUE.equals(button.getClientProperty("mia.primary"));
        boolean hover = button.getModel().isRollover() || button.getModel().isPressed();
        button.setBackground(!button.isEnabled() ? CANVAS : primary ? (hover ? new Color(0x2F64A5) : BLUE) : hover ? HOVER : Color.WHITE);
        button.setForeground(!button.isEnabled() ? MUTED : primary ? Color.WHITE : NAVY);
    }
    static JPanel card(String title, String subtitle) {
        JPanel card = new JPanel(new BorderLayout(0, 10)); card.setBackground(Color.WHITE);
        card.setBorder(new CompoundBorder(new RoundBorder(), new EmptyBorder(14, 16, 14, 16)));
        JPanel heading = new JPanel(); heading.setOpaque(false); heading.setLayout(new BoxLayout(heading, BoxLayout.Y_AXIS));
        JLabel name = new JLabel(title); name.setFont(new Font("Segoe UI", Font.BOLD, 16)); name.setForeground(INK);
        heading.add(name);
        if (subtitle != null && !subtitle.isBlank()) {
            JLabel note = new JLabel(subtitle); note.setForeground(MUTED); note.setFont(new Font("Segoe UI", Font.PLAIN, 13));
            note.setMaximumSize(new Dimension(Integer.MAX_VALUE, note.getPreferredSize().height));
            heading.add(Box.createVerticalStrut(3)); heading.add(note);
        }
        card.add(heading, BorderLayout.NORTH); return card;
    }
    static void table(JTable table) {
        table.setRowHeight(36); table.setFillsViewportHeight(true); table.setShowVerticalLines(false);
        table.setGridColor(BORDER); table.setIntercellSpacing(new Dimension(0, 1));
        table.setForeground(INK); table.setBackground(Color.WHITE);
        table.setFont(new Font("Segoe UI", Font.PLAIN, 15));
        table.setSelectionBackground(new Color(0xE5EFFA)); table.setSelectionForeground(INK);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setPreferredSize(new Dimension(0, 38));
        table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                super.getTableCellRendererComponent(t, v, s, f, r, c);
                setHorizontalAlignment(SwingConstants.LEFT);
                setBackground(CANVAS); setForeground(MUTED); setFont(new Font("Segoe UI", Font.BOLD, 14));
                setBorder(new EmptyBorder(6, 9, 6, 9)); return this;
            }
        });
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                super.getTableCellRendererComponent(t, v instanceof Enum<?> ? human(v) : v, s, f, r, c);
                setHorizontalAlignment(SwingConstants.LEFT);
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
            t.setFont(new Font("Segoe UI", Font.PLAIN, 15)); t.setForeground(INK); t.setBackground(Color.WHITE);
            t.setBorder(new CompoundBorder(new LineBorder(BORDER, 1, true), new EmptyBorder(7, 9, 7, 9)));
        } else if (c instanceof JComboBox<?> combo) {
            combo.setUI(new javax.swing.plaf.basic.BasicComboBoxUI() {
                @Override protected JButton createArrowButton() {
                    JButton arrow = new JButton(new LineIcon("Chevron down"));
                    arrow.setBackground(Color.WHITE); arrow.setForeground(MUTED);
                    arrow.setBorder(new EmptyBorder(0, 2, 0, 2)); arrow.setFocusable(false);
                    return arrow;
                }
            });
            combo.setFont(new Font("Segoe UI", Font.PLAIN, 15)); combo.setBackground(Color.WHITE); combo.setForeground(INK);
            combo.setBorder(new LineBorder(BORDER));
            combo.setMinimumSize(new Dimension(90, 32));
            Dimension preferred = combo.getPreferredSize();
            combo.setPreferredSize(new Dimension(Math.max(100, preferred.width + 8), Math.max(34, preferred.height)));
        } else if (c instanceof JScrollPane scroll) {
            scroll.getViewport().setBackground(Color.WHITE); scroll.getVerticalScrollBar().setUnitIncrement(20);
            if (scroll.getViewport().getView() instanceof JTable table && table.getClientProperty("mia.widthTracking") == null) {
                table.putClientProperty("mia.widthTracking", true);
                Runnable resize = () -> fitTableColumns(table);
                scroll.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
                    @Override public void componentResized(java.awt.event.ComponentEvent event) { resize.run(); }
                }); resize.run();
            }
        }
        // UI delegates own their arrow/header controls; do not restyle those as ordinary action buttons.
        if (c instanceof Container container && !(c instanceof JComboBox<?>) && !(c instanceof JScrollBar)
                && !(c instanceof JTable) && !(c instanceof JSpinner)) for (Component child : container.getComponents()) apply(child);
    }
    static void fitTableColumns(JTable table) {
        if (!(table.getParent() instanceof JViewport viewport)) return;
        int minimum = Collections.list(table.getColumnModel().getColumns()).stream()
                .mapToInt(javax.swing.table.TableColumn::getPreferredWidth).sum();
        table.setAutoResizeMode(viewport.getWidth() >= minimum ? JTable.AUTO_RESIZE_ALL_COLUMNS : JTable.AUTO_RESIZE_OFF);
    }

    /** Empty guidance belongs to the viewport, never to a fabricated data row. */
    static JScrollPane tableScroll(JTable table, String title, String guidance) {
        JViewport viewport = new JViewport() {
            @Override protected void paintChildren(Graphics graphics) {
                super.paintChildren(graphics);
                if (table.getRowCount() != 0) return;
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                boolean filtered = table.getModel().getRowCount() > 0;
                String heading = filtered ? "No matching records" : title;
                String help = filtered ? "Clear or adjust the search to see more records." : guidance;
                int y = Math.min(94, Math.max(26, getHeight() / 2 - 10));
                g.setFont(new Font("Segoe UI", Font.BOLD, 16)); g.setColor(INK);
                g.drawString(heading, Math.max(12, (getWidth() - g.getFontMetrics().stringWidth(heading)) / 2), y);
                g.setFont(new Font("Segoe UI", Font.PLAIN, 14)); g.setColor(MUTED);
                if (getHeight() > 60 && g.getFontMetrics().stringWidth(help) < getWidth() - 24)
                    g.drawString(help, (getWidth() - g.getFontMetrics().stringWidth(help)) / 2, y + 24);
                g.dispose();
            }
        };
        viewport.setBackground(Color.WHITE); viewport.setView(table);
        JScrollPane scroll = new JScrollPane(); scroll.setViewport(viewport);
        scroll.setBorder(new LineBorder(BORDER));
        table.getModel().addTableModelListener(event -> viewport.repaint());
        if (table.getRowSorter() != null) table.getRowSorter().addRowSorterListener(event -> viewport.repaint());
        return scroll;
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
