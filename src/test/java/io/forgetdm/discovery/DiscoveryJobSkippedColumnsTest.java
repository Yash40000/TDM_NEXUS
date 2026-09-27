package io.forgetdm.discovery;

import io.forgetdm.audit.AuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** A column the scan could not sample is reported on the job, not silently counted as "not PII". */
class DiscoveryJobSkippedColumnsTest {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @AfterEach
    void stop() { executor.shutdownNow(); }

    @Test
    void skippedColumnsAndViewOptionReachTheJobSnapshot() throws Exception {
        DiscoveryService discovery = mock(DiscoveryService.class);
        when(discovery.validateScanScope(3L, "public", Set.of(), true)).thenReturn(List.of("accounts", "v_accounts"));
        when(discovery.scan(eq(3L), eq("public"), isNull(), isNull(), any(DiscoveryService.ScanOptions.class), any())).thenAnswer(inv -> {
            DiscoveryService.ScanOptions options = inv.getArgument(4);
            assertTrue(options.includeViews());
            DiscoveryService.ScanProgress progress = inv.getArgument(5);
            progress.tablesDiscovered(List.of("accounts"));
            progress.tableStarted("accounts", 1, 1);
            progress.columnSkipped("accounts", "scan_image", "binary column; classified by name only");
            progress.columnSkipped("accounts", "legacy_code", "SQLState 22018: invalid number");
            progress.tableCompleted("accounts", 0);
            return List.of();
        });
        DiscoveryJobService jobs = new DiscoveryJobService(discovery, executor, mock(AuditService.class));

        DiscoveryJobService.JobSnapshot started = jobs.start(3L, "public", Set.of(), Set.of(), true);
        DiscoveryJobService.JobSnapshot done = started;
        for (int i = 0; i < 100 && Set.of("PENDING", "RUNNING").contains(done.status()); i++) {
            Thread.sleep(20);
            done = jobs.get(started.jobId());
        }
        assertEquals("COMPLETED", done.status(), done.error());
        assertTrue(done.includeViews());
        assertEquals(2, done.skippedColumnCount());
        assertEquals("legacy_code", done.skippedColumns().get(1).columnName());
        assertEquals(2, done.tables().get(0).skippedColumns());
        assertTrue(done.message().contains("2 columns could not be sampled"), done.message());
    }
}
