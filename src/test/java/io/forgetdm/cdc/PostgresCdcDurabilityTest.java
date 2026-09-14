package io.forgetdm.cdc;

import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.postgresql.replication.LogSequenceNumber;
import org.postgresql.replication.PGReplicationStream;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Simulated wire protocol only; never opens a source database or replication slot. */
class PostgresCdcDurabilityTest {
    @Test
    void completeTransactionIsReturnedWithoutAckAndOnlyExplicitAckAdvancesCommitBoundary() throws Exception {
        Harness h = new Harness("0/10", List.of("BEGIN 7", insert(1), insert(2), "COMMIT 7"),
                List.of("0/11", "0/12", "0/12", "0/20"));
        CdcProvider.PollResult result = h.poll();
        assertEquals(2, result.changes().size(), "Row budget must not split a transaction");
        assertEquals("0/20", result.confirmedLsn());
        assertEquals("0/12:7:1", result.changes().get(0).eventKey);
        assertEquals("0/12:7:2", result.changes().get(1).eventKey);
        verify(h.stream, never()).setFlushedLSN(any());
        verify(h.stream, never()).setAppliedLSN(any());
        verify(h.stream, never()).close();
        result.acknowledge();
        result.acknowledge();
        verify(h.stream).setAppliedLSN(LogSequenceNumber.valueOf("0/20"));
        verify(h.stream).setFlushedLSN(LogSequenceNumber.valueOf("0/20"));
        verify(h.stream).forceUpdateStatus();
        result.close();
        result.close();
        verify(h.stream).close();
        verify(h.replication).close();
        assertThrows(IllegalStateException.class, result::acknowledge);
    }

    @Test
    void closingUnpersistedResultNeverAcknowledges() throws Exception {
        Harness h = new Harness("0/10", List.of("BEGIN 7", insert(1), "COMMIT 7"),
                List.of("0/11", "0/12", "0/20"));
        try (CdcProvider.PollResult ignored = h.poll()) { }
        verify(h.stream, never()).setFlushedLSN(any());
        verify(h.stream, never()).forceUpdateStatus();
        verify(h.replication).close();
    }

    @Test
    void disconnectMidTransactionClosesResourcesWithoutAckOrPartialBatch() throws Exception {
        Harness h = new Harness("0/10", List.of("BEGIN 7", insert(1)), List.of("0/11", "0/12"));
        assertThrows(ApiException.class, h::poll);
        verify(h.stream, never()).setFlushedLSN(any());
        verify(h.stream).close();
        verify(h.replication).close();
    }

    @Test
    void reconnectDiscardsOnlyAlreadyDurableCompleteTransaction() throws Exception {
        Harness h = new Harness("0/20", List.of("BEGIN 7", insert(1), "COMMIT 7", "BEGIN 8", insert(2), "COMMIT 8"),
                List.of("0/11", "0/12", "0/20", "0/21", "0/22", "0/30"));
        try (CdcProvider.PollResult result = h.poll()) {
            assertEquals(1, result.changes().size());
            assertEquals("2", result.changes().get(0).pk.get("id"));
            assertEquals("0/22:8:1", result.changes().get(0).eventKey);
            assertEquals("0/30", result.confirmedLsn());
        }
        verify(h.stream, never()).setFlushedLSN(any());
    }

    @Test
    void unsupportedTruncateRetainsSourceHistory() throws Exception {
        Harness h = new Harness("0/10", List.of("BEGIN 7", "table public.accounts: TRUNCATE: restart_seqs", "COMMIT 7"),
                List.of("0/11", "0/12", "0/20"));
        assertTrue(assertThrows(ApiException.class, h::poll).getMessage().contains("Unsupported"));
        verify(h.stream, never()).setFlushedLSN(any());
        verify(h.replication).close();
    }

