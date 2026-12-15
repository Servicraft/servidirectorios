package org.servicraft.servidirectorios.economy;

import org.servicraft.servidirectorios.database.DatabaseManager;

import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Runs on a billing worker. No connection is held during the external transfer. */
public final class Checkout {
    public enum Result { SUCCESS, STALE, DECLINED, FAILED, REVIEW }

    @FunctionalInterface
    public interface Payments {
        boolean transfer(Order order, boolean deposit) throws Exception;
    }

    private final DatabaseManager database;
    private final Payments payments;
    private final Logger logger;

    public Checkout(DatabaseManager database, Payments payments, Logger logger) {
        this.database = database;
        this.payments = payments;
        this.logger = logger;
    }

    public Result execute(Order order) throws SQLException {
        if (order.amount().signum() <= 0 || !database.reserve(order)) return Result.STALE;
        try {
            if (!payments.transfer(order, order.refund())) {
                database.cancel(order);
                return Result.DECLINED;
            }
            try {
                database.complete(order);
                return Result.SUCCESS;
            } catch (SQLException | RuntimeException failure) {
                // A lost commit acknowledgement is not proof the commit failed.
                if (!database.isPending(order)) return Result.SUCCESS;
                if (order.refund()) {
                    // The owner was already paid. Only retry the SQL deletion, never the deposit.
                    database.complete(order);
                    return Result.SUCCESS;
                }
                logger.log(Level.SEVERE, "Compensating failed purchase " + order.token(), failure);
                if (!payments.transfer(order, true)) throw new SQLException("Compensation declined", failure);
                database.cancel(order);
                return Result.FAILED;
            }
        } catch (Exception | LinkageError uncertain) {
            // Neither provider supports idempotency keys. Preserve the token for reconciliation.
            logger.log(Level.SEVERE, "Check pending_operations: token=" + order.token() + ", slot=" + order.index()
                    + ", owner=" + order.owner() + ", amount=" + order.amount() + ", credits=" + order.tariff().credits(), uncertain);
            return Result.REVIEW;
        }
    }
}
