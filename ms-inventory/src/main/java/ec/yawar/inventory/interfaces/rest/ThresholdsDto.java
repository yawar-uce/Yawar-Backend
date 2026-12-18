package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.StockThresholds;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** Request and response of {@code /thresholds}: the minimum stock by blood type and site (RF-23). */
final class ThresholdsDto {

    private ThresholdsDto() {
    }

    @Schema(name = "ThresholdRule", description = "Minimum of one blood type, for one bank or for every bank")
    record Rule(
            @Schema(description = "Bank the rule applies to; null = every bank without a rule of its own",
                    nullable = true) UUID bankId,
            @Schema(requiredMode = RequiredMode.REQUIRED) @NotNull BloodType bloodType,
            @Schema(description = "Stock is critical when available units are fewer than this", minimum = "0",
                    maximum = "10000", requiredMode = RequiredMode.REQUIRED)
            @NotNull @Min(0) @Max(StockThresholds.MAX_MINIMUM) Integer minimum) {
    }

    @Schema(name = "ThresholdsRequest", description = "The whole configuration; it replaces the stored one")
    record Request(
            @Schema(description = "Minimum for a blood type without a rule", minimum = "0", maximum = "10000",
                    requiredMode = RequiredMode.REQUIRED)
            @NotNull @Min(0) @Max(StockThresholds.MAX_MINIMUM) Integer defaultMinimum,
            @Schema(description = "At most one rule per (bankId, bloodType); 422 `invalid-thresholds` otherwise",
                    requiredMode = RequiredMode.REQUIRED)
            @NotNull @Size(max = 500) List<@NotNull @Valid Rule> rules) {

        List<StockThresholds.Rule> toRules() {
            return rules.stream().map(r -> new StockThresholds.Rule(r.bankId(), r.bloodType(), r.minimum())).toList();
        }
    }

    @Schema(name = "Thresholds")
    record Response(
            @Schema(requiredMode = RequiredMode.REQUIRED) int defaultMinimum,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<Rule> rules,
            @Schema(description = "Version; the ETag is \"<version>\"", requiredMode = RequiredMode.REQUIRED)
            long version) {

        static Response from(StockThresholds t) {
            return new Response(t.defaultMinimum(),
                    t.rules().stream().map(r -> new Rule(r.bankId(), r.bloodType(), r.minimum())).toList(),
                    t.version());
        }
    }
}