    @Test
    void primaryKeyChangingUpdateFailsBeforeAckButUnchangedOldKeyIsSupported() throws Exception {
        Harness changed = new Harness("0/10", List.of("BEGIN 7",
                "table public.accounts: UPDATE: old-key: id[integer]:1 new-tuple: id[integer]:2 status[text]:'OPEN'", "COMMIT 7"),
                List.of("0/11", "0/12", "0/20"));
        assertTrue(assertThrows(ApiException.class, changed::poll).getMessage().contains("Primary-key-changing"));
        verify(changed.stream, never()).setFlushedLSN(any());

        Harness unchanged = new Harness("0/10", List.of("BEGIN 7",
                "table public.accounts: UPDATE: old-key: id[integer]:1 new-tuple: id[integer]:1 status[text]:'OPEN'", "COMMIT 7"),
                List.of("0/11", "0/12", "0/20"));
        try (CdcProvider.PollResult result = unchanged.poll()) {
            assertEquals("1", result.changes().get(0).pk.get("id"));
            assertEquals("OPEN", result.changes().get(0).values.get("status"));
        }
    }

    @Test
    void invalidCheckpointFailsClosedWithoutStartingStream() throws Exception {
        Harness h = new Harness("not-an-lsn", List.of(), List.of());
        assertTrue(assertThrows(ApiException.class, h::poll).getMessage().contains("checkpoint"));
        verifyNoInteractions(h.stream);
        verify(h.replication, never()).close();
    }

    @Test
    void legacyThreeArgumentResultRetainsSourceCompatibility() {
        try (CdcProvider.PollResult result = new CdcProvider.PollResult(List.of(), "42", true)) {
            assertEquals("42", result.confirmedLsn());
            assertTrue(result.reachedEnd());
            assertDoesNotThrow(result::acknowledge);
        }
    }

    @Test
    void oversizedTransactionFailsWithoutPartialAcknowledgement() throws Exception {
        Harness h = new Harness("0/10", List.of("BEGIN 7", insert(1), insert(2), insert(3), "COMMIT 7"),
                List.of("0/11", "0/12", "0/13", "0/14", "0/20"));
        h.rowLimit = 2;
        assertTrue(assertThrows(ApiException.class, h::poll).getMessage().contains("safety limit"));
        verify(h.stream, never()).setFlushedLSN(any());
        verify(h.replication).close();
    }

    @Test
    void missingCommitCannotHoldCaptureForever() throws Exception {
        Harness h = new Harness("0/10", List.of("BEGIN 7", insert(1)), List.of("0/11", "0/12"));
        h.clockStep = 61_000;
        assertTrue(assertThrows(ApiException.class, h::poll).getMessage().contains("safety window"));
        verify(h.stream, never()).setFlushedLSN(any());
        verify(h.replication).close();
    }

    @Test
    void oversizedPayloadFailsBeforeDecodeOrAcknowledgement() throws Exception {
        Harness h = new Harness("0/10", List.of("BEGIN 7", insert(1)), List.of("0/11", "0/12"));
        h.byteLimit = 20;
        assertTrue(assertThrows(ApiException.class, h::poll).getMessage().contains("16 MiB"));
        verify(h.stream, never()).setFlushedLSN(any());
    }

    @Test
    void advancedServerSlotCannotSilentlySkipMissingLocalHistory() throws Exception {
        Harness h = new Harness("0/10", List.of(), List.of());
        h.slotPosition = "0/20";
        assertTrue(assertThrows(ApiException.class, h::poll).getMessage().contains("History may be missing"));
        verifyNoInteractions(h.stream);
    }

    @Test
    void missingOrWrongDatabaseSlotCannotStartCapture() throws Exception {
        Harness missing = new Harness("0/10", List.of(), List.of());
        missing.slotExists = false;
        assertTrue(assertThrows(ApiException.class, missing::poll).getMessage().contains("slot is missing"));
        verifyNoInteractions(missing.stream);
        Harness wrong = new Harness("0/10", List.of(), List.of());
        wrong.sameDatabase = false;
        assertTrue(assertThrows(ApiException.class, wrong::poll).getMessage().contains("plugin/database"));
        verifyNoInteractions(wrong.stream);
    }

