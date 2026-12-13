package ru.selfin.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ru.selfin.backend.model.EntryDraft;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Component
class EntryDraftStore {
    private final JdbcTemplate jdbc;
    private final EntityManager em;
    private final ObjectMapper json;

    EntryDraftStore(DataSource applicationDataSource, EntityManager em, ObjectMapper json) {
        // Use the same connection as JPA, including in tests with a separate maintenance JdbcTemplate.
        this.jdbc = new JdbcTemplate(applicationDataSource);
        this.em = em;
        this.json = json;
    }

    JdbcTemplate jdbc() { return jdbc; }

    record Draft(UUID id, UUID canonicalId, String hash, Instant expires, String status,
                 JsonNode snapshot, JsonNode receipt, JsonNode undos) {}

    Draft attempt(UUID attempt) {
        return em.createQuery("from EntryDraft where attempt = :attempt", EntryDraft.class)
                .setParameter("attempt", attempt).getResultList().stream().findFirst().map(this::read).orElse(null);
    }

    Draft byId(UUID id) {
        return id == null ? null : readCanonical(em.find(EntryDraft.class, id));
    }

    Draft lock(UUID id) {
        return readCanonical(em.find(EntryDraft.class, id, LockModeType.PESSIMISTIC_WRITE));
    }

    UUID byRef(UUID ref) {
        return jdbc.query("SELECT id FROM entry_drafts WHERE user_id = ? AND ? = ANY(refs)",
                (rs, n) -> rs.getObject(1, UUID.class), OwnerContext.get(), ref)
                .stream().findFirst().orElse(null);
    }

    List<Draft> recent(String hash, Instant since, Instant now) {
        return em.createQuery("""
                from EntryDraft
                where requestHash = :hash and canonicalId is null
                  and status in ('prepared', 'clarify', 'nothing_to_save')
                  and createdAt > :since and expiresAt > :now
                order by createdAt desc
                """, EntryDraft.class)
                .setParameter("hash", hash).setParameter("since", since).setParameter("now", now)
                .setMaxResults(1).getResultList().stream().map(this::read).toList();
    }

    void insert(UUID id, UUID attempt, String hash, UUID canonicalId, Instant now, Instant expires,
                String status, JsonNode snapshot) {
        var entry = new EntryDraft();
        entry.setId(id);
        entry.setAttempt(attempt);
        entry.setRequestHash(hash);
        entry.setCanonicalId(canonicalId);
        entry.setCreatedAt(now.truncatedTo(ChronoUnit.MICROS));
        entry.setExpiresAt(expires.truncatedTo(ChronoUnit.MICROS));
        entry.setStatus(status);
        entry.setSnapshot(snapshot == null ? null : snapshot.toString());
        em.persist(entry);
        em.flush();
    }

    void finish(UUID id, String status) {
        var draft = em.find(EntryDraft.class, id);
        draft.setStatus(status);
        draft.setSnapshot(null);
    }

    void save(UUID id, Instant expires, JsonNode receipt, List<UUID> refs) {
        var draft = em.find(EntryDraft.class, id);
        draft.setStatus("saved");
        draft.setExpiresAt(expires.truncatedTo(ChronoUnit.MICROS));
        draft.setReceipt(receipt.toString());
        draft.setSnapshot(null);
        draft.setUndoReceipts("{}");
        draft.setRefs(refs.toArray(UUID[]::new));
        em.flush();
    }

    void saveUndos(UUID id, JsonNode receipts) {
        em.find(EntryDraft.class, id).setUndoReceipts(receipts.toString());
        em.flush();
    }

    private Draft readCanonical(EntryDraft entry) {
        return entry == null || entry.getCanonicalId() != null ? null : read(entry);
    }

    private Draft read(EntryDraft entry) {
        return new Draft(entry.getId(), entry.getCanonicalId(), entry.getRequestHash(), entry.getExpiresAt(),
                entry.getStatus(), readJson(entry.getSnapshot()), readJson(entry.getReceipt()), readJson(entry.getUndoReceipts()));
    }

    private JsonNode readJson(String value) {
        try {
            return value == null ? null : json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored entry draft", e);
        }
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
