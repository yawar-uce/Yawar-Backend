package ec.yawar.campaigns.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The invitations are fixed texts: generic, without a blood type, without clinical data, without a mention of patients
 * and without pressure. This test walks every template; a new one has to pass it too.
 */
class CampaignTemplatesTest {

    /** Words and phrases no invitation may hold, compared without accents and in lower case. */
    private static final List<String> FORBIDDEN = List.of(
            // blood type and clinical data
            "tipo de sangre", "grupo sanguineo", "tipo sanguineo", "factor rh", "rh+", "rh-", "positivo", "negativo",
            "hemoglobina", "diagnostico", "enfermedad", "examen", "resultado", "historia clinica", "tu sangre es",
            // patients
            "paciente", "enfermo", "herido", "accidente", "cirugia", "operacion", "nino", "bebe", "madre",
            // pressure
            "urgente", "urgencia", "emergencia", "vida o muerte", "morir", "muere", "muerte", "salvar", "salva",
            "depende de ti", "ultima oportunidad", "debes", "tienes que", "obligacion", "obligatorio", "ahora mismo",
            "inmediatamente", "no nos falles", "sin ti", "critico", "critica", "escasez",
            // personal
            "sabemos que", "segun tus datos", "tu ultima donacion");

    /** A blood type as it is written: O+, AB-, A positivo, "O neg". */
    private static final Pattern BLOOD_TYPE = Pattern.compile("(?<![a-z])(ab|a|b|o)\\s?(\\+|-|pos|neg)");

    @Test
    void theCatalogueHoldsTheTemplateOfTheContract() {
        assertThat(CampaignTemplates.current()).extracting(CampaignTemplate::id).contains("URGENT_NEED");
        assertThat(CampaignTemplates.find("URGENT_NEED")).hasValueSatisfying(template -> {
            assertThat(template.version()).isEqualTo(1);
            assertThat(template.name()).isEqualTo("Necesidad urgente");
            assertThat(template.subject()).isEqualTo("Tu donación puede ayudar esta semana");
            assertThat(template.body()).isEqualTo("Hola. En este momento necesitamos más donantes de sangre. Si puedes "
                    + "donar, reserva tu cita en el punto de donación que prefieras. Gracias por ser parte de Yawar.");
        });
    }

    @Test
    void theCurrentTemplatesAreSortedByIdAndEachIdAppearsOnce() {
        List<String> ids = CampaignTemplates.current().stream().map(CampaignTemplate::id).toList();

        assertThat(ids).hasSizeGreaterThanOrEqualTo(3).isSorted().doesNotHaveDuplicates();
        assertThat(ids).allSatisfy(id -> assertThat(id).matches("[A-Z][A-Z_]{2,39}"));
    }

    @Test
    void everyTemplateIsVersionedAndHasAShortSubjectAndABodyInPlainText() {
        assertThat(CampaignTemplates.current()).isNotEmpty().allSatisfy(template -> {
            assertThat(template.version()).as(template.id()).isPositive();
            assertThat(template.name()).as(template.id()).isNotBlank();
            assertThat(template.subject()).as(template.id()).isNotBlank().hasSizeLessThanOrEqualTo(60);
            assertThat(template.body()).as(template.id()).isNotBlank().hasSizeLessThanOrEqualTo(400)
                    .doesNotContain("<", ">", "{", "}", "%s", "http", "*", "_", "\n");
        });
    }

    @Test
    void noTemplateNamesABloodTypeAPatientOrPressesTheDonor() {
        assertThat(CampaignTemplates.current()).isNotEmpty().allSatisfy(template -> {
            String text = plain(template.subject() + " \n " + template.body());
            assertThat(FORBIDDEN).as(template.id()).noneMatch(text::contains);
            assertThat(BLOOD_TYPE.matcher(text).find()).as("%s names a blood type", template.id()).isFalse();
            assertThat(text).as(template.id()).doesNotContain("!");
        });
    }

    @Test
    void theCheckItselfCatchesWhatItMust() {
        assertThat(FORBIDDEN).anyMatch(plain("Un PACIENTE te necesita")::contains);
        assertThat(FORBIDDEN).anyMatch(plain("Es una situación crítica")::contains);
        assertThat(BLOOD_TYPE.matcher(plain("Buscamos donantes O+")).find()).isTrue();
        assertThat(BLOOD_TYPE.matcher(plain("Buscamos donantes AB neg")).find()).isTrue();
        assertThat(BLOOD_TYPE.matcher(plain("reserva tu cita en el punto")).find()).isFalse();
    }

    @Test
    void anUnknownTemplateIsNotFound() {
        assertThat(CampaignTemplates.find("FREE_TEXT")).isEmpty();
        assertThat(CampaignTemplates.find(null)).isEmpty();
        assertThat(CampaignTemplates.find("urgent_need")).isEmpty();
        // And a known one is, so the three lines above say something.
        assertThat(CampaignTemplates.find("URGENT_NEED")).isPresent();
    }

    private static String plain(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
