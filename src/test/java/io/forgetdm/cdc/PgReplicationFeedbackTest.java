package io.forgetdm.cdc;

import org.junit.jupiter.api.Test;
import org.postgresql.copy.CopyDual;
import org.postgresql.core.v3.replication.V3PGReplicationStream;
import org.postgresql.replication.LogSequenceNumber;
import org.postgresql.replication.ReplicationType;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercises the pinned JDBC driver's real feedback implementation, not a mocked replication stream. */
class PgReplicationFeedbackTest {
    @Test
    void keepaliveBeforeAnyDataNeverFlushesUnpersistedWalWhenAutomaticFlushIsDisabled() throws Exception {
        Fixture f = new Fixture(false);
        when(f.copy.readFromCopy(false)).thenReturn(keepalive(0x30), (byte[]) null);

        assertNull(f.stream.readPending());

        Feedback reply = f.lastReply();
        assertEquals(0x30, reply.received());
        assertEquals(0, reply.flushed(), "Server receive position is not application durability");
        assertEquals(0, reply.applied());
        assertEquals(LogSequenceNumber.INVALID_LSN, f.stream.getLastFlushedLSN());
    }

    @Test
    void decodedDataAndKeepaliveDoNotAcknowledgeBeforeApplicationCommit() throws Exception {
        Fixture f = new Fixture(false);
        when(f.copy.readFromCopy(false)).thenReturn(xlog(0x20, 0x60, "COMMIT 42"), keepalive(0x60), (byte[]) null);

        assertEquals("COMMIT 42", StandardCharsets.UTF_8.decode(f.stream.readPending()).toString());
        assertEquals(LogSequenceNumber.valueOf(0x20), f.stream.getLastReceiveLSN(),
                "Logical XLogData exposes its message LSN, not the server's later WAL end");
        assertNull(f.stream.readPending());

        assertEquals(0, f.lastReply().flushed());
        assertEquals(0, f.lastReply().applied());
    }

    @Test
    void manualDurableBoundaryIsNotAdvancedByLaterKeepalive() throws Exception {
        Fixture f = new Fixture(false);
        when(f.copy.readFromCopy(false)).thenReturn(xlog(0x20, 0x30, "COMMIT 42"), keepalive(0x80), (byte[]) null);
        assertNotNull(f.stream.readPending());

        // These calls model the provider acknowledgement AFTER its persistence collaborator commits.
        f.stream.setAppliedLSN(LogSequenceNumber.valueOf(0x20));
        f.stream.setFlushedLSN(LogSequenceNumber.valueOf(0x20));
        f.stream.forceUpdateStatus();
        assertEquals(0x20, f.lastReply().flushed());
        assertNull(f.stream.readPending());

        assertEquals(0x80, f.lastReply().received());
        assertEquals(0x20, f.lastReply().flushed(), "Keepalive must not outrun the saved complete-commit boundary");
        assertEquals(0x20, f.lastReply().applied());
    }

    @Test
    void closingAnUnacknowledgedPollDoesNotReportItsRowsDurable() throws Exception {
        Fixture f = new Fixture(false);
        when(f.copy.readFromCopy(false)).thenReturn(xlog(0x20, 0x30, "COMMIT 42"));
        assertNotNull(f.stream.readPending());

        f.stream.close();

        verify(f.copy).endCopy();
        assertEquals(LogSequenceNumber.INVALID_LSN, f.stream.getLastFlushedLSN());
        assertEquals(LogSequenceNumber.INVALID_LSN, f.stream.getLastAppliedLSN());
        assertTrue(f.feedback.stream().allMatch(reply -> reply.flushed() == 0 && reply.applied() == 0));
    }

    @Test
    void controlShowsWhyDefaultAutomaticFlushMustBeDisabled() throws Exception {
        Fixture f = new Fixture(true);
        when(f.copy.readFromCopy(false)).thenReturn(keepalive(0x30), (byte[]) null);

        assertNull(f.stream.readPending());

        assertEquals(0x30, f.lastReply().flushed(),
                "The driver default can send a flush without an explicit application acknowledgement");
    }

    private record Feedback(long received, long flushed, long applied) {}

    private static final class Fixture {
        final CopyDual copy = mock(CopyDual.class);
        final List<Feedback> feedback = new ArrayList<>();
        final V3PGReplicationStream stream;

        Fixture(boolean automaticFlush) throws Exception {
            when(copy.isActive()).thenReturn(true);
            doAnswer(invocation -> {
                byte[] bytes = invocation.getArgument(0);
                int offset = invocation.getArgument(1);
                int length = invocation.getArgument(2);
                ByteBuffer packet = ByteBuffer.wrap(bytes, offset, length).slice();
                assertEquals((byte) 'r', packet.get());
                feedback.add(new Feedback(packet.getLong(), packet.getLong(), packet.getLong()));
                return null;
            }).when(copy).writeToCopy(any(byte[].class), anyInt(), anyInt());
            // Periodic updates are disabled, but requested keepalive replies still exercise feedback.
            stream = new V3PGReplicationStream(copy, LogSequenceNumber.valueOf(0x10), 0,
                    automaticFlush, ReplicationType.LOGICAL);
        }

        Feedback lastReply() {
            assertFalse(feedback.isEmpty(), "The server-requested feedback path must actually run");
            return feedback.get(feedback.size() - 1);
        }
    }

    private static byte[] keepalive(long serverLsn) {
        return ByteBuffer.allocate(18).put((byte) 'k').putLong(serverLsn).putLong(0).put((byte) 1).array();
    }

    private static byte[] xlog(long messageLsn, long serverLsn, String logicalPayload) {
        byte[] payload = logicalPayload.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(25 + payload.length).put((byte) 'w').putLong(messageLsn)
                .putLong(serverLsn).putLong(0).put(payload).array();
    }
}
