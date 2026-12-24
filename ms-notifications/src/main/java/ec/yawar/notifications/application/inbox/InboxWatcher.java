package ec.yawar.notifications.application.inbox;

/** Port to who shows the inboxes while they change. It is told of the changes of every replica. */
public interface InboxWatcher {

    void changed(InboxChange change);
}
