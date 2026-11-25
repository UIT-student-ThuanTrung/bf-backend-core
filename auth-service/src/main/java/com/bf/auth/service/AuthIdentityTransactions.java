package com.bf.auth.service;

import com.bf.auth.exception.IdentityOperationException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

@Component
public class AuthIdentityTransactions {
    private final TransactionTemplate transactions;

    public AuthIdentityTransactions(PlatformTransactionManager manager) {
        transactions = new TransactionTemplate(manager);
    }

    public <T> T required(Supplier<T> operation) {
        try {
            // Return to the HTTP caller only after the physical commit succeeds.
            return transactions.execute(status -> operation.get());
        } catch (DataIntegrityViolationException conflict) {
            throw new IdentityOperationException(409, "IDENTITY_WRITE_CONFLICT");
        } catch (DataAccessException | TransactionException failure) {
            // SQL exception details can contain parameter values. Do not expose or log them here.
            throw new IdentityOperationException(503, "IDENTITY_DEPENDENCY_UNAVAILABLE");
        }
    }
}
