package io.forgetdm.virtualization;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OracleNativeServiceTest {
    private static final AccessPrincipal ADMIN = new AccessPrincipal(1L, "admin", "Admin", Set.of("ADMIN"), Set.of("admin.all"));
    private final DataSourceService sources = mock(DataSourceService.class);
    private final OracleNativeInspector inspector = mock(OracleNativeInspector.class);
    private final OracleNativeService service = new OracleNativeService(sources, inspector);

    @Test void plansOnlyNeverClaimRecoverabilityOrContainCredentials() throws Exception {
        fixture(healthy());
        var plan = as(() -> service.plan(request()));
        assertEquals("DBA_REVIEW_REQUIRED", plan.status());
        assertFalse(plan.executionEnabled());
        assertTrue(plan.readiness().sourceEligible());
        assertEquals("9007199254740993", plan.parameters().get("untilScnExclusive"));
        assertEquals("WHOLE_CDB_ALL_PDBS", plan.parameters().get("scope"));
        String rman = plan.artifacts().get(1).content();
        assertTrue(rman.contains("DUPLICATE DATABASE 'PROD' DBID 123456 TO 'STAGE1'"));
        assertTrue(rman.contains("UNTIL SCN 9007199254740993"));
        assertTrue(rman.contains("NOOPEN;"));
        assertFalse(rman.lines().filter(l -> !l.startsWith("#")).anyMatch(l -> l.contains("NOFILENAMECHECK")));
        assertTrue(plan.artifacts().get(0).content().contains("enable_pluggable_database=true"));
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(plan);
        assertFalse(json.contains("source-secret"));
        assertFalse(json.contains("/source/data/system.dbf"), "Private file inventory is not in API responses");
        assertFalse(json.contains("jdbc:"));
        assertFalse(json.contains("physicalFiles"));
    }

    @Test void unsupportedElevenGDoesNotAppearReady() {
        var old = new OracleNativeInspector.Inventory(11, "11.2.0.2 XE", null, null, null, null,
                null, null, null, null, null, null, null, null, -1, List.of());
        fixture(old);
        var result = as(() -> service.inspect(1L));
        assertFalse(result.sourceEligible());
        assertEquals("SOURCE_BLOCKED", result.status());
        assertEquals("BLOCKED", result.checks().get(0).status());
        assertThrows(ApiException.class, () -> as(() -> service.plan(request())));
    }

    @Test void requiresLoginPermissionAndSourceVisibilityBeforeInspection() {
        assertThrows(ApiException.class, () -> service.inspect(1L));
        var reader = new AccessPrincipal(2L, "reader", "Reader", Set.of(), Set.of("virtualization.read"));
        assertThrows(ApiException.class, () -> AccessContext.callAs(reader, null, () -> service.inspect(1L)));
        when(sources.getSourceCapable(1L)).thenThrow(ApiException.notFound("Data source not found"));
        assertThrows(ApiException.class, () -> as(() -> service.inspect(1L)));
        verifyNoInteractions(inspector);
    }

    @Test void nonOracleNeverInspected() {
        DataSourceEntity ds = new DataSourceEntity(); ds.setKind("POSTGRES");
        when(sources.getSourceCapable(1L)).thenReturn(ds);
        assertThrows(ApiException.class, () -> as(() -> service.inspect(1L)));
        verifyNoInteractions(inspector);
    }

    @Test void missingPermissionsAreBlockersNotSuccessfulEmptyInventories() {
        fixture(healthy());
        when(inspector.inspect(any())).thenReturn(new OracleNativeInspector.Result(null, "Metadata unavailable"));
        var result = as(() -> service.inspect(1L));
        assertFalse(result.sourceEligible()); assertFalse(result.executionEnabled());
        assertThrows(ApiException.class, () -> as(() -> service.plan(request())));
    }

    @Test void rechecksSourceWhenCompilingDoesNotTrustEarlierInspect() {
        fixture(healthy());
        assertTrue(as(() -> service.inspect(1L)).sourceEligible());
        when(inspector.inspect(any())).thenReturn(new OracleNativeInspector.Result(null, "Source changed"));
        assertThrows(ApiException.class, () -> as(() -> service.plan(request())));
        verify(inspector, times(2)).inspect(any());
    }

    @Test void scopeConsentRequiredBeforeAnySourceConnection() {
        var r = request();
        assertThrows(ApiException.class, () -> as(() -> service.plan(new OracleNativeService.PlanRequest(
                1L, r.stagingHost(), r.stagingDatabaseName(), r.stagingRoot(), r.backupDirectory(), r.oracleHome(),
                r.zfsDataset(), r.untilScn(), false))));
        verifyNoInteractions(sources, inspector);
    }

    @ParameterizedTest @ValueSource(strings = {"2", "0", "", "123"})
    void cdbMustBeInspectedFromRoot(String container) {
        var i = healthy();
        fixture(new OracleNativeInspector.Inventory(i.majorVersion(), i.version(), i.databaseName(), i.uniqueName(), i.dbid(),
                i.resetlogsScn(), i.currentScn(), i.logMode(), i.databaseRole(), i.openMode(), i.platform(), "YES", container,
                i.clusterDatabase(), i.encryptedTablespaces(), i.physicalFiles()));
        assertFalse(as(() -> service.inspect(1L)).sourceEligible());
    }

    @ParameterizedTest @ValueSource(strings = {"RAC", "TDE", "ASM", "NOARCHIVELOG", "STANDBY", "WINDOWS", "NOFILES"})
    void unsupportedTopologiesFailClosed(String change) {
        var i = healthy();
        fixture(new OracleNativeInspector.Inventory(i.majorVersion(), i.version(), i.databaseName(), i.uniqueName(), i.dbid(),
                i.resetlogsScn(), i.currentScn(), change.equals("NOARCHIVELOG") ? "NOARCHIVELOG" : i.logMode(),
                change.equals("STANDBY") ? "PHYSICAL STANDBY" : i.databaseRole(), i.openMode(),
                change.equals("WINDOWS") ? "Microsoft Windows x86 64-bit" : i.platform(), i.cdb(), i.containerId(),
                change.equals("RAC") ? "TRUE" : "FALSE", change.equals("TDE") ? 1 : 0,
                change.equals("ASM") ? List.of("+DATA/prod/system.dbf") : change.equals("NOFILES") ? List.of() : i.physicalFiles()));
        assertFalse(as(() -> service.inspect(1L)).sourceEligible());
        assertThrows(ApiException.class, () -> as(() -> service.plan(request())));
    }

    @ParameterizedTest @ValueSource(strings = {"/", "/tmp", "/stage/../prod", "/stage/demo;rm", "/stage/$(id)", "C:\\stage\\demo", "/stage//demo", "/source/data", "/u01/oracle/home", "/backup/native"})
    void rejectUnsafeOrOverlappingPaths(String root) {
        fixture(healthy()); var r = request();
        assertThrows(ApiException.class, () -> as(() -> service.plan(new OracleNativeService.PlanRequest(
                1L, r.stagingHost(), r.stagingDatabaseName(), root, r.backupDirectory(), r.oracleHome(), r.zfsDataset(), r.untilScn(), true))));
    }

    @ParameterizedTest @ValueSource(strings = {"0", "-1", "1.5", "1e9", "100", "99999999999999999999999999999999999999999", "9007199254740996", "12;DELETE"})
    void rejectInvalidOrOutOfIncarnationStopScn(String scn) {
        fixture(healthy()); var r = request();
        assertThrows(ApiException.class, () -> as(() -> service.plan(new OracleNativeService.PlanRequest(
                1L, r.stagingHost(), r.stagingDatabaseName(), r.stagingRoot(), r.backupDirectory(), r.oracleHome(), r.zfsDataset(), scn, true))));
    }

    @Test void rejectsSourceDatabaseName() {
        fixture(healthy()); var r = request();
        assertThrows(ApiException.class, () -> as(() -> service.plan(new OracleNativeService.PlanRequest(
                1L, r.stagingHost(), "prod", r.stagingRoot(), r.backupDirectory(), r.oracleHome(), r.zfsDataset(), r.untilScn(), true))));
    }

    @Test void nonCdbPlanDoesNotEnablePluggableDatabase() {
        var i = healthy();
        fixture(new OracleNativeInspector.Inventory(19, i.version(), i.databaseName(), i.uniqueName(), i.dbid(), i.resetlogsScn(),
                i.currentScn(), i.logMode(), i.databaseRole(), i.openMode(), i.platform(), "NO", "0", "FALSE", 0, i.physicalFiles()));
        var plan = as(() -> service.plan(request()));
        assertEquals("WHOLE_DATABASE", plan.parameters().get("scope"));
        assertFalse(plan.artifacts().get(0).content().contains("enable_pluggable_database"));
    }

    @ParameterizedTest @ValueSource(strings = {"ORACLE_RMAN_ZFS", "ORACLE_NATIVE", "ORCALE", "unknown"})
    void nativeOrUnknownProviderNeverFallsBackToLogicalCapture(String provider) {
        assertThrows(ApiException.class, () -> VirtualizationService.normalizeProvider(provider));
    }

    @Test void existingProviderDefaultsRemainCompatible() {
        assertEquals("POOL", VirtualizationService.normalizeProvider(null));
        assertEquals("POOL", VirtualizationService.normalizeProvider(" "));
        assertEquals("ZFS", VirtualizationService.normalizeProvider("zfs"));
        assertEquals("CONTAINER", VirtualizationService.normalizeProvider("container"));
    }

    private void fixture(OracleNativeInspector.Inventory inventory) {
        DataSourceEntity ds = new DataSourceEntity(); ds.setId(1L); ds.setName("Oracle source"); ds.setKind("ORACLE");
        ds.setJdbcUrl("jdbc:oracle:thin:app/source-secret@db:1521/PROD"); ds.setPassword("source-secret");
        when(sources.getSourceCapable(1L)).thenReturn(ds);
        when(inspector.inspect(ds)).thenReturn(new OracleNativeInspector.Result(inventory, null));
    }
    private static OracleNativeInspector.Inventory healthy() {
        return new OracleNativeInspector.Inventory(19, "19.0.0.0", "PROD", "PROD_SITE", "123456", "100", "9007199254740995",
                "ARCHIVELOG", "PRIMARY", "READ WRITE", "Linux x86 64-bit", "YES", "1", "FALSE", 0, List.of("/source/data/system.dbf"));
    }
    private static OracleNativeService.PlanRequest request() {
        return new OracleNativeService.PlanRequest(1L, "oracle-stage.example.test", "STAGE1", "/scenara/oracle/demo",
                "/backup/native", "/u01/oracle/home", "tank/scenara/oracle-demo", "9007199254740993", true);
    }
    private static <T> T as(Supplier<T> work) { return AccessContext.callAs(ADMIN, null, work); }
}