    @Test
    void tupleMarkerInQuotedSourceTextIsPreservedAsData() {
        CdcProvider.DecodedChange insert = PostgresCdcProvider.parseChangeLine(
                "table public.accounts: INSERT: id[integer]:5 note[text]:'new-tuple: abc'");
        assertEquals("5", insert.values.get("id"));
        assertEquals("new-tuple: abc", insert.values.get("note"));
        CdcProvider.DecodedChange update = PostgresCdcProvider.parseChangeLine(
                "table public.accounts: UPDATE: id[integer]:5 note[text]:'before new-tuple: abc'");
        assertEquals("5", update.values.get("id"));
        assertEquals("before new-tuple: abc", update.values.get("note"));
    }

    private static String insert(int id) {
        return "table public.accounts: INSERT: id[integer]:" + id + " status[text]:'FAILED'";
    }

    private static final class Harness {
        final Connection replication = mock(Connection.class);
        final PGReplicationStream stream = mock(PGReplicationStream.class);
        final DataSourceEntity source = new DataSourceEntity();
        final CdcCaptureEntity capture = new CdcCaptureEntity();
        final PostgresCdcProvider provider;
        int rowLimit = 100_000;
        long byteLimit = 16L * 1024 * 1024;
        long clockStep = 0;
        long clock = 0;
        String slotPosition;
        boolean slotExists = true;
        boolean sameDatabase = true;

        Harness(String checkpoint, List<String> messages, List<String> positions) throws Exception {
            capture.setSlotName("test_slot");
            capture.setConfirmedLsn(checkpoint);
            slotPosition = checkpoint;
            PGConnection pg = mock(PGConnection.class, RETURNS_DEEP_STUBS);
            when(replication.unwrap(PGConnection.class)).thenReturn(pg);
            var builder = pg.getReplicationAPI().replicationStream().logical()
                    .withSlotName("test_slot").withSlotOption("include-xids", true)
                    .withSlotOption("skip-empty-xacts", true).withAutomaticFlush(false)
                    .withStatusInterval(10, TimeUnit.SECONDS);
            if (checkpoint.startsWith("0/")) when(builder.withStartPosition(LogSequenceNumber.valueOf(checkpoint)).start()).thenReturn(stream);
            else when(builder.start()).thenReturn(stream);
            AtomicInteger index = new AtomicInteger();
            when(stream.readPending()).thenAnswer(invocation -> {
                int next = index.getAndIncrement();
                if (next >= messages.size()) throw new SQLException("simulated connection loss");
                // Include trailing backing-buffer bytes to prove only position/limit are decoded.
                byte[] bytes = (messages.get(next) + "NOT_PART_OF_MESSAGE").getBytes(StandardCharsets.UTF_8);
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                buffer.limit(messages.get(next).getBytes(StandardCharsets.UTF_8).length);
                return buffer;
            });
            when(stream.getLastReceiveLSN()).thenAnswer(invocation -> LogSequenceNumber.valueOf(positions.get(index.get() - 1)));
            Connection normal = mock(Connection.class);
            PreparedStatement query = mock(PreparedStatement.class);
            when(normal.prepareStatement(anyString())).thenReturn(query);
            when(query.executeQuery()).thenAnswer(invocation -> {
                ResultSet result = mock(ResultSet.class);
                when(result.next()).thenReturn(true, false);
                when(result.getString(1)).thenReturn("id");
                return result;
            });
            PreparedStatement slotQuery = mock(PreparedStatement.class);
            when(normal.prepareStatement(startsWith("SELECT plugin,"))).thenReturn(slotQuery);
            when(slotQuery.executeQuery()).thenAnswer(invocation -> {
                ResultSet result = mock(ResultSet.class);
                when(result.next()).thenReturn(slotExists, false);
                when(result.getString(1)).thenReturn("test_decoding");
                when(result.getBoolean(2)).thenReturn(sameDatabase);
                when(result.getString(3)).thenReturn(slotPosition);
                return result;
            });
            provider = new PostgresCdcProvider() {
                @Override Connection openReplication(DataSourceEntity ds) { return replication; }
                @Override Connection openNormal(DataSourceEntity ds) { return normal; }
                @Override int maximumTransactionChanges() { return rowLimit; }
                @Override long maximumTransactionBytes() { return byteLimit; }
                @Override long monotonicMillis() { clock += clockStep; return clock; }
            };
        }

        CdcProvider.PollResult poll() { return provider.poll(source, capture, 1, 1000); }
    }
}
