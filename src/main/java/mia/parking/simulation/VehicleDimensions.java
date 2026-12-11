/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.simulation;

import mia.parking.domain.VehicleKind;

/** Dimensions measured by the simulated entrance camera, in millimetres. */
public record VehicleDimensions(int lengthMm, int widthMm, int heightMm) {
    public VehicleDimensions {
        if (lengthMm <= 0 || widthMm <= 0 || heightMm <= 0)
            throw new IllegalArgumentException("Vehicle dimensions must all be positive millimetres");
    }

    VehicleKind classify() {
        if (lengthMm > 5_000 || widthMm > 2_050 || heightMm > 2_200) return VehicleKind.COMMERCIAL;
        if (lengthMm <= 3_000 && widthMm <= 1_200 && heightMm <= 1_800) return VehicleKind.MOTORCYCLE;
        return VehicleKind.CAR;
    }

    static VehicleDimensions sample(VehicleKind kind) {
        return switch (kind) {
            case CAR -> new VehicleDimensions(4_500, 1_800, 1_450);
            case MOTORCYCLE -> new VehicleDimensions(2_200, 820, 1_350);
            case COMMERCIAL -> new VehicleDimensions(6_200, 2_280, 2_800);
        };
    }
}
