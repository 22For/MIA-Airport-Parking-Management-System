/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static mia.parking.gui.GuiTestSupport.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.GraphicsEnvironment;
import java.math.BigDecimal;
import java.nio.file.*;
import javax.swing.*;
import mia.parking.domain.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MultiGateGuiTest {
    @TempDir Path dir;

    @Test void chosenLanesReachBillingAndReferencePriceIsNotChargedAsAFixedPackage() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "Swing test needs a display");
        var mapper = new ObjectMapper();
        ObjectNode airport = (ObjectNode) mapper.readTree(Path.of("src/test/resources/six-bay-airport.json").toFile());
        ((ArrayNode) airport.get("gates")).add("NORTH").add("SOUTH");
        for (var zone : airport.get("zones")) for (var group : zone.get("groups"))
            ((ObjectNode) group.get("distancesToGates")).put("NORTH", 40).put("SOUTH", 100);
        Path layout = Files.writeString(dir.resolve("airport.json"), airport.toString());
        Path traffic = Files.writeString(dir.resolve("traffic.json"), """
                {"speed":0,"entranceGateId":"WEST","exitGateId":"EAST",
                 "entranceGateIds":["WEST","NORTH"],"exitGateIds":["EAST","SOUTH"],
                 "flows":[{"count":1,"startSeconds":3600,"hallId":"H1","vehicleKind":"CAR","parkingSeconds":30}]}
                """);
        var source = new TestClock();
        try (var app = DashboardApplication.open(new DashboardApplication.Files(layout, PRICE, traffic), clock(source), null, dir.resolve("backups"))) {
            var frame = frame(app);
            try {
                edt(() -> {
                    frame.addNotify(); frame.setSize(1440, 940); frame.navigateTo("New parking session"); frame.validate();
                    ((JTextField) field(frame, "vehicleField")).setText("MULTI-GUI");
                    ((JComboBox<?>) field(frame, "hallChoice")).setSelectedItem(new Hall("H1"));
                    var entrances = (JComboBox<?>) field(frame, "entranceGateChoice");
                    var exits = (JComboBox<?>) field(frame, "journeyExitChoice");
                    assertEquals(2, entrances.getItemCount()); assertEquals(2, exits.getItemCount());
                    entrances.setSelectedItem("NORTH"); exits.setSelectedItem("SOUTH");
                    @SuppressWarnings("unchecked") var tariffs = (JComboBox<String>) field(frame, "tariffChoice");
                    tariffs.setSelectedItem("H4");
                    var rendered = (JLabel) tariffs.getRenderer().getListCellRendererComponent(new JList<>(), "H4", 0, false, false);
                    assertTrue(rendered.getText().contains("reference EUR 12.00"));
                    assertTrue(tariffs.getToolTipText().contains("before discounts"));
                    if (Boolean.getBoolean("mia.gui.capture")) {
                        for (int width : new int[]{980, 1440}) {
                            frame.setSize(width, width == 980 ? 640 : 940); frame.validate();
                            var image = new java.awt.image.BufferedImage(width, frame.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
                            var g = image.createGraphics(); frame.getRootPane().printAll(g); g.dispose();
                            javax.imageio.ImageIO.write(image, "png", Path.of("target", "multigate-registration-" + width + ".png").toFile());
                        }
                    }
                    return null;
                });
                click(frame, "entrySaveButton"); await(() -> !app.core.dashboard().activeSessions().isEmpty());
                var id = onlyVisit(app).sessionId();
                await(() -> "NORTH".equals(app.core.getSessionDetails(id).visit().entranceGateId()));
                assertEquals("NORTH", app.core.getSessionDetails(id).visit().originalRequest().entranceGateId());
                assertEquals("SOUTH", app.traffic.exitGateId(id));
                advance(app, source, 13);
                await(() -> app.core.findSession(id).orElseThrow().status() == SessionStatus.PARKED);
                var center = (SimulationCenter) field(frame, "center");
                await(() -> enabled(center, "next") && edt(() -> ((JButton) field(center, "next")).getText().equals("Leave bay")));
                advance(app, source, 1800); click(center, "next");
                await(() -> app.core.findSession(id).orElseThrow().status() == SessionStatus.AWAITING_EXIT);
                assertEquals(0, new BigDecimal("4.00").compareTo(app.core.findSession(id).orElseThrow().amountDue()),
                        "H4 is a planned-duration reference; a 30-minute V2 stay costs EUR 4, not EUR 12");
                advance(app, source, 9); await(() -> !app.traffic.ownsJourney(id));
                var billing = history(frame); selectVisit(billing, "MULTI-GUI");
                edt(() -> {
                    var exits = (JComboBox<?>) field(billing, "exitGate");
                    assertTrue(exits.isVisible()); assertEquals(2, exits.getItemCount()); exits.setSelectedItem("SOUTH");
                    return null;
                });
                scanPlate(billing, "MULTI-GUI");
                assertTrue(app.traffic.hasExitPlateMatch("SOUTH", id));
                assertFalse(app.traffic.hasExitPlateMatch("EAST", id));
                await(() -> enabled(billing, "payButton")); click(billing, "payButton");
                await(() -> enabled(billing, "exitButton")); click(billing, "exitButton");
                await(() -> enabled(billing, "passExitButton")); click(billing, "passExitButton");
                await(() -> app.core.findSession(id).orElseThrow().status() == SessionStatus.CLOSED);
                assertEquals("SOUTH", app.core.getSessionDetails(id).visit().exitGateId());
                assertEquals(1, app.core.getPayments(id).size());
                assertEquals(0, new BigDecimal("4.00").compareTo(app.core.getPayments(id).getFirst().amount()));
            } finally { close(frame); }
        }
    }
}
