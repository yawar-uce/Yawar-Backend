package ec.yawar.campaigns.infrastructure.persistence;

import com.mongodb.MongoException;
import ec.yawar.campaigns.application.ConcurrentChangeException;
import ec.yawar.campaigns.application.port.UnitOfWork;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A MongoDB transaction. When two transactions write the same document, or the same key of a unique index, MongoDB
 * aborts one of them at once instead of making it wait: that one is told here as a {@link ConcurrentChangeException}.
 * Inside a transaction that is already open (a consumer) the work joins it.
 */
@Component
class MongoUnitOfWork implements UnitOfWork {

    private static final int WRITE_CONFLICT = 112;

    private final TransactionTemplate transaction;

    MongoUnitOfWork(PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public <T> T run(Supplier<T> work) {
        try {
            return transaction.execute(status -> work.get());
        } catch (RuntimeException e) {
            if (lostToAnotherWriter(e)) {
                throw new ConcurrentChangeException(e);
            }
            throw e;
        }
    }

    private static boolean lostToAnotherWriter(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof MongoException mongo && (mongo.getCode() == WRITE_CONFLICT
                    || mongo.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL))) {
                return true;
            }
            if (cause.getCause() == cause) {
                return false;
            }
        }
        return false;
    }
}
