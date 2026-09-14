package io.forgetdm.cdc;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.OwnershipGuard;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** No source connections: lifecycle operations must share the in-process poll/checkpoint lock. */
class CdcLifecycleConcurrencyTest {
    @Test
    void disableWaitsForPollThenReadsAndPreservesItsCommittedCheckpoint() throws Exception {
        Fixture f = new Fixture();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch attempted = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        try {
            Future<CdcService.PollSummary> poll = executor.submit(() -> f.service.poll(10L));
            assertTrue(f.pollEntered.await(5, TimeUnit.SECONDS));
            Future<CdcService.Status> disable = executor.submit(() -> {
                attempted.countDown();
                try { return f.service.disable(10L); }
                finally { finished.countDown(); }
            });
            assertTrue(attempted.await(5, TimeUnit.SECONDS));
            assertFalse(finished.await(150, TimeUnit.MILLISECONDS));
            assertEquals(1, f.captureReads.get(), "Disable must not retain a capture read before the pending commit");
            verify(f.provider, never()).dropSlot(any(), any(CdcCaptureEntity.class));

            f.releasePoll.countDown();
            assertEquals("0/20", poll.get(5, TimeUnit.SECONDS).confirmedLsn());
            CdcService.Status disabled = disable.get(5, TimeUnit.SECONDS);

            assertEquals("INACTIVE", disabled.status());
            assertEquals("0/20", disabled.confirmedLsn());
            assertEquals("0/20", f.current.get().getConfirmedLsn());
            assertEquals("0/20", f.droppedAt.get());
            assertEquals(1, f.current.get().getRowsCaptured());
            assertEquals(0L, f.streamClosed.getCount(), "Lifecycle must wait until the poll stream is released");
        } finally {
            f.releasePoll.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void enableWaitsForPollAndReturnsFreshActiveCaptureWithoutRecreatingItsSlot() throws Exception {
        Fixture f = new Fixture();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch attempted = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        try {
            Future<CdcService.PollSummary> poll = executor.submit(() -> f.service.poll(10L));
            assertTrue(f.pollEntered.await(5, TimeUnit.SECONDS));
            Future<CdcService.Status> enable = executor.submit(() -> {
                attempted.countDown();
                try { return f.service.enable(10L, "public", List.of("public.accounts")); }
                finally { finished.countDown(); }
            });
            assertTrue(attempted.await(5, TimeUnit.SECONDS));
            assertFalse(finished.await(150, TimeUnit.MILLISECONDS));
            assertEquals(1, f.captureReads.get(), "Enable must re-read the capture after the pending poll releases its lock");

            f.releasePoll.countDown();
            assertEquals("0/20", poll.get(5, TimeUnit.SECONDS).confirmedLsn());
            CdcService.Status enabled = enable.get(5, TimeUnit.SECONDS);

            assertEquals("ACTIVE", enabled.status());
            assertEquals("0/20", enabled.confirmedLsn());
            assertEquals(1, enabled.rowsCaptured());
            verify(f.provider, never()).createSlot(any(), anyString(), any(CdcProvider.CaptureOptions.class));
            verify(f.captures, never()).save(any());
        } finally {
            f.releasePoll.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static final class Fixture {
        final CdcCaptureRepository captures = mock(CdcCaptureRepository.class);
        final CdcProvider provider = mock(CdcProvider.class);
        final AtomicReference<CdcCaptureEntity> current = new AtomicReference<>(capture("0/10", 0));
        final AtomicReference<String> droppedAt = new AtomicReference<>();
        final AtomicInteger captureReads = new AtomicInteger();
        final CountDownLatch pollEntered = new CountDownLatch(1);
        final CountDownLatch releasePoll = new CountDownLatch(1);
        final CountDownLatch streamClosed = new CountDownLatch(1);
        final CdcService service;

        Fixture() {
            DataSourceEntity source = new DataSourceEntity();
            source.setId(10L);
            source.setName("mock-source");
            DataSourceService sources = mock(DataSourceService.class);
            when(sources.get(10L)).thenReturn(source);
            when(provider.supports(source)).thenReturn(true);
            when(captures.findByDataSourceId(10L)).thenAnswer(invocation -> {
                captureReads.incrementAndGet();
                CdcCaptureEntity stored = current.get();
                CdcCaptureEntity detached = capture(stored.getConfirmedLsn(), stored.getRowsCaptured());
                detached.setStatus(stored.getStatus());
                return Optional.of(detached);
            });
            when(captures.save(any())).thenAnswer(invocation -> {
                CdcCaptureEntity saved = invocation.getArgument(0);
                current.set(saved);
                return saved;
            });
            when(provider.poll(eq(source), any(), anyInt(), anyLong())).thenAnswer(invocation -> {
                pollEntered.countDown();
                if (!releasePoll.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test did not release poll");
                return new CdcProvider.PollResult(List.of(), "0/20", true, () -> { }, streamClosed::countDown);
            });
            doAnswer(invocation -> {
                assertEquals(0L, streamClosed.getCount(), "A live poll must not have its replication slot dropped");
                CdcCaptureEntity fresh = invocation.getArgument(1);
                droppedAt.set(fresh.getConfirmedLsn());
                return null;
            }).when(provider).dropSlot(eq(source), any(CdcCaptureEntity.class));
            CdcBatchPersistence batches = mock(CdcBatchPersistence.class);
            when(batches.persist(any(), anyList(), eq("0/20"))).thenAnswer(invocation -> {
                current.set(capture("0/20", 1));
                return new CdcBatchPersistence.StoredBatch(1, 0, "0/20");
            });
            service = new CdcService(captures, mock(CdcChangeRepository.class), sources, List.of(provider),
                    mock(CdcIncrementalApplier.class), mock(OwnershipGuard.class), mock(AuditService.class),
                    new ObjectMapper(), batches);
        }

        private static CdcCaptureEntity capture(String checkpoint, long rows) {
            CdcCaptureEntity entity = new CdcCaptureEntity();
            entity.setId(1L);
            entity.setDataSourceId(10L);
            entity.setSlotName("test_slot");
            entity.setSchemaName("public");
            entity.setStatus("ACTIVE");
            entity.setConfirmedLsn(checkpoint);
            entity.setRowsCaptured(rows);
            return entity;
        }
    }
}
