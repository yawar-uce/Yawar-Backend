package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.inbox.Entry;
import ec.yawar.notifications.application.inbox.InboxStore;
import ec.yawar.notifications.domain.message.Audience;
import ec.yawar.notifications.domain.message.Kind;
import ec.yawar.notifications.domain.message.Message;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcInboxStore implements InboxStore {

    private static final String MINE = """
             FROM notification n LEFT JOIN notification_read r ON r.notification_id = n.id AND r.user_id = :user
            WHERE n.audiences && CAST(:audiences AS text[]) AND (NOT :unread OR r.read_at IS NULL)
            """;

    private final JdbcClient jdbc;

    JdbcInboxStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Entry> page(String userId, Set<Audience> audiences, boolean onlyUnread, int page, int size) {
        return jdbc.sql("SELECT n.*, r.read_at" + MINE + "ORDER BY n.created_at DESC, n.id LIMIT :size OFFSET :offset")
                .param("user", userId).param("audiences", keys(audiences)).param("unread", onlyUnread)
                .param("size", size).param("offset", (long) page * size).query(JdbcInboxStore::entry).list();
    }

    @Override
    public Optional<Entry> find(UUID message, String userId, Set<Audience> audiences) {
        return jdbc.sql("SELECT n.*, r.read_at" + MINE + "AND n.id = :id").param("id", message).param("user", userId)
                .param("audiences", keys(audiences)).param("unread", false).query(JdbcInboxStore::entry).optional();
    }

    @Override
    public long count(String userId, Set<Audience> audiences, boolean onlyUnread) {
        return jdbc.sql("SELECT count(*)" + MINE).param("user", userId).param("audiences", keys(audiences))
                .param("unread", onlyUnread).query(Long.class).single();
    }

    @Override
    public boolean read(UUID message, String userId, Set<Audience> audiences, Instant now) {
        boolean mine = jdbc.sql("SELECT EXISTS (SELECT 1 FROM notification WHERE id = :id "
                        + "AND audiences && CAST(:audiences AS text[]))")
                .param("id", message).param("audiences", keys(audiences)).query(Boolean.class).single();
        if (mine) {
            jdbc.sql("INSERT INTO notification_read (notification_id, user_id, read_at) "
                            + "SELECT id, :user, :now FROM notification WHERE id = :id ON CONFLICT DO NOTHING")
                    .param("id", message).param("user", userId).param("now", now.atOffset(ZoneOffset.UTC)).update();
        }
        return mine;
    }

    @Override
    public void readAll(String userId, Set<Audience> audiences, Instant now) {
        jdbc.sql("INSERT INTO notification_read (notification_id, user_id, read_at) SELECT n.id, :user, :now" + MINE
                        + "ON CONFLICT DO NOTHING")
                .param("user", userId).param("audiences", keys(audiences)).param("unread", true)
                .param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    private static String[] keys(Set<Audience> audiences) {
        return audiences.stream().map(Audience::key).toArray(String[]::new);
    }

    private static Entry entry(ResultSet rs, int row) throws SQLException {
        OffsetDateTime readAt = rs.getObject("read_at", OffsetDateTime.class);
        return new Entry(rs.getObject("id", UUID.class),
                new Message(Kind.valueOf(rs.getString("kind")), rs.getString("title"), rs.getString("body"),
                        rs.getString("link")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                readAt == null ? null : readAt.toInstant());
    }
}
