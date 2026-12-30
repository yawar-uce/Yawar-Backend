package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.port.Appointments;
import ec.yawar.campaigns.application.port.Appointments.Followed;
import ec.yawar.campaigns.domain.AppointmentTrack;
import java.util.ArrayList;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The order the documents of {@code appointments} are stored in says nothing of the order their events arrived in
 * (YAW-430): the collection is clustered by its id, a keyed hash.
 */
class AppointmentStorageIT extends AbstractCampaignsIT {

    @Autowired Appointments appointments;

    @Test
    void theNaturalOrderIsTheOrderOfTheIdsNotTheOrderOfInsertion() {
        List<String> inserted = List.of("c3", "a1", "d4", "b2");

        inserted.forEach(key -> appointments.save(new Followed(AppointmentTrack.unknown(key).booked(0), null,
                "donor", null)));

        List<String> stored = mongo.getCollection("appointments").find().sort(new Document("$natural", 1))
                .map(document -> document.getString("_id")).into(new ArrayList<>());
        assertThat(stored).containsExactly("a1", "b2", "c3", "d4");
    }
}
