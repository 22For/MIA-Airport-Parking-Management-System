/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;

public record MonthlyPlanView(String id, BigDecimal price, Currency currency, String period, Duration maximumVisitDuration) {
    public MonthlyPlanView {
        Objects.requireNonNull(price); Objects.requireNonNull(currency); Objects.requireNonNull(maximumVisitDuration);
        if (id == null || id.isBlank() || price.signum() < 0 || maximumVisitDuration.isNegative() || maximumVisitDuration.isZero()
                || !Set.of("CALENDAR_MONTH", "ROLLING_MONTH").contains(period)) throw new IllegalArgumentException("Invalid monthly plan");
    }
}
