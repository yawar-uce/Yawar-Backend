package ec.yawar.notifications.domain.message;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The fixed texts, in Spanish. Those for donors hold no clinical data: the preview of a message is read by whoever looks
 * at the phone. A code this service does not know is written as it is: a new value of another service is not an error.
 */
public final class Texts {

    public static final ZoneId ECUADOR = ZoneId.of("America/Guayaquil");

    private static final Locale SPANISH = Locale.of("es", "EC");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy", SPANISH);
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm", SPANISH);
    private static final String APPOINTMENTS = "/donor/appointments";
    private static final String POINTS = "/donor/points";

    private Texts() {
    }

    public static Message booked(Visit visit) {
        return new Message(Kind.APPOINTMENT_BOOKED, "Tu cita para donar está confirmada",
                "Te esperamos " + whenAndWhere(visit), APPOINTMENTS);
    }

    public static Message rescheduled(Visit visit) {
        return new Message(Kind.APPOINTMENT_RESCHEDULED, "Tu cita para donar cambió",
                "Ahora te esperamos " + whenAndWhere(visit), APPOINTMENTS);
    }

    public static Message reminder(Visit visit) {
        return new Message(Kind.APPOINTMENT_REMINDER, "Recuerda tu cita para donar",
                "Te esperamos " + whenAndWhere(visit) + " Si no puedes ir, cancélala para que otra persona use el lugar.",
                APPOINTMENTS);
    }

    public static Message pointClosed(LocalDate date) {
        return new Message(Kind.APPOINTMENT_CANCELLED, "Tu cita para donar se canceló",
                "El punto de donación no atenderá el " + DAY.format(date)
                        + " y tuvimos que cancelar tu cita. Puedes reservar otra cuando quieras.", APPOINTMENTS);
    }

    public static Message donationThanks(LocalDate date) {
        return new Message(Kind.DONATION_THANKS, "Gracias por donar",
                "Registramos tu donación del " + DAY.format(date) + ". Gracias por ayudar a otras personas.",
                APPOINTMENTS);
    }

    /** Fixed, and without a reason: somebody else may read it on the screen of the phone (YAW-397). */
    public static Message contactBloodBank(String contact) {
        return new Message(Kind.CONTACT_BLOOD_BANK, "Comunícate con el banco de sangre",
                ("Te pedimos que te comuniques con el banco de sangre. " + contact).strip(), null);
    }

    public static Message canDonateAgain() {
        return new Message(Kind.CAN_DONATE_AGAIN, "Ya puedes volver a donar",
                "Ya pasó el tiempo de espera desde tu última donación. Reserva una cita cuando quieras.", APPOINTMENTS);
    }

    /**
     * An invitation of a campaign. The text is the one of a template of ms-campaigns, as it came: it names no blood
     * type and no campaign. The link is where a donor books.
     */
    public static Message invitation(String subject, String body) {
        return new Message(Kind.CAMPAIGN_INVITATION, subject, body, POINTS);
    }

    /** @param step one of the REQUEST_ kinds */
    public static Message request(Kind step, Order order) {
        String what = (order.quantity() == 1 ? "1 unidad" : order.quantity() + " unidades") + " de "
                + component(order.component()) + " " + bloodType(order.bloodType());
        String link = "/staff/requests/" + order.requestId();
        return switch (step) {
            case REQUEST_RESERVED -> new Message(step, "Solicitud reservada", "Reservamos " + what + ".", link);
            case REQUEST_DISPATCHED -> new Message(step, "Solicitud en camino", "Despachamos " + what + ".", link);
            case REQUEST_DELIVERED -> new Message(step, "Solicitud entregada",
                    "Se registró la entrega de " + what + ".", link);
            case REQUEST_REJECTED -> new Message(step, "Solicitud rechazada",
                    "No pudimos atender la solicitud de " + what + ".", link);
            case REQUEST_CANCELLED -> new Message(step, "Solicitud cancelada",
                    "Se canceló la solicitud de " + what + ".", link);
            case REQUEST_FAILED -> new Message(step, "Solicitud con un problema",
                    "No se pudo completar la solicitud de " + what + ".", link);
            default -> throw new IllegalArgumentException(step + " is not a step of a request");
        };
    }

    public static Message stockCritical(List<StockAlert> alerts) {
        return new Message(Kind.STOCK_CRITICAL, "Existencias por debajo del mínimo", alerts.stream()
                .map(a -> "\n• " + capitalized(component(a.component())) + " " + bloodType(a.bloodType()) + ": quedan "
                        + a.available() + ", el mínimo es " + a.minimum())
                .collect(Collectors.joining("", "Estas existencias están por debajo del mínimo:", "")),
                "/staff/inventory");
    }

    private static String whenAndWhere(Visit visit) {
        StringBuilder text = new StringBuilder("el ").append(DAY.format(visit.date()));
        if (visit.startsAt() != null) {
            text.append(" a las ").append(HOUR.format(visit.startsAt().atZone(ECUADOR)));
        }
        if (visit.pointName() != null) {
            text.append(" en ").append(visit.pointName());
            if (visit.pointAddress() != null) {
                text.append(", ").append(visit.pointAddress());
            }
        }
        return text.append('.').toString();
    }

    private static String component(String code) {
        return switch (code) {
            case "RBC" -> "glóbulos rojos";
            case "PLASMA" -> "plasma";
            case "PLATELETS" -> "plaquetas";
            case "WHOLE_BLOOD" -> "sangre total";
            default -> code;
        };
    }

    private static String bloodType(String code) {
        return code.replace("_POS", "+").replace("_NEG", "-");
    }

    private static String capitalized(String text) {
        return text.substring(0, 1).toUpperCase(SPANISH) + text.substring(1);
    }
}
