/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;
import static mia.parking.gui.GuiTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import java.awt.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import mia.parking.core.*;
import mia.parking.core.pricing.PricingConfig;
import mia.parking.device.DeviceEvent;
import mia.parking.domain.*;
import mia.parking.dto.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReviewDisplayRegressionTest {
    @TempDir Path dir;
    EntryRequest entry(String plate, String hall) {
        return new EntryRequest(UUID.randomUUID(),new Vehicle(plate,"FR"),null,new Hall(hall),null,Duration.ofHours(1),null,false,false);
    }
    String labels(Component c) {
        String text=c instanceof JLabel l ? l.getText()+"\n" : "";
        if(c instanceof Container parent) for(Component child:parent.getComponents()) text+=labels(child);
        return text;
    }
    @ParameterizedTest @CsvSource({"80,90,6","20,50,3"})
    void physicalOccupancyUsesCoreIncludingCustomThresholds(int warning,int stop,int count) throws Exception {
        var mapper=new ObjectMapper().registerModule(new JavaTimeModule());
        ObjectNode root=(ObjectNode)mapper.readTree(Files.readString(Path.of("src/test/resources/six-bay-airport.json")));
        ObjectNode rules=mapper.valueToTree(OperationsRules.legacy());
        rules.put("warningPercent",warning); rules.put("stopPercent",stop); root.set("operations",rules);
        var clock = clock(new TestClock());
        var core=new EntryParkingService(AirportLayout.fromJson(root.toString()),clock,
                PricingConfig.load(Path.of("files/config/pricing-standard.json")),Duration.ofMinutes(10),Duration.ofMinutes(15),Optional.empty());
        var frame=edt(() -> new DashboardFrame(core));
        try {
            for(int i=0;i<count;i++) {
                var result = core.enter(entry("CAP-"+i,"H1"));
                String sensor = "status-test-" + result.spaceId();
                core.reportDeviceStatus(new DeviceView(sensor, DeviceView.DeviceType.SPACE_SENSOR,
                        result.spaceId(), DeviceView.Status.ONLINE, clock.instant(), null));
                core.onDeviceEvent(new DeviceEvent(UUID.randomUUID(), sensor, DeviceEventType.SPACE_ARRIVED,
                        clock.instant(), result.sessionId(), result.spaceId(), null, null));
                if(core.getZoneCapacity().getFirst().capacity()==CoreRecord.Capacity.WARNING)
                    await(() -> edt(() -> labels((Component)field(frame,"occupancyBody")).contains("Standby")));
            }
            assertEquals(CoreRecord.Capacity.SUSPENDED,core.getZoneCapacity().getFirst().capacity());
            var capacity = core.getZoneCapacity().getFirst();
            long percentage = Math.round(100.0 * capacity.occupied() / capacity.total());
            await(() -> edt(() -> labels((Component)field(frame,"occupancyBody")).contains(percentage+"% occupied  ·  Access suspended")));
            assertTrue(edt(() -> labels((Component)field(frame,"occupancyBody")).contains(count+" occupied")));
        } finally { close(frame); }
    }
    @Test void destinationIsTheSessionHallAndOfflineIsNotFault() throws Exception {
        var core=new EntryParkingService(AirportLayout.load(AIRPORT),clock(new TestClock()),PricingConfig.load(PRICE),
                Duration.ofMinutes(10),Duration.ofMinutes(15),Optional.empty());
        var visit=core.enter(entry("TO-H2","H2"));
        assertEquals("H1",core.dashboard().spaces().stream().filter(s->s.spaceId().equals(visit.spaceId())).findFirst().orElseThrow().hall().toString());
        var frame=edt(() -> new DashboardFrame(core));
        try {
            await(() -> edt(() -> {
                var quick=(DefaultTableModel)field(frame,"parkingModel");
                var active=(DefaultTableModel)field(frame,"activeVehicleModel");
                return quick.getRowCount()==1 && active.getRowCount()==1
                    && "Hall H2".equals(quick.getValueAt(0,2)) && "Hall H2".equals(active.getValueAt(0,2));
            }));
            frame.onDeviceStatusChanged(new DeviceView("NORMAL-STOP",DeviceView.DeviceType.CAMERA,visit.spaceId(),DeviceView.Status.OFFLINE,START,null));
            await(() -> edt(() -> ((DefaultTableModel)field(frame,"deviceModel")).getRowCount()==1));
            assertEquals("0",edt(() -> ((Map<String,JLabel>)field(frame,"securityMetricValues")).get("Device faults").getText()));
            assertTrue(edt(() -> ((Set<?>)field(frame,"activeDeviceAlerts")).isEmpty()));
        } finally { close(frame); }
    }
    @Test void thousandBayShutdownDropsUiUpdatesButCompletesRuntimeClose() throws Exception {
        var mapper=new ObjectMapper();
        var root=mapper.readTree(Files.readString(Path.of("src/test/resources/six-bay-airport.json")));
        for(var zone:root.path("zones")) for(var group:zone.path("groups")) ((ObjectNode)group).put("numberOfSpaces",500);
        Path airport=Files.writeString(dir.resolve("airport.json"),root.toString());
        Path traffic=Files.writeString(dir.resolve("traffic.json"),"""
            {"speed":0,"entranceGateId":"WEST","exitGateId":"EAST","selfTestIntervalSeconds":0,"flows":[
             {"count":1,"startSeconds":3600,"hallId":"H1","vehicleKind":"CAR","parkingSeconds":10}]}
            """);
        try(var app=DashboardApplication.open(new DashboardApplication.Files(airport,Path.of("files/config/pricing-standard.json"),traffic),
                clock(new TestClock()),null,dir.resolve("backups"))) {
            var frame=frame(app);
            try {
                app.traffic.start(); await(() -> app.core.getDevices().size()==2004);
                long begin=System.nanoTime();
                close(frame); // existing helper waits for the actual shutdownFinished flag, maximum 8 seconds
                long millis=(System.nanoTime()-begin)/1_000_000;
                assertTrue(millis<8000,"shutdown took "+millis+" ms");
                assertEquals(mia.parking.simulation.TrafficSimulationRuntime.State.CLOSED,app.traffic.status().state());
                assertTrue(app.core.getDevices().stream().allMatch(d->d.operationalStatus()==DeviceView.Status.OFFLINE));
                System.out.println("1000 bays / 2004 devices shutdown: "+millis+" ms");
            } finally { close(frame); }
        }
    }
}

