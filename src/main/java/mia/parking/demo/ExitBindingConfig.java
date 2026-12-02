/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.demo;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Explicit device-role wiring, separate from the airport's direction-neutral Gate catalog. */
public record ExitBindingConfig(String gateId, String gateDeviceId, String exitSensorDeviceId) {
    public ExitBindingConfig {
        for (String id : new String[]{gateId, gateDeviceId, exitSensorDeviceId})
            if (Objects.requireNonNull(id, "Missing exit binding ID").isBlank())
                throw new IllegalArgumentException("Exit binding IDs must not be blank");
        if (gateDeviceId.equals(exitSensorDeviceId)) throw new IllegalArgumentException("Exit device IDs must differ");
    }
    public static ExitBindingConfig load(Path file) throws IOException {
        return new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readValue(file.toFile(), ExitBindingConfig.class);
    }
}
