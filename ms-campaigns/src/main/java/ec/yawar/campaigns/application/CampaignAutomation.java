package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.UnitOfWork;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** What happens to the campaigns without a person asking: drafts born from alerts, and the number that arrives. */
@Service
public class CampaignAutomation {

    /** What an alert did. */
    public enum Draft {
        CREATED, ALREADY_OPEN, WAITING
    }

    CampaignAutomation(CampaignStore store, Outbox outbox, UnitOfWork work, CampaignSettings settings, Clock clock) {
    }

    public Draft stockCritical(BloodType bloodType, UUID bankId, boolean demo) {
        return null;
    }

    public Draft shortagePredicted(BloodType bloodType, LocalDate week, boolean demo) {
        return null;
    }

    public void counted(UUID audienceId, int total) {
    }
}
