/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.membership;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import mia.parking.contract.Nullable;
import mia.parking.domain.*;
import mia.parking.service.MembershipService;
import mia.parking.core.pricing.PricingConfig;

/** Core-owned installation data for verified accounts. Never populated from a GUI-supplied discount category. */
public final class MemberDirectory implements MembershipService {
    public record Profile(@Nullable RegisteredUser user, MembershipEligibility eligibility) {
        public Profile {
            Objects.requireNonNull(eligibility);
            if (user == null ? eligibility.userId() != null
                    : !user.userId().equals(eligibility.userId()) || !eligibility.membershipNumber().equals(user.membershipNumber()))
                throw new IllegalArgumentException("Registered user and eligibility do not match");
        }
    }
    public record Catalog(int schemaVersion, List<Profile> members) {
        public Catalog {
            if (schemaVersion != 1) throw new IllegalArgumentException("Unsupported member-directory schema");
            members = List.copyOf(members);
        }
    }
    private final Map<String, Profile> profiles;
    private final Clock clock;

    public MemberDirectory(List<Profile> members, Clock clock) {
        this.clock = Objects.requireNonNull(clock);
        Map<String, Profile> indexed = new LinkedHashMap<>(); Set<UUID> users = new HashSet<>();
        for (Profile profile : members) {
            if (indexed.putIfAbsent(profile.eligibility().membershipNumber(), profile) != null)
                throw new IllegalArgumentException("Duplicate membership number");
            if (profile.user() != null && !users.add(profile.user().userId()))
                throw new IllegalArgumentException("Duplicate registered user ID");
        }
        profiles = Collections.unmodifiableMap(indexed);
    }
    public static MemberDirectory load(Path path, Clock clock) throws IOException {
        var json = new ObjectMapper().registerModule(new JavaTimeModule())
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        return new MemberDirectory(json.readValue(path.toFile(), Catalog.class).members(), clock);
    }
    public List<Profile> profiles() { return List.copyOf(profiles.values()); }
    public void validateAgainst(PricingConfig pricing) {
        if (!profiles.isEmpty() && pricing.schemaVersion() != 2)
            throw new IllegalArgumentException("Member installation requires version 2 pricing");
        for (var profile : profiles.values()) {
            var eligibility = profile.eligibility();
            if (eligibility.category() == MemberCategory.PROFESSIONAL_TRANSPORT && pricing.subscriptions().stream()
                    .noneMatch(p -> p.id().equals(eligibility.subscriptionPlanId())))
                throw new IllegalArgumentException("Member directory references an unknown monthly plan");
        }
    }
    @Override public Optional<MembershipEligibility> findEligibility(String number, Instant at) {
        return Optional.ofNullable(profiles.get(number)).map(Profile::eligibility).filter(e -> e.validAt(at));
    }
    @Override public Optional<RegisteredUser> findRegisteredUser(String number) {
        return Optional.ofNullable(profiles.get(number)).map(Profile::user);
    }
    @Override public boolean isValid(String number) { return findEligibility(number, clock.instant()).isPresent(); }
}
