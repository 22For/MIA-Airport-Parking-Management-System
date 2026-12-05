/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.service;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.contract.*;
import mia.parking.dto.*;
import mia.parking.device.*;
import mia.parking.gui.*;
import mia.parking.service.*;

public interface MembershipService {
 /** Verified eligibility at the requested instant. Legacy providers do not grant discounts by default. */
 default Optional<MembershipEligibility> findEligibility(String membershipNumber, Instant at) { return Optional.empty(); }
 /** Empty means unknown or ineligible. Does not create a registered user. */
 Optional<RegisteredUser> findRegisteredUser(String membershipNumber);
 boolean isValid(String membershipNumber);
}
