/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;

/** Package selector data; price is the undiscounted base price in the catalog's currency. */
public record TariffOptionView(String id, Duration duration, BigDecimal price) {
    public TariffOptionView {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(duration, "duration");
        Objects.requireNonNull(price, "price");
        if (id.isBlank() || duration.isNegative() || duration.isZero() || price.signum() < 0)
            throw new IllegalArgumentException("Invalid tariff option");
    }
}
