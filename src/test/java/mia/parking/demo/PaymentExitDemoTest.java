/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.dto.DeviceView;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class PaymentExitDemoTest {
    @ParameterizedTest @CsvSource({"standard,15.00", "flexible,12.00"})
    void sameProductionWiringCompletesBothPricedJourneys(String scheme, String fee) throws Exception {
        List<String> output = new ArrayList<>();
        var result = PaymentExitDemo.run(Path.of("src/test/resources/six-bay-airport.json"),
                Path.of("files/config/pricing-" + scheme + ".json"),
                ExitBindingConfig.load(Path.of("files/config/exit-binding.json")), output::add);
        var core = result.core(); var visit = core.findSession(result.sessionId()).orElseThrow();
        assertEquals(new BigDecimal(fee), result.fee());
        assertEquals(SessionStatus.CLOSED, visit.status()); assertEquals(new BigDecimal("0.00"), visit.amountDue());
        assertTrue(core.dashboard().activeSessions().isEmpty()); assertEquals(8, core.getDevices().size());
        assertTrue(core.getDevices().stream().allMatch(d -> d.operationalStatus() == DeviceView.Status.OFFLINE));
        assertEquals(List.of(PaymentStatus.FAILED, PaymentStatus.PAID), core.getPayments(result.sessionId()).stream().map(Payment::status).toList());
        assertTrue(output.stream().anyMatch(line -> line.contains("Gate: OPEN | Visit: AWAITING_EXIT")));
        assertTrue(output.getLast().contains("PASS:"));
    }
}
