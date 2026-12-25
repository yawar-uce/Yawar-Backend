package ec.yawar.campaigns.application;

import org.springframework.stereotype.Service;

/** Erases what links a donor to a campaign that ended long ago. Nothing yet. */
@Service
public class ContactErasure {

    /**
     * @param campaigns   campaigns whose contacts were erased in this run
     * @param invitations invitations that lost the key of their donor
     */
    public record Result(int campaigns, int invitations) {
    }

    public Result run() {
        return new Result(0, 0);
    }
}
