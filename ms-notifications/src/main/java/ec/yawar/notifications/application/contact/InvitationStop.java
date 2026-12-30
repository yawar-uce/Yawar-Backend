package ec.yawar.notifications.application.contact;

import ec.yawar.notifications.application.RefusedException;
import ec.yawar.notifications.application.RefusedException.Refusal;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stops the invitations of campaigns for who holds the code of one of them, without signing in. Every invitation that
 * goes out carries its own code. It is about the invitations alone: the consent and the other messages stay.
 */
@Service
public class InvitationStop {

    static final Duration VALID = Duration.ofDays(90);
    private static final int CODE_BYTES = 32;

    private final StopCodeStore codes;
    private final StopAttempts attempts;
    private final OptOutStore optOuts;
    private final RecipientStore recipients;
    private final ContactStore contacts;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    InvitationStop(StopCodeStore codes, StopAttempts attempts, OptOutStore optOuts, RecipientStore recipients,
            ContactStore contacts, Clock clock) {
        this.codes = codes;
        this.attempts = attempts;
        this.optOuts = optOuts;
        this.recipients = recipients;
        this.contacts = contacts;
        this.clock = clock;
    }

    /** A code for the invitation that is about to go out. It lives in that message only: it is never logged. */
    @Transactional
    public String newCode(UUID donorId) {
        byte[] bytes = new byte[CODE_BYTES];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        codes.add(hash(code), donorId, clock.instant().plus(VALID));
        return code;
    }

    /**
     * Whatever the code is, the caller learns nothing: one that is used, expired or made up changes nothing and is not an
     * error. The settings of the donor get a new version, as when the donor turns the switch.
     *
     * @param address where the request comes from; the only thing that is known about who asks
     */
    @Transactional
    public void stop(String code, String address) {
        Instant now = clock.instant();
        Optional<Duration> wait = attempts.count(address, now);
        if (wait.isPresent()) {
            throw new RefusedException(Refusal.UNSUBSCRIBE_LIMIT, wait.get());
        }
        stop(code);
    }

    /**
     * Without counting who asks: for a chat of Telegram, where the bot answers what happened.
     *
     * @return whether the code was one that works; the invitations of its donor are off now
     */
    @Transactional
    public boolean stop(String code) {
        Instant now = clock.instant();
        Optional<Recipient> donor = codes.use(hash(code), now).map(recipients::lock).filter(r -> !r.erased());
        donor.filter(r -> optOuts.optOut(r.donorId(), now)).ifPresent(r -> contacts.save(contacts.find(r.donorId())));
        return donor.isPresent();
    }

    @Transactional
    public void purge() {
        codes.purge(clock.instant());
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
