/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import mia.parking.domain.SessionStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class MemberPricingDemoTest {
    @ParameterizedTest @CsvSource({"standard,5.60,245.00", "flexible,7.20,210.00"})
    void actualSensorWiringExplainsMemberAndLongStayQuotes(String scheme, String reduced, String longStay) throws Exception {
        List<String> output = new ArrayList<>();
        var results = MemberPricingDemo.run(Path.of("src/test/resources/six-bay-airport.json"),
                Path.of("files/config/pricing-" + scheme + "-v2.json"), Path.of("files/config/members-demo.json"), output::add);
        assertEquals(15, results.size()); assertTrue(results.stream().allMatch(r -> r.visit().status() == SessionStatus.AWAITING_EXIT));
        assertEquals(new BigDecimal(reduced), results.stream().filter(r -> r.label().equals("Subscriber: 2 h")).findFirst().orElseThrow().charge().total());
        assertEquals(new BigDecimal(longStay), results.stream().filter(r -> r.label().equals("Visitor: 16 days")).findFirst().orElseThrow().charge().total());
        assertEquals(new BigDecimal("0.00"), results.stream().filter(r -> r.label().equals("Transport: 24 h")).findFirst().orElseThrow().charge().total());
        assertTrue(output.stream().anyMatch(s -> s.contains("Monthly visit limit exceeded")));
    }
}
