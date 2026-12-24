package ec.yawar.notifications.domain.message;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class TextsTest {

    private static final LocalDate DAY = LocalDate.of(2027, 1, 8);
    private static final Visit VISIT = new Visit(DAY, Instant.parse("2027-01-08T14:30:00Z"),
            "Centro de Donación Norte", "Av. de la Prensa N45-12, Quito");
    private static final Visit ONLY_DATE = new Visit(DAY, null, null, null);
    private static final UUID REQUEST = UUID.fromString("7f0c1f4e-0f43-4b2c-9f0a-3f1f7a0d9a11");

    @Test
    void theBookingSaysWhenAndWhere() {
        assertThat(Texts.booked(VISIT)).isEqualTo(new Message(Kind.APPOINTMENT_BOOKED,
                "Tu cita para donar está confirmada", "Te esperamos el viernes 8 de enero de 2027 a las 09:30 en "
                        + "Centro de Donación Norte, Av. de la Prensa N45-12, Quito.", "/donor/appointments"));
    }

    @Test
    void theOtherTwoSayItToo() {
        assertThat(Texts.rescheduled(VISIT).body()).startsWith("Ahora te esperamos el viernes 8 de enero")
                .contains("09:30", "Centro de Donación Norte", "Av. de la Prensa");
        assertThat(Texts.reminder(VISIT).body()).contains("viernes 8 de enero", "09:30", "Centro de Donación Norte",
                "Av. de la Prensa");
    }

    /** The hour is the one of Ecuador, also when the date in UTC is already the next day. */
    @Test
    void theHourIsLocal() {
        Visit evening = new Visit(DAY, Instant.parse("2027-01-09T00:15:00Z"), null, null);

        assertThat(Texts.booked(evening).body()).isEqualTo("Te esperamos el viernes 8 de enero de 2027 a las 19:15.");
    }

    @Test
    void anOldEventGivesOnlyTheDate() {
        assertThat(Texts.booked(ONLY_DATE).body()).isEqualTo("Te esperamos el viernes 8 de enero de 2027.");
        assertThat(Texts.booked(new Visit(DAY, null, "Centro Norte", null)).body())
                .isEqualTo("Te esperamos el viernes 8 de enero de 2027 en Centro Norte.");
    }

    @Test
    void theClosedPointSaysWhichDay() {
        assertThat(Texts.pointClosed(DAY).body()).contains("viernes 8 de enero de 2027", "Puedes reservar otra");
        assertThat(Texts.pointClosed(DAY).kind()).isEqualTo(Kind.APPOINTMENT_CANCELLED);
    }

    @ParameterizedTest
    @CsvSource({"O_NEG,RBC,1,1 unidad de glóbulos rojos O-", "AB_POS,PLASMA,3,3 unidades de plasma AB+",
            "A_POS,PLATELETS,2,2 unidades de plaquetas A+", "B_NEG,WHOLE_BLOOD,2,2 unidades de sangre total B-",
            "NEW,THING,2,2 unidades de THING NEW"})
    void anOrderIsWrittenInWords(String type, String component, int quantity, String expected) {
        Message message = Texts.request(Kind.REQUEST_RESERVED, new Order(REQUEST, type, component, quantity));

        assertThat(message.body()).contains(expected);
        assertThat(message.link()).isEqualTo("/staff/requests/" + REQUEST);
    }

    @ParameterizedTest
    @EnumSource(names = "REQUEST_.*", mode = EnumSource.Mode.MATCH_ALL)
    void everyStepOfARequestHasItsText(Kind kind) {
        Message message = Texts.request(kind, new Order(REQUEST, "O_NEG", "RBC", 1));

        assertThat(message.kind()).isEqualTo(kind);
        assertThat(message.title()).isNotBlank();
        assertThat(message.body()).contains("glóbulos rojos O-").endsWith(".");
    }

    @Test
    void aBurstIsOneMessageWithALineForEachStock() {
        Message message = Texts.stockCritical(List.of(new StockAlert("O_NEG", "RBC", 2, 5),
                new StockAlert("A_POS", "PLATELETS", 0, 3)));

        assertThat(message.body().lines()).containsExactly("Estas existencias están por debajo del mínimo:",
                "• Glóbulos rojos O-: quedan 2, el mínimo es 5", "• Plaquetas A+: quedan 0, el mínimo es 3");
        assertThat(message.link()).isEqualTo("/staff/inventory");
    }

    /** Whoever looks at the phone of a donor learns nothing about their health. */
    @Test
    void noMessageToADonorIsClinical() {
        Stream.of(Texts.booked(VISIT), Texts.rescheduled(VISIT), Texts.reminder(VISIT), Texts.pointClosed(DAY),
                Texts.donationThanks(DAY), Texts.canDonateAgain()).forEach(m -> {
                    assertThat((m.title() + " " + m.body()).toLowerCase(Locale.ROOT)).doesNotContain("tipo de sangre",
                            "grupo", "resultado", "examen", "análisis", "enfermedad", "infección", "apto", "diferid",
                            "descart", "vih", "hepatitis", "sífilis", "chagas");
                    assertThat(m.link()).startsWith("/donor/");
                });
    }

    /** Somebody else may read it on the screen of the phone. */
    @Test
    void theRequestToContactTheBloodBankSaysNothingClinical() {
        Message message = Texts.contactBloodBank("Banco de Sangre, 02 000 0000");

        assertThat(message.title()).isEqualTo("Comunícate con el banco de sangre");
        assertThat(message.body()).isEqualTo(
                "Te pedimos que te comuniques con el banco de sangre. Banco de Sangre, 02 000 0000");
        assertThat(message.link()).isNull();
        assertThat((message.title() + " " + message.body()).toLowerCase(Locale.ROOT)).doesNotContain("enferm",
                "result", "prueba", "examen", "anális", "infecc", "virus", "vih", "hepatitis", "positiv", "diagn",
                "salud", "médic", "tratamiento", "urgen", "riesgo", "unidad", "donación");
    }
}
