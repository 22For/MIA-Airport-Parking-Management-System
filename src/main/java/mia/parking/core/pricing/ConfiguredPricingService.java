/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import mia.parking.domain.ErrorCode;
import mia.parking.domain.ParkingSession;
import mia.parking.domain.SessionStatus;
import mia.parking.dto.EntryRequest;
import mia.parking.dto.PricingCatalogView;
import mia.parking.dto.TariffOptionView;
import mia.parking.service.ParkingException;
import mia.parking.service.PricingService;

/** Visitor package pricing. This immutable instance retains its loaded rules for all its sessions. */
public final class ConfiguredPricingService implements PricingService {
    private final PricingConfig config;
    private final PricingCatalogView catalog;

    public ConfiguredPricingService(PricingConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        catalog = new PricingCatalogView(config.schemeId(), config.currency(), config.defaultOptionId(),
                config.durationOptions().stream()
                        .map(o -> new TariffOptionView(o.id(), o.duration(), o.price())).toList());
    }

    public PricingCatalogView catalog() { return catalog; }
    @Override public Currency currency() { return config.currency(); }

    /** Validate selection before Core reserves any bay. Old duration inputs must match exactly one package. */
    public PricingConfig.DurationOption resolveOption(EntryRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.membershipNumber() != null)
            throw new ParkingException(ErrorCode.INVALID_REQUEST,
                    "Member pricing is not connected yet; no staff discount or monthly entitlement can be verified");
        if (request.selectedTariffOptionId() != null) {
            var option = config.findOption(request.selectedTariffOptionId()).orElseThrow(() ->
                    new ParkingException(ErrorCode.INVALID_REQUEST, "Unknown tariff option: " + request.selectedTariffOptionId()));
            if (request.requestedDuration() != null && !option.duration().equals(request.requestedDuration()))
                throw new ParkingException(ErrorCode.INVALID_REQUEST, "Requested duration conflicts with selected tariff option");
            return option;
        }
        if (request.requestedDuration() == null) return config.defaultOption();
        var matches = config.durationOptions().stream()
                .filter(o -> o.duration().equals(request.requestedDuration())).toList();
        if (matches.size() != 1) throw new ParkingException(ErrorCode.INVALID_REQUEST,
                "Requested duration must match exactly one tariff option; submit its ID explicitly");
        return matches.get(0);
    }

    @Override public BigDecimal calculateCharge(ParkingSession session, Instant asOf) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(asOf, "asOf");
        if (session.membershipNumber() != null || session.registeredUserId() != null)
            throw new ParkingException(ErrorCode.INVALID_REQUEST, "Member pricing is not connected yet");
        if (!config.schemeId().equals(session.pricingSchemeId()) || session.selectedTariffOptionId() == null)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Session is not bound to this pricing scheme");
        var option = config.findOption(session.selectedTariffOptionId()).orElseThrow(() ->
                new ParkingException(ErrorCode.INVALID_STATE, "Session tariff option is unavailable"));
        if (!option.duration().equals(session.plannedDuration()))
            throw new ParkingException(ErrorCode.INVALID_STATE, "Session duration conflicts with its tariff option");
        if (session.status() == SessionStatus.ASSIGNED || session.status() == SessionStatus.CANCELLED)
            return BigDecimal.ZERO.setScale(config.billing().decimalPlaces());
        if (session.parkingStartTime() == null)
            throw new ParkingException(ErrorCode.INVALID_STATE, "Parking start must be confirmed before quoting");
        if ((session.status() == SessionStatus.AWAITING_EXIT || session.status() == SessionStatus.CLOSED)
                && session.leaveSpaceTime() == null)
            throw new ParkingException(ErrorCode.INVALID_STATE, "A departed session requires its observed departure time");
        Instant end = session.leaveSpaceTime() == null ? asOf : session.leaveSpaceTime();
        if (end.isBefore(session.parkingStartTime()))
            throw new IllegalArgumentException("Quote time precedes confirmed parking start");
        Duration elapsed = Duration.between(session.parkingStartTime(), end);
        long extraHours = 0;
        if (elapsed.compareTo(option.duration()) > 0) {
            Duration overtime = elapsed.minus(option.duration());
            extraHours = overtime.getSeconds() / 3600;
            // Preserve sub-second precision: even one nanosecond starts the next overtime hour.
            if (overtime.getSeconds() % 3600 != 0 || overtime.getNano() != 0) extraHours++;
        }
        return option.price().add(config.billing().overtime().feePerUnit()
                        .multiply(BigDecimal.valueOf(extraHours)))
                .setScale(config.billing().decimalPlaces(), config.billing().roundingMode());
    }
}
