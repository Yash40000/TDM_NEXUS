package io.forgetdm.virtualization;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;

class PostgresPhysicalSafetyTest {
    @Test void evidenceRoundTripsWithoutLosingLargeIdentifiers() {
        var evidence = new PostgresPhysicalSafety.Evidence("9876543210987654321", "BASEBACKUP", "a".repeat(64));
        assertThat(PostgresPhysicalSafety.decode(evidence.encode().strip(), "PG17:" + PostgresPhysicalSafety.digest(evidence.encode()))).isEqualTo(evidence);
    }
    @Test void alteredEvidenceIsRejected() {
        var e = new PostgresPhysicalSafety.Evidence("123", "BOOKMARK", "a".repeat(64));
        assertThatThrownBy(() -> PostgresPhysicalSafety.decode(e.encode().replace("123", "124"), "PG17:" + PostgresPhysicalSafety.digest(e.encode()))).hasMessageContaining("changed");
    }
    @Test void unknownEvidenceFormatIsRejectedEvenWithMatchingHash() {
        String s = "SCENARA_PG_V1\nMAJOR=16\nSYSTEM_ID=123\nKIND=BOOKMARK\nCONTROL_SHA256=" + "a".repeat(64) + "\n";
        assertThatThrownBy(() -> PostgresPhysicalSafety.decode(s, "PG17:" + PostgresPhysicalSafety.digest(s))).hasMessageContaining("Invalid");
    }
    @Test void controlIdentityAndCleanShutdownAreExact() {
        String control = "Database system identifier:           1234567890123456789\nDatabase cluster state:               shut down\n";
        assertThat(PostgresPhysicalSafety.systemId(control)).isEqualTo("1234567890123456789");
        PostgresPhysicalSafety.cleanShutdown(control);
        assertThatThrownBy(() -> PostgresPhysicalSafety.cleanShutdown(control.replace("shut down", "shut down in recovery"))).hasMessageContaining("cleanly");
    }
    @ParameterizedTest @ValueSource(strings={"16", "18", "17; touch /tmp/bad", "17\n18", ""})
    void refusesUnsupportedMajor(String value) { assertThatThrownBy(() -> PostgresPhysicalSafety.major(value)).hasMessageContaining("17 only"); }
    @ParameterizedTest @ValueSource(strings={"outside/pg@s1", "tank/scenara/../victim@s1", "tank/scenara/vdb;bad@s1", "tank/scenara/vdb"})
    void rejectsUnsafeSnapshotReference(String ref) { assertThatThrownBy(() -> PostgresPhysicalSafety.snapshotRef(ref, "tank/scenara")).hasMessageContaining("outside"); }
    @ParameterizedTest @ValueSource(strings={"/", "legacy", "/tank/../etc", "/data\n/etc"})
    void rejectsUnsafeMount(String path) { assertThatThrownBy(() -> PostgresPhysicalSafety.mount(path)).hasMessageContaining("Unsafe"); }
    @ParameterizedTest @ValueSource(strings={"0.0.0.0", "host;bad", "999.1.1.1", "127.0.0.1\n", "000.0.0.0", "8.8.8.8"})
    void rejectsUnsafeBind(String address) { assertThatThrownBy(() -> PostgresPhysicalSafety.bind(address)); }
    @Test void safeNamesPass() {
        PostgresPhysicalSafety.major("17");
        assertThat(PostgresPhysicalSafety.bind("127.0.0.1")).isEqualTo("127.0.0.1");
        assertThat(PostgresPhysicalSafety.mount("/tank/scenara/vdbs/pg-1")).endsWith("pg-1");
        assertThat(PostgresPhysicalSafety.snapshotRef("tank/scenara/vdbs/pg-1@s1", "tank/scenara")).endsWith("@s1");
    }
    @Test void unsupportedPitrAndNfsFailWithoutAnyCommands() {
        assertThatThrownBy(() -> PostgresZfsService.rejectUnsupported("2026-09-30T00:00:00Z", null)).hasMessageContaining("PITR");
        assertThatThrownBy(() -> PostgresZfsService.rejectUnsupported(null, 1L)).hasMessageContaining("NFS");
        PostgresZfsService.rejectUnsupported(null, null);
    }
    @Test void isolatedConfigDoesNotImportSourceHooksAndIsExportedForNativeAcceptance() throws Exception {
        String config = PostgresPhysicalSafety.isolatedConfig();
        assertThat(config).contains("archive_mode = off", "primary_conninfo = ''", "shared_preload_libraries = ''", "fsync = on").doesNotContain("include", "promote");
        String output = System.getProperty("scenara.pg.acceptance.config");
        if (output != null) { Path path = Path.of(output); Files.createDirectories(path.toAbsolutePath().getParent()); Files.writeString(path, config); }
    }
}
