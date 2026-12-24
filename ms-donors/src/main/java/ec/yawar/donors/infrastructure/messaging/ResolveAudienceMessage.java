package ec.yawar.donors.infrastructure.messaging;

import ec.yawar.donors.application.ResolveAudienceUseCase.Mode;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.platform.envelope.Envelope;
import java.util.UUID;

/**
 * The command {@code donors.resolve-audience} of ms-campaigns as this service reads it: the contract is the
 * {@code ResolveAudience} message of docs/asyncapi/ms-campaigns.yaml.
 */
public record ResolveAudienceMessage(UUID audienceId, Mode mode, BloodType bloodType, UUID pointId) {

    public static final String EVENT_TYPE = "donors.resolve-audience";

    public static ResolveAudienceMessage from(Envelope envelope) {
        return new ResolveAudienceMessage(null, null, null, null);
    }
}
