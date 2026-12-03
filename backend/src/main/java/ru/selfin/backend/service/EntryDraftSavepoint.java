
package ru.selfin.backend.service;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.hibernate.Session;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

@Component
@RequiredArgsConstructor
class EntryDraftSavepoint {
    private final EntityManager em;

    <T> T preview(Supplier<T> action) {
        em.flush();
        var session = em.unwrap(Session.class);
        var savepoint = session.doReturningWork(connection -> connection.setSavepoint());
        T result = action.get();
        em.flush();
        session.doWork(connection -> {
            connection.rollback(savepoint);
            connection.releaseSavepoint(savepoint);
        });
        // Hibernate cannot continue managing the objects rolled back by JDBC.
        em.clear();
        return result;
    }
}
