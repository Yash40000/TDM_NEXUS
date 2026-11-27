package io.forgetdm.discovery;

import io.forgetdm.audit.AuditService;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.policy.MaskingPolicyRepository;
import io.forgetdm.policy.MaskingRuleRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * "Not PII" on a column the reviewer marked by hand undoes the mark; on a scanner finding it records
 * the rejection so rescans keep the decision.
 */
class DiscoveryManualMarkUndoTest {

    private static final long SOURCE_ID = 71L;
    private final ConnectionFactory connections = new ConnectionFactory();
    private final DataSourceService sources = mock(DataSourceService.class);
    private final ClassificationRepository classifications = mock(ClassificationRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private DiscoveryService discovery;

    @BeforeEach
    void setUp() throws Exception {
        String url = "jdbc:h2:mem:manual_undo_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=FALSE;DB_CLOSE_DELAY=-1";
        try (Connection c = DriverManager.getConnection(url, "sa", ""); Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA BANK");
            st.execute("CREATE TABLE BANK.\"accounts\" (\"id\" VARCHAR(40), \"external_ref\" VARCHAR(40), \"email\" VARCHAR(120))");
            st.execute("INSERT INTO BANK.\"accounts\" VALUES ('A-1', 'EXT-0001', 'jane@example.com')");
        }
        DataSourceEntity source = new DataSourceEntity();
        source.setId(SOURCE_ID);
        source.setName("manual undo H2");
        source.setKind("H2");
        source.setJdbcUrl(url);
        source.setUsername("sa");
        source.setPassword("");
        source.setRole("SOURCE");
        when(sources.get(SOURCE_ID)).thenReturn(source);
        when(classifications.save(any())).thenAnswer(inv -> inv.getArgument(0));
        PiiPatternService patterns = mock(PiiPatternService.class);
        when(patterns.resolveEffective()).thenReturn(new PiiPatternService.Effective(Map.of(), Map.of(), Map.of()));
        discovery = new DiscoveryService(classifications, sources, connections,
                mock(MaskingPolicyRepository.class), mock(MaskingRuleRepository.class), audit, new ForgeProps(), patterns);
    }

    @AfterEach
    void close() { connections.destroy(); }

    @Test
    void markingAColumnByHandCreatesAManualFinding() {
        ClassificationEntity marked = discovery.markManual(SOURCE_ID, Map.of("schemaName", "BANK", "tableName", "accounts", "columnName", "external_ref"));
        assertEquals(ClassificationEntity.ORIGIN_MANUAL, marked.getOrigin());
        assertEquals("MANUAL_PII", marked.getPiiType());
        assertEquals("APPROVED", marked.getStatus());
    }

    @Test
    void configuringAScannerFindingKeepsItAScannerFinding() {
        ClassificationEntity scanned = row(5L, "email", "EMAIL", "SUGGESTED", ClassificationEntity.ORIGIN_SCAN);
        when(classifications.findByDataSourceIdAndSchemaNameAndTableNameAndColumnName(eq(SOURCE_ID), anyString(), eq("accounts"), eq("email")))
                .thenReturn(Optional.of(scanned));
        ClassificationEntity marked = discovery.markManual(SOURCE_ID, Map.of("schemaName", "BANK", "tableName", "accounts",
                "columnName", "email", "piiType", "EMAIL"));
        assertEquals(ClassificationEntity.ORIGIN_SCAN, marked.getOrigin());
    }

    @Test
    void notPiiOnAManualMarkRemovesItAndAuditsTheUndo() {
        ClassificationEntity manual = row(7L, "external_ref", "MANUAL_PII", "APPROVED", ClassificationEntity.ORIGIN_MANUAL);
        when(classifications.findById(7L)).thenReturn(Optional.of(manual));

        ClassificationEntity result = discovery.updateClassification(7L, "REJECTED", null, null, null);

        assertEquals(DiscoveryService.REMOVED, result.getStatus());
        verify(classifications).deleteAll(any());
        verify(classifications, never()).save(any());
        verify(audit).log(eq("system"), eq("CLASSIFICATION_MANUAL_REMOVED"), contains("accounts.external_ref was MANUAL_PII/APPROVED"));
    }

    @Test
    void notPiiOnAScannerFindingIsRecordedSoRescansKeepTheDecision() {
        ClassificationEntity scanned = row(8L, "email", "EMAIL", "SUGGESTED", ClassificationEntity.ORIGIN_SCAN);
        when(classifications.findById(8L)).thenReturn(Optional.of(scanned));

        ClassificationEntity result = discovery.updateClassification(8L, "REJECTED", null, null, null);

        assertEquals("REJECTED", result.getStatus());
        assertEquals("FORMAT_PRESERVE", result.getSuggestedFunction(), "kept so Mark PII again restores the rule");
        verify(classifications, never()).deleteAll(any());
        assertTrue(DiscoveryService.shouldLockExistingClassification(true, result.getStatus()), "a rescan leaves it rejected");
    }

    @Test
    void approvingAManualMarkKeepsIt() {
        ClassificationEntity manual = row(9L, "external_ref", "MANUAL_PII", "SUGGESTED", ClassificationEntity.ORIGIN_MANUAL);
        when(classifications.findById(9L)).thenReturn(Optional.of(manual));
        assertEquals("APPROVED", discovery.updateClassification(9L, "APPROVED", null, null, null).getStatus());
        verify(classifications, never()).deleteAll(any());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void bulkNotPiiUndoesManualMarksAndRejectsScannerFindings() {
        ClassificationEntity manual = row(10L, "external_ref", "MANUAL_PII", "APPROVED", ClassificationEntity.ORIGIN_MANUAL);
        ClassificationEntity scanned = row(11L, "email", "EMAIL", "APPROVED", ClassificationEntity.ORIGIN_SCAN);
        when(classifications.findAllById(any())).thenReturn(List.of(manual, scanned));

        assertEquals(2, discovery.bulkUpdateClassifications(List.of(10L, 11L), "REJECTED"));

        ArgumentCaptor<Iterable> deleted = ArgumentCaptor.forClass(Iterable.class);
        verify(classifications).deleteAll(deleted.capture());
        assertEquals(List.of(manual), toList(deleted.getValue()));
        ArgumentCaptor<Iterable> saved = ArgumentCaptor.forClass(Iterable.class);
        verify(classifications).saveAll(saved.capture());
        assertEquals(List.of(scanned), toList(saved.getValue()));
        assertEquals("REJECTED", scanned.getStatus());
    }

    private static List<Object> toList(Iterable<?> items) {
        List<Object> out = new ArrayList<>();
        items.forEach(out::add);
        return out;
    }

    @Test void addressGroupBrowsesRealColumnsAndCreatesSuggestedRulesWithoutWritingSource() throws Exception {
        var anchor = row(501L,"external_ref","FULL_ADDRESS","SUGGESTED",ClassificationEntity.ORIGIN_SCAN);
        when(classifications.findById(501L)).thenReturn(Optional.of(anchor));
        var result = discovery.configureAddressGroup(501L,"SOURCE=external_ref",Map.of("external_ref","LINE1","email","FULL"));
        assertEquals(2,result.size());
        for(var rule:result) {
            assertEquals("ADDRESS_IN",rule.getSuggestedFunction());
            assertEquals("SOURCE=external_ref",rule.getSuggestedParam2());
            assertEquals("SUGGESTED",rule.getStatus());
        }
        try(var c=connections.openPooled(sources.get(SOURCE_ID));var s=c.createStatement();var r=s.executeQuery("SELECT \"external_ref\",\"email\" FROM BANK.\"accounts\"")) {
            assertTrue(r.next());assertEquals("EXT-0001",r.getString(1));assertEquals("jane@example.com",r.getString(2));
        }
    }

    @Test void addressGroupRejectsUnknownMatchingOrDestinationColumnsBeforeSaving() {
        var anchor = row(501L,"external_ref","FULL_ADDRESS","SUGGESTED",ClassificationEntity.ORIGIN_SCAN);
        when(classifications.findById(501L)).thenReturn(Optional.of(anchor));
        org.junit.jupiter.api.Assertions.assertThrows(io.forgetdm.common.ApiException.class,
                ()->discovery.configureAddressGroup(501L,"SOURCE=missing",Map.of("email","FULL")));
        org.junit.jupiter.api.Assertions.assertThrows(io.forgetdm.common.ApiException.class,
                ()->discovery.configureAddressGroup(501L,"SOURCE=external_ref",Map.of("missing","FULL")));
        verify(classifications,never()).save(any());
    }

    private static ClassificationEntity row(long id, String column, String piiType, String status, String origin) {
        ClassificationEntity e = new ClassificationEntity();
        try {
            var field = ClassificationEntity.class.getDeclaredField("id");
            field.setAccessible(true);
            field.set(e, id);
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
        e.setDataSourceId(SOURCE_ID);
        e.setSchemaName("BANK");
        e.setTableName("accounts");
        e.setColumnName(column);
        e.setDataType("VARCHAR");
        e.setPiiType(piiType);
        e.setConfidence(1.0);
        e.setSuggestedFunction("FORMAT_PRESERVE");
        e.setStatus(status);
        e.setOrigin(origin);
        return e;
    }
}
