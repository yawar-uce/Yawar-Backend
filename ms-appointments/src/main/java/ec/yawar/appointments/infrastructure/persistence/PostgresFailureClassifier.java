package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.port.out.TransactionFailureClassifier;
import java.sql.SQLException;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Reads the PostgreSQL SQLSTATE found anywhere in the cause chain of a failure. */
@Component
public class PostgresFailureClassifier implements TransactionFailureClassifier {

    private static final Set<String> RETRYABLE = Set.of("40001", "40P01"); // serialization failure, deadlock
    private static final String LOCK_NOT_AVAILABLE = "55P03"; // lock_timeout expired

    @Override
    public Kind classify(Throwable failure) {
        Kind found = Kind.OTHER;
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && RETRYABLE.contains(state)) {
                    return Kind.RETRYABLE;
                }
                if (LOCK_NOT_AVAILABLE.equals(state)) {
                    found = Kind.LOCK_TIMEOUT;
                }
            }
        }
        return found;
    }
}
