package io.forgetdm.provision;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Generated CSV / JSON / SQL files of a synthetic run are downloadable as they were generated. */
class SyntheticJobOutputTest {

    private static final List<Map<String, Object>> FILES = List.of(
            Map.of("name", "customers.csv", "content", "id,name\n1,Élodie\n"),
            Map.of("name", "accounts.csv", "content", "id,customer_id\n10,1\n"));

    @Test
    void oneFileDownloadsAsItselfWithItsType() {
        SyntheticGenService.JobOutput out = SyntheticGenService.packageOutput("CSV", "customer360", FILES.subList(0, 1), null);
        assertEquals("customers.csv", out.fileName());
        assertEquals("text/csv;charset=UTF-8", out.contentType());
        assertEquals("id,name\n1,Élodie\n", new String(out.bytes(), StandardCharsets.UTF_8));
        assertEquals(1, out.fileCount());
    }

    @Test
    void severalFilesDownloadAsOneZipNamedAfterTheDataset() throws Exception {
        SyntheticGenService.JobOutput out = SyntheticGenService.packageOutput("CSV", "customer360", FILES, null);
        assertEquals("customer360-csv.zip", out.fileName());
        assertEquals("application/zip", out.contentType());
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.bytes()), StandardCharsets.UTF_8)) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                names.add(e.getName());
                if (e.getName().equals("accounts.csv"))
                    assertEquals("id,customer_id\n10,1\n", new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertEquals(List.of("customers.csv", "accounts.csv"), names);
    }

    @Test
    void aSingleNamedFileCanBePickedAndUnknownNamesAreRejected() {
        SyntheticGenService.JobOutput out = SyntheticGenService.packageOutput("CSV", "d", FILES, "accounts.csv");
        assertEquals("accounts.csv", out.fileName());
        assertThrows(ApiException.class, () -> SyntheticGenService.packageOutput("CSV", "d", FILES, "../../etc/passwd"));
    }

    @Test
    void entryNamesCannotEscapeTheArchiveOrCollide() throws Exception {
        List<Map<String, Object>> files = List.of(
                Map.of("name", "../../evil.sql", "content", "select 1;"),
                Map.of("name", "..\\..\\evil.sql", "content", "select 2;"),
                Map.of("name", "", "content", "select 3;"));
        SyntheticGenService.JobOutput out = SyntheticGenService.packageOutput("SQL", "a/b", files, null);
        assertEquals("a_b-sql.zip", out.fileName());
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.bytes()), StandardCharsets.UTF_8)) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) names.add(e.getName());
        }
        assertEquals(3, names.size());
        assertEquals(3, names.stream().distinct().count());
        for (String name : names) {
            assertFalse(name.contains("/") || name.contains("\\") || name.startsWith("."), name);
        }
        assertTrue(names.contains("table.sql"), names.toString());
    }

    @Test
    void theRunListGetsNamesAndSizesButNeverContent() {
        List<Map<String, Object>> summary = SyntheticGenService.outputFileSummary(Map.of("receiver", "CSV", "files", FILES,
                "tables", List.of(Map.of("name", "Customers", "rows", 1L), Map.of("name", "accounts", "rows", 1L))));
        assertEquals(2, summary.size());
        assertEquals(1L, summary.get(0).get("rows"));
        assertEquals("customers.csv", summary.get(0).get("name"));
        assertEquals((long) "id,name\n1,Élodie\n".getBytes(StandardCharsets.UTF_8).length, summary.get(0).get("bytes"));
        assertFalse(summary.get(0).containsKey("content"));
        assertTrue(SyntheticGenService.outputFileSummary(Map.of("receiver", "DB", "tables", List.of())).isEmpty());
        assertTrue(SyntheticGenService.outputFileSummary(null).isEmpty());
    }
}
