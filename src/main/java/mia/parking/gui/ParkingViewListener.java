/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.gui;

import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import mia.parking.domain.*;
import mia.parking.contract.*;
import mia.parking.dto.*;
import mia.parking.device.*;
import mia.parking.gui.*;
import mia.parking.service.*;

public interface ParkingViewListener {
 /** Called after commit, outside Core locks; GUI must dispatch to its UI thread. */
 void onDashboardChanged(DashboardView snapshot);
 void onError(ErrorCode code, String message);

 /** Optional live device stream. Existing GUI listeners remain source-compatible. */
 default void onDeviceEvent(DeviceEvent event) { }

 /** Latest device health update, published independently of parking-space snapshots. */
 default void onDeviceStatusChanged(DeviceView device) { }

 /** Patrol notices are sent after the underlying incident or alert is committed. */
 default void onSecurityNotice(SecurityNotice notice) { }
}
