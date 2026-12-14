/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.dto;

import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Immutable pricing selector snapshot for the GUI. */
public record PricingCatalogView(String schemeId, Currency currency, String defaultOptionId,
                                 List<TariffOptionView> options, List<RateWindow> rateWindows) {
    public record RateWindow(mia.parking.domain.VehicleKind vehicle, int from, int until,
                             java.math.BigDecimal factor) {}

    public PricingCatalogView(String schemeId, Currency currency, String defaultOptionId,
                              List<TariffOptionView> options) {
        this(schemeId, currency, defaultOptionId, options, List.of());
    }
    public PricingCatalogView {
        Objects.requireNonNull(schemeId, "schemeId");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(defaultOptionId, "defaultOptionId");
        options = List.copyOf(options);
        rateWindows = List.copyOf(rateWindows);
        var ids = new HashSet<String>();
        for (var option : options) {
            if (!ids.add(option.id())) throw new IllegalArgumentException("Duplicate tariff option");
        }
        if (schemeId.isBlank() || !ids.contains(defaultOptionId))
            throw new IllegalArgumentException("Invalid pricing catalog or default option");
    }
}
