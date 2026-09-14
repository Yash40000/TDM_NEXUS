package io.forgetdm.cdc;

import io.forgetdm.common.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Separate proxied transaction boundary: a successful return means commit finished, not just flush. */
@Service
public class CdcBatchPersistence {
    private final CdcCaptureRepository captures;
    private final CdcChangeRepository changes;

    public CdcBatchPersistence(CdcCaptureRepository captures, CdcChangeRepository changes) {
        this.captures = captures;
        this.changes = changes;
    }

    public record ExpectedCapture(Long id, String epoch, String position, String slot, String schema, String tables) {
        static ExpectedCapture of(CdcCaptureEntity capture) {
            return new ExpectedCapture(capture.getId(), capture.getCaptureEpoch(), capture.getConfirmedLsn(),
                    capture.getSlotName(), capture.getSchemaName(), capture.getTablesJson());
        }
    }
    public record StoredBatch(int inserted, int duplicates, String position) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public StoredBatch persist(ExpectedCapture expected, List<CdcChangeEntity> batch, String position) {
        requireTransaction();
        CdcCaptureEntity current = captures.findByIdForUpdate(expected.id())
                .orElseThrow(() -> ApiException.conflict("CDC capture no longer exists; no source acknowledgement was sent"));
        if (!"ACTIVE".equals(current.getStatus()) || !Objects.equals(current.getCaptureEpoch(), expected.epoch())
                || !Objects.equals(current.getConfirmedLsn(), expected.position())
                || !Objects.equals(current.getSlotName(), expected.slot())
                || !Objects.equals(current.getSchemaName(), expected.schema())
                || !Objects.equals(current.getTablesJson(), expected.tables())) {
            throw ApiException.conflict("CDC capture changed while polling. Discarding the stale batch without source acknowledgement; retry from the durable checkpoint.");
        }
        if (position == null || position.isBlank()) {
            throw ApiException.conflict("CDC provider did not return a complete durable checkpoint; no source acknowledgement was sent");
        }

        LinkedHashMap<String, CdcChangeEntity> distinct = new LinkedHashMap<>();
        for (CdcChangeEntity event : batch) {
            if (!Objects.equals(event.getCaptureId(), expected.id())) throw ApiException.bad("CDC event belongs to a different capture");
            String key = event.getSourceEventKey();
            if (key == null) continue;
            CdcChangeEntity prior = distinct.putIfAbsent(key, event);
            if (prior != null && !sameContent(prior, event)) {
                throw ApiException.conflict("CDC provider reused an event identity for different content; checkpoint retained");
            }
        }
        Set<String> existing = new HashSet<>();
        List<String> keys = new ArrayList<>(distinct.keySet());
        // Bound SQL parameter count, including complete source transactions larger than one poll budget.
        for (int offset = 0; offset < keys.size(); offset += 500) {
            for (CdcChangeEntity prior : changes.findExistingEvents(expected.id(), keys.subList(offset, Math.min(offset + 500, keys.size())))) {
                if (!sameContent(prior, distinct.get(prior.getSourceEventKey()))) {
                    throw ApiException.conflict("CDC replay identity differs from its durable event content; checkpoint retained for review");
                }
                existing.add(prior.getSourceEventKey());
            }
        }
        List<CdcChangeEntity> inserted = new ArrayList<>();
        // Preserve original transaction/event order, including legacy provider events without identities.
        Set<String> included = new HashSet<>();
        for (CdcChangeEntity event : batch) {
            String key = event.getSourceEventKey();
            if (key == null || !existing.contains(key) && included.add(key)) inserted.add(event);
        }
        if (!inserted.isEmpty()) changes.saveAll(inserted);
        current.setConfirmedLsn(position);
        current.setRowsCaptured(Math.addExact(current.getRowsCaptured(), inserted.size()));
        current.setLastPolledAt(Instant.now());
        current.setLastError(null);
        captures.save(current);
        changes.flush();
        captures.flush();
        return new StoredBatch(inserted.size(), batch.size() - inserted.size(), position);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(ExpectedCapture expected, String message) {
        requireTransaction();
        captures.findByIdForUpdate(expected.id()).filter(capture -> Objects.equals(capture.getCaptureEpoch(), expected.epoch()))
                .ifPresent(capture -> {
                    capture.setLastError(message == null ? "CDC polling failed" : message.substring(0, Math.min(message.length(), 1000)));
                    capture.setLastPolledAt(Instant.now());
                    captures.save(capture);
                });
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("CDC persistence requires its Spring-managed transaction boundary");
        }
    }

    private static boolean sameContent(CdcChangeEntity a, CdcChangeEntity b) {
        return b != null && Objects.equals(a.getTableName(), b.getTableName())
                && Objects.equals(a.getSchemaName(), b.getSchemaName()) && Objects.equals(a.getOp(), b.getOp())
                && Objects.equals(a.getLsn(), b.getLsn()) && Objects.equals(a.getXid(), b.getXid())
                && Objects.equals(a.getPkJson(), b.getPkJson()) && Objects.equals(a.getChangeJson(), b.getChangeJson());
    }
}
