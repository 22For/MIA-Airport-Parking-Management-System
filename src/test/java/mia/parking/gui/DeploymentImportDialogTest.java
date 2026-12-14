/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static mia.parking.gui.GuiTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.List;
import javax.swing.*;
import mia.parking.core.EntryParkingService;
import mia.parking.domain.*;
import mia.parking.dto.EntryRequest;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DeploymentImportDialogTest {
    private static final Path CONFIG = Path.of("files/config");

    @BeforeAll static void theme() throws Exception {
        edt(() -> {
            ParkingDashboardApp.useEnglishInterface();
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            UiTheme.install();
            return null;
        });
    }
    @BeforeEach void desktop() { assumeFalse(GraphicsEnvironment.isHeadless()); }

    private static List<Component> descendants(Component component) {
        var result = new ArrayList<Component>();
        result.add(component);
        if (component instanceof Container container)
            for (Component child : container.getComponents()) result.addAll(descendants(child));
        return result;
    }
    private static JButton button(JDialog dialog, String text) {
        return descendants(dialog).stream().filter(c -> c instanceof JButton b && text.equals(b.getText()))
                .map(JButton.class::cast).findFirst().orElseThrow();
    }
    private static String messages(JDialog dialog) {
        return descendants(dialog).stream().filter(JTextArea.class::isInstance).map(JTextArea.class::cast)
                .map(JTextArea::getText).reduce("", (a, b) -> a + "\n" + b);
    }
    private static JDialog show(String airport, String pricing, String traffic) throws Exception {
        return edt(() -> {
            var dialog = DeploymentImport.configurationDialog(null,
                    new Path[]{CONFIG.resolve(airport), CONFIG.resolve(pricing), CONFIG.resolve(traffic)});
            dialog.setModalityType(Dialog.ModalityType.MODELESS);
            dialog.setVisible(true);
            return dialog;
        });
    }

    @ParameterizedTest @CsvSource({"560,300", "700,370", "960,540"})
    void importAndCancelStayVisibleWhenTheFormNeedsScrolling(int width, int height) throws Exception {
        var dialog = show("airport-multigate.json", "pricing-operations.json", "traffic-multigate.json");
        try {
            edt(() -> {
                dialog.setSize(width, height);
                dialog.validate();
                for (String text : List.of("Import & open", "Cancel")) {
                    JButton action = button(dialog, text);
                    assertTrue(action.isShowing() && action.isEnabled(), text);
                    assertEquals(new Rectangle(0, 0, action.getWidth(), action.getHeight()), action.getVisibleRect(),
                            text + " is clipped at " + width + "x" + height);
                    var bounds = SwingUtilities.convertRectangle(action.getParent(), action.getBounds(), dialog.getContentPane());
                    assertTrue(new Rectangle(dialog.getContentPane().getSize()).contains(bounds), text + " is outside the dialog");
                    for (Container parent = action.getParent(); parent != null; parent = parent.getParent())
                        assertFalse(parent instanceof JViewport, "Confirmation actions must stay outside the scrolling form");
                }
                assertSame(button(dialog, "Import & open"), dialog.getRootPane().getDefaultButton());
                assertEquals(3, descendants(dialog).stream().filter(c -> c instanceof JTextField).count());
                assertEquals(3, descendants(dialog).stream().filter(c -> c instanceof JButton b && "Browse…".equals(b.getText())).count());
                return null;
            });
        } finally { edt(() -> { dialog.dispose(); return null; }); }
    }

    @ParameterizedTest @CsvSource({
            "airport-10000.json,airport-10000.json,traffic-single.json",
            "airport-multigate.json,pricing-operations.json,traffic-single.json"})
    void invalidFilesKeepSelectionsAndAllowRetry(String airport, String pricing, String traffic) throws Exception {
        var dialog = show(airport, pricing, traffic);
        try {
            List<String> before = edt(() -> descendants(dialog).stream().filter(JTextField.class::isInstance)
                    .map(JTextField.class::cast).map(JTextField::getText).toList());
            for (int attempt = 0; attempt < 2; attempt++) {
                edt(() -> {
                    button(dialog, "Import & open").doClick(0);
                    assertFalse(button(dialog, "Import & open").isEnabled());
                    assertFalse(button(dialog, "Cancel").isEnabled());
                    return null;
                });
                await(() -> edt(() -> messages(dialog).contains("Import failed:") && button(dialog, "Import & open").isEnabled()));
                edt(() -> {
                    assertTrue(dialog.isShowing());
                    assertTrue(button(dialog, "Cancel").isEnabled());
                    assertEquals(JDialog.DISPOSE_ON_CLOSE, dialog.getDefaultCloseOperation());
                    assertEquals(before, descendants(dialog).stream().filter(JTextField.class::isInstance)
                            .map(JTextField.class::cast).map(JTextField::getText).toList());
                    return null;
                });
            }
        } finally { edt(() -> { dialog.dispose(); return null; }); }
    }

    @Test void cancelAndEscapeCloseWithoutOpeningAnAirport() throws Exception {
        for (boolean escape : List.of(false, true)) {
            var dialog = show("airport-multigate.json", "pricing-operations.json", "traffic-multigate.json");
            try {
                edt(() -> {
                    if (escape) {
                        JRootPane root = dialog.getRootPane();
                        Object key = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                                .get(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
                        root.getActionMap().get(key).actionPerformed(new ActionEvent(root, ActionEvent.ACTION_PERFORMED, "escape"));
                    } else button(dialog, "Cancel").doClick(0);
                    assertFalse(dialog.isDisplayable());
                    assertTrue(Arrays.stream(Window.getWindows()).noneMatch(w -> w instanceof DashboardFrame && w.isShowing()));
                    return null;
                });
            } finally { edt(() -> { dialog.dispose(); return null; }); }
        }
    }

    @Test void confirmationOpensSelectedAirportAndPricesWithoutChangingTheCurrentVisit() throws Exception {
        try (var original = DeploymentImport.open(CONFIG.resolve("airport-operations.json"),
                CONFIG.resolve("pricing-operations.json"), CONFIG.resolve("traffic-single.json"))) {
            var assigned = original.core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("KEEP-CURRENT", "GB"),
                    null, new Hall("H1"), null, Duration.ofHours(1), null, false, false));
            var before = original.core.dashboard();
            DashboardFrame importedFrame = null;
            var dialog = show("airport-multigate.json", "pricing-flexible.json", "traffic-multigate.json");
            try {
                edt(() -> { button(dialog, "Import & open").doClick(0); return null; });
                await(() -> edt(() -> Arrays.stream(Window.getWindows())
                        .anyMatch(w -> w instanceof DashboardFrame && w.isShowing())));
                importedFrame = edt(() -> Arrays.stream(Window.getWindows()).filter(w -> w instanceof DashboardFrame && w.isShowing())
                        .map(DashboardFrame.class::cast).findFirst().orElseThrow());
                var importedCore = (EntryParkingService) field(importedFrame, "service");
                assertEquals(6, importedCore.dashboard().spaces().size());
                assertEquals("FLEXIBLE-DEMO-V1", importedCore.pricingCatalog().orElseThrow().schemeId());
                assertTrue(importedCore.dashboard().activeSessions().isEmpty());
                assertEquals(before.spaces(), original.core.dashboard().spaces());
                assertEquals(before.activeSessions(), original.core.dashboard().activeSessions());
                assertEquals(SessionStatus.ASSIGNED, original.core.findSession(assigned.sessionId()).orElseThrow().status());
                assertFalse(edt(dialog::isDisplayable));
            } finally {
                edt(() -> { dialog.dispose(); return null; });
                close(importedFrame);
            }
        }
    }
}
