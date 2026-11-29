/* Team member 1 (Core): Yanli Zhang (2026248006)
 * Team member 2 (Devices): Zhuoyan Zhu (2026248025)
 * Team member 3 (GUI): Meizhu Pan (2026248067)
 */
package mia.parking.core.pricing;

import java.nio.file.Path;
import java.util.List;

/** Lists validated external tariff data; does not calculate or collect a parking charge. */
public final class PricingConfigDemo {
    private PricingConfigDemo() {}

    public static void main(String[] args) throws Exception {
        List<String> paths = args.length == 0
                ? List.of("files/config/pricing-standard.json", "files/config/pricing-flexible.json")
                : List.of(args);
        for (String path : paths) {
            PricingConfig config = PricingConfig.load(Path.of(path));
            System.out.println("Loaded " + path + ": " + config.schemeId() + " " + config.currency()
                    + ", default=" + config.defaultOptionId());
            for (var option : config.durationOptions()) {
                System.out.println("  " + option.id() + ": " + option.quantity().toPlainString() + " "
                        + option.unit() + " (" + option.duration() + "), " + option.price().toPlainString());
            }
            System.out.println("  Overtime per started hour: " + config.billing().overtime().feePerUnit());
        }
        System.out.println("Configuration validation only. Run mia.parking.core.PricingDemo for actual visitor session quotes.");
    }
}
