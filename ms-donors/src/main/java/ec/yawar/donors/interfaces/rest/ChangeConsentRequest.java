package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.domain.ConsentPurpose;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** Body of {@code POST /api/v1/donors/me/consents}. */
@Schema(description = "The wanted state of one consent")
public record ChangeConsentRequest(
        @Schema(description = "Purpose of the consent") @NotNull ConsentPurpose purpose,
        @Schema(description = "True to grant it, false to revoke it") @NotNull Boolean granted) {
}
