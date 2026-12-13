/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.awt.*;
import javax.swing.Icon;

/** Small vector icons drawn with Java2D, independent of fonts, assets and external libraries. */
final class LineIcon implements Icon {
    private final String kind;
    LineIcon(String kind) { this.kind = kind; }
    @Override public int getIconWidth() { return 22; }
    @Override public int getIconHeight() { return 22; }
    @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create(); g.translate(x + 1, y + 1);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(c.getForeground()); g.setStroke(new BasicStroke(1.55f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (kind) {
            case "Chevron right" -> g.drawPolyline(new int[]{7, 12, 7}, new int[]{6, 10, 14}, 3);
            case "Chevron down" -> g.drawPolyline(new int[]{6, 10, 14}, new int[]{7, 12, 7}, 3);
            case "Calendar" -> { g.drawRoundRect(2, 4, 16, 14, 2, 2); g.drawLine(2, 8, 18, 8); g.drawLine(6, 2, 6, 5); g.drawLine(14, 2, 14, 5); for (int a : new int[]{6, 10, 14}) for (int b : new int[]{11, 15}) g.drawLine(a, b, a, b); }
            case "Dashboard" -> { for (int a : new int[]{2, 11}) for (int b : new int[]{2, 11}) g.drawRoundRect(a, b, 6, 6, 2, 2); }
            case "Active Parking" -> { g.drawRoundRect(2, 8, 16, 8, 3, 3); g.drawLine(5, 8, 7, 3); g.drawLine(7, 3, 14, 3); g.drawLine(14, 3, 16, 8); g.drawLine(5, 17, 5, 18); g.drawLine(15, 17, 15, 18); g.drawLine(5, 12, 7, 12); g.drawLine(13, 12, 15, 12); }
            case "Parking Spaces" -> { g.drawRoundRect(2, 2, 16, 16, 3, 3); g.drawLine(8, 15, 8, 6); g.drawRoundRect(8, 6, 6, 5, 2, 2); }
            case "Sessions & Billing" -> { g.drawRect(5, 2, 11, 16); for (int b : new int[]{6, 10, 14}) g.drawLine(8, b, 13, b); }
            case "Members & Plans" -> { g.drawOval(7, 2, 6, 6); g.drawArc(3, 10, 14, 13, 0, 180); g.drawLine(3, 16, 17, 16); }
            case "Alerts & Incidents" -> { g.drawPolygon(new int[]{10, 19, 1}, new int[]{2, 18, 18}, 3); g.drawLine(10, 7, 10, 12); g.drawLine(10, 15, 10, 15); }
            case "Gates & Sensors" -> { g.drawRect(2, 10, 4, 8); g.drawLine(6, 10, 18, 5); g.drawLine(10, 8, 11, 11); g.drawLine(15, 6, 16, 9); g.drawLine(1, 19, 19, 19); }
            case "Statistics" -> { g.drawLine(3, 2, 3, 18); g.drawLine(3, 18, 19, 18); g.drawLine(7, 14, 7, 10); g.drawLine(12, 14, 12, 6); g.drawLine(17, 14, 17, 3); }
            case "Simulation Center", "Traffic" -> { g.drawLine(2, 6, 18, 6); g.drawPolyline(new int[]{14,18,14}, new int[]{2,6,10}, 3); g.drawLine(18, 14, 2, 14); g.drawPolyline(new int[]{6,2,6}, new int[]{10,14,18}, 3); }
            case "Activity log" -> { g.drawRect(3,2,14,17); for(int y0:new int[]{6,10,14}) {g.drawOval(6,y0,1,1);g.drawLine(10,y0+1,14,y0+1);} }
            case "Settings" -> { for (int b : new int[]{4, 10, 16}) g.drawLine(2, b, 18, b); g.drawOval(5, 2, 4, 4); g.drawOval(12, 8, 4, 4); g.drawOval(7, 14, 4, 4); }
            default -> { g.drawLine(3, 5, 17, 5); g.drawLine(3, 10, 17, 10); g.drawLine(3, 15, 17, 15); }
        }
        g.dispose();
    }
}
