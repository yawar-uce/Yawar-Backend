package ec.yawar.campaigns.domain;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The catalogue of invitation texts. There is no free text: a campaign names one of these, and the donor reads its
 * subject and its body as they are. A text never names a blood type, a patient or clinical data, and never presses
 * the donor (CampaignTemplatesTest walks them all). To change a text, raise its version: a launched campaign keeps the
 * version it was launched with.
 */
public final class CampaignTemplates {

    /** The one an automatic draft takes. */
    public static final String DEFAULT_ID = "URGENT_NEED";

    private static final List<CampaignTemplate> CURRENT = List.of(
            new CampaignTemplate("COMMUNITY_INVITATION", 1, "Invitación general",
                    "Te invitamos a donar sangre",
                    "Hola. Queremos invitarte a donar sangre cuando te quede bien. Puedes reservar tu cita en el punto "
                            + "de donación que prefieras. Gracias por ser parte de Yawar."),
            new CampaignTemplate("POINT_NEAR_YOU", 1, "Citas disponibles en el punto",
                    "Hay citas disponibles para donar",
                    "Hola. Tu punto de donación tiene citas disponibles en los próximos días. Si quieres donar, "
                            + "reserva la tuya desde Yawar. Gracias por tu apoyo."),
            new CampaignTemplate(DEFAULT_ID, 1, "Necesidad urgente",
                    "Tu donación puede ayudar esta semana",
                    "Hola. En este momento necesitamos más donantes de sangre. Si puedes donar, reserva tu cita en el "
                            + "punto de donación que prefieras. Gracias por ser parte de Yawar."))
            .stream().sorted(Comparator.comparing(CampaignTemplate::id)).toList();

    private CampaignTemplates() {
    }

    /** The current version of each template, sorted by id. */
    public static List<CampaignTemplate> current() {
        return CURRENT;
    }

    /** The current version of the template with this exact id. */
    public static Optional<CampaignTemplate> find(String id) {
        return CURRENT.stream().filter(template -> template.id().equals(id)).findFirst();
    }
}
