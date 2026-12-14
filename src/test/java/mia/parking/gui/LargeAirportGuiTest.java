/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import static mia.parking.gui.GuiTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import java.awt.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import javax.swing.*;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.domain.*;
import mia.parking.dto.*;
import org.junit.jupiter.api.*;

/** Exercises the actual Swing/Core boundary without starting B's device or traffic simulation. */
@Timeout(120)
class LargeAirportGuiTest {
    EntryParkingService core;
    DashboardFrame frame;
    @BeforeEach void open() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "Swing scale checks require a desktop");
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); UiTheme.install();
        core = new EntryParkingService(AirportLayout.load(Path.of("files/config/airport-10000.json")), clock(new TestClock()),
                PricingConfig.load(PRICE), Duration.ofMinutes(10), Duration.ofMinutes(15), Optional.empty());
        frame = edt(() -> { var window = new DashboardFrame(core, clock(new TestClock())); window.setVisible(true); return window; });
        await(() -> text(frame, "totalValue").equals("10000"));
    }
    @AfterEach void closeWindow() throws Exception { close(frame); }
    @SuppressWarnings("unchecked")
    Map<String, JButton> tiles(ParkingGridPanel grid) throws Exception { return (Map<String, JButton>)field(grid, "tiles"); }

    @Test void allTenThousandBaysAreReachableWithoutCreatingTenThousandButtons() throws Exception {
        var compact = (ParkingGridPanel)field(frame, "grid");
        var full = (ParkingGridPanel)field(frame, "spacesGrid");
        edt(() -> { frame.navigateTo("Parking Spaces"); return null; });
        Set<String> all = new HashSet<>(); long maxPageMs = 0;
        for (String zone : List.of("A", "B", "C")) {
            edt(() -> { ((JComboBox<?>)field(full, "zoneSelector")).setSelectedItem(zone); return null; });
            int countBefore = all.size();
            while (true) {
                long begin = System.nanoTime();
                Set<String> ids = edt(() -> {
                    assertTrue(tiles(full).size() <= 50); assertTrue(tiles(compact).size() <= 8);
                    return Set.copyOf(tiles(full).keySet());
                });
                for (String id : ids) assertTrue(all.add(id), "Repeated page or duplicate bay " + id);
                if (!enabled(full, "next")) break;
                edt(() -> { ((JButton)field(full, "next")).doClick(0); return null; });
                maxPageMs = Math.max(maxPageMs, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin));
            }
            assertEquals(zone.equals("A") ? 4000 : 3000, all.size() - countBefore);
            assertEquals("10000", text(frame, "totalValue"));
        }
        assertEquals(10_000, all.size());
        assertEquals(core.dashboard().spaces().stream().map(SpaceView::spaceId).collect(java.util.stream.Collectors.toSet()), all);
        edt(() -> { full.selectSpace("C-MOTO-060"); return null; });
        await(() -> enabled(full, "more"));
        click(full, "disableSpaceButton");
        await(() -> text(frame, "availableValue").equals("9999"));
        assertEquals(OperationalStatus.DISABLED, core.getBayDetails("C-MOTO-060").space().operation());
        assertTrue(edt(() -> tiles(full).containsKey("C-MOTO-060")));
        await(() -> edt(() -> {
            var enable = (JButton) field(full, "enableSpaceButton");
            if (!enable.isEnabled()) return false;
            assertEquals("C-MOTO-060", full.selectedSpace().spaceId());
            enable.doClick(0);
            return true;
        }));
        await(() -> text(frame, "availableValue").equals("10000"));
        System.out.printf(Locale.ROOT, "SCALE GUI: paged through 10000 unique bays; max next-page round trip=%d ms; tile limits=8/50%n", maxPageMs);
    }

    @Test void liveCoreUpdatesKeepTotalsAndSelectedBayWhileTheEdtResponds() throws Exception {
        var full = (ParkingGridPanel)field(frame, "spacesGrid");
        edt(() -> { frame.navigateTo("Parking Spaces"); full.selectSpace("C-MOTO-060"); return null; });
        long maxEdtMs = 0; int probes = 0;
        try (var worker = Executors.newSingleThreadExecutor()) {
            Future<?> mutations = worker.submit(() -> {
                for (int i = 0; i < 200; i++) core.enter(new EntryRequest(UUID.randomUUID(), new Vehicle("LIVE-" + i, "US"),
                        null, new Hall(List.of("H1", "H3", "H5").get(i % 3)), null, null, null, false, false, "H2", "IN"));
            });
            do {
                long begin = System.nanoTime();
                edt(() -> { assertTrue(tiles(full).size() <= 50); return null; });
                maxEdtMs = Math.max(maxEdtMs, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin));
                probes++; Thread.sleep(15);
            } while (!mutations.isDone() || probes < 20);
            mutations.get();
        }
        await(() -> text(frame, "reservedValue").equals("200"));
        assertEquals("10000", text(frame, "totalValue")); assertEquals("9800", text(frame, "availableValue"));
        assertEquals("C-MOTO-060", edt(() -> field(full, "selectedId")));
        assertEquals(200, core.dashboard().activeSessions().size());
        assertTrue(maxEdtMs < 2000, "EDT stalled during live updates: " + maxEdtMs + " ms");
        edt(() -> { frame.navigateTo("Statistics"); return null; });
        var statistics = field(frame, "statisticsPanel");
        await(() -> !text(statistics, "message").startsWith("Loading"));
        edt(() -> { ((JComboBox<?>)field(statistics, "zone")).setSelectedItem("C"); return null; });
        await(() -> text(statistics, "message").startsWith("Zone C"));
        System.out.printf(Locale.ROOT, "SCALE GUI: 200 live admissions across 10000 bays; %d EDT probes; max round trip=%d ms%n", probes, maxEdtMs);
    }
}
