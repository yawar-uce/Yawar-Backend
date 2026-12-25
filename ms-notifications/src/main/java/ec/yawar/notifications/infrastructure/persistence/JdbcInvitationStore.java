package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.invitation.InvitationOutcome;
import ec.yawar.notifications.application.invitation.InvitationStore;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcInvitationStore implements InvitationStore {

    private final JdbcClient jdbc;

    JdbcInvitationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean add(UUID invitationId, Origin origin, Instant now) {
        return jdbc.sql("""
                INSERT INTO invitation (invitation_id, command_id, correlation_id, received_at)
                VALUES (:id, :command, :correlation, :now) ON CONFLICT (invitation_id) DO NOTHING""")
                .param("id", invitationId).param("command", origin.commandId())
                .param("correlation", origin.correlationId()).param("now", now.atOffset(ZoneOffset.UTC)).update() == 1;
    }

    @Override
    public Optional<Origin> end(UUID invitationId, InvitationOutcome outcome, Instant now) {
        return jdbc.sql("""
                UPDATE invitation SET outcome = :outcome, ended_at = :now
                 WHERE invitation_id = :id AND outcome IS NULL RETURNING command_id, correlation_id""")
                .param("id", invitationId).param("outcome", outcome.name()).param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new Origin(rs.getObject("command_id", UUID.class), rs.getString("correlation_id")))
                .optional();
    }
}
