package io.forgetdm.automation;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.mapping.MappingExecutionService;
import io.forgetdm.provision.DataScopeJobService;
import io.forgetdm.provision.SyntheticGenService;
import io.forgetdm.reservation.ReservationService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.virtualization.VirtualizationService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class EnterpriseSelfServiceServiceTest {
    private static final String RETIRED_MESSAGE =
            "Direct catalog requests are retired. Start from a requirement to extract existing data " +
            "through an approved Entity Architecture and download the governed output.";

    @Test
    void managersRetainLegacyDefinitionsButRequesterCatalogExposesNone() {
        Fixture fixture = fixture("manager_catalog");
        fixture.jdbc().update("INSERT INTO forge_users(id,username) VALUES (30,'architect')");
        fixture.jdbc().update("INSERT INTO datascope_saved_jobs(id,name,description,owner_user_id,owner_username,self_service_enabled,self_service_label,updated_at) VALUES ('template-1','Customer QA','Masked customer slice',30,'architect',FALSE,NULL,CURRENT_TIMESTAMP)");
        fixture.jdbc().update("INSERT INTO synthetic_saved_jobs(id,name,description,approval_status,updated_at) VALUES ('synthetic-1','Payments regression','Approved receiver plan','APPROVED',CURRENT_TIMESTAMP)");
        AccessPrincipal architect = principal(30L, "architect", Set.of("datascope.manage", "provision.read", "provision.run"));

        AccessContext.callAs(architect, null, () -> fixture.service().publish(productRequest(
                "DATASCOPE", "template-1", "Customer 360 QA")));
        AccessContext.callAs(architect, null, () -> fixture.service().publish(productRequest(
                "SYNTHETIC", "synthetic-1", "Payments regression")));

        List<Map<String, Object>> managed = AccessContext.callAs(architect, null, fixture.service()::products);
        List<Map<String, Object>> candidates = AccessContext.callAs(architect, null, fixture.service()::candidates);

        assertEquals(2, managed.size(), "existing manager-owned catalog definitions remain available");
        assertTrue(candidates.stream().anyMatch(row -> "DATASCOPE".equals(row.get("productType"))));
        assertTrue(candidates.stream().anyMatch(row -> "SYNTHETIC".equals(row.get("productType"))));
        assertTrue(fixture.service().catalog(null, null, null).isEmpty());
        assertTrue(fixture.service().catalog("customer", "Customer", "DATASCOPE").isEmpty());
        assertTrue(fixture.service().catalog(null, null, "SYNTHETIC").isEmpty());
    }

    @Test
    void craftedProductIdsCannotCreateLegacyOrdersForAnyProductType() {
        Fixture fixture = fixture("request_policy");
        fixture.jdbc().update("INSERT INTO forge_users(id,username) VALUES (10,'tester'),(20,'admin')");
        AccessPrincipal tester = principal(10L, "tester", Set.of("provision.read", "provision.run"));
        AccessPrincipal admin = principal(20L, "admin", Set.of("admin.all", "provision.read", "provision.run"));

        for (String type : List.of("DATASCOPE", "SYNTHETIC", "MAPPING", "RESERVATION",
                "VDB_PROVISION", "VDB_REFRESH", "VDB_ROLLBACK")) {
            String productId = insertProduct(fixture.jdbc(), type);
            EnterpriseSelfServiceService.OrderRequest request = new EnterpriseSelfServiceService.OrderRequest(
                    productId, "Attempt legacy direct execution", "REGRESSION", "QA", Map.of(),
                    10L, null, "DATABASE", false, null, null);

            assertRetired(assertThrows(ApiException.class,
                    () -> AccessContext.callAs(tester, null, () -> fixture.service().request(request))));
            assertRetired(assertThrows(ApiException.class,
                    () -> AccessContext.callAs(admin, null, () -> fixture.service().request(request))));
        }

        EnterpriseSelfServiceService.OrderRequest missingProduct = new EnterpriseSelfServiceService.OrderRequest(
                UUID.randomUUID().toString(), "Crafted unknown product", "REGRESSION", "QA", Map.of(),
                null, null, null, false, null, null);
        assertRetired(assertThrows(ApiException.class,
                () -> AccessContext.callAs(tester, null, () -> fixture.service().request(missingProduct))));
        assertEquals(0, fixture.jdbc().queryForObject("SELECT COUNT(*) FROM self_service_orders", Integer.class));
    }

    @Test
    void preExistingApprovedOrdersCannotLaunchAnyLegacyExecutionEngine() {
        Fixture fixture = fixture("fulfillment_policy");
        fixture.jdbc().update("INSERT INTO forge_users(id,username) VALUES (10,'tester'),(20,'admin')");
        AccessPrincipal tester = principal(10L, "tester", Set.of("provision.read", "provision.run"));
        AccessPrincipal admin = principal(20L, "admin", Set.of("admin.all", "provision.read", "provision.run"));

        for (String type : List.of("DATASCOPE", "SYNTHETIC", "MAPPING", "RESERVATION",
                "VDB_PROVISION", "VDB_REFRESH", "VDB_ROLLBACK")) {
            String productId = insertProduct(fixture.jdbc(), type);
            String orderId = insertApprovedOrder(fixture.jdbc(), productId, type, 10L, "tester");

            assertRetired(assertThrows(ApiException.class,
                    () -> AccessContext.callAs(tester, null, () -> fixture.service().fulfill(orderId))));
            assertRetired(assertThrows(ApiException.class,
                    () -> AccessContext.callAs(admin, null, () -> fixture.service().fulfill(orderId))));
            assertEquals("APPROVED", fixture.jdbc().queryForObject(
                    "SELECT status FROM self_service_orders WHERE id=?", String.class, orderId));
        }

        verifyNoInteractions(fixture.dataScope(), fixture.synthetic(), fixture.mappings(),
                fixture.reservations(), fixture.virtualization());
        assertEquals(0, fixture.jdbc().queryForObject("SELECT COUNT(*) FROM self_service_order_events", Integer.class));
    }

    @Test
    void retirementGuardDoesNotRevealAnotherUsersHistoricalOrder() {
        Fixture fixture = fixture("fulfillment_acl");
        fixture.jdbc().update("INSERT INTO forge_users(id,username) VALUES (10,'owner'),(11,'other')");
        String productId = insertProduct(fixture.jdbc(), "SYNTHETIC");
        String orderId = insertApprovedOrder(fixture.jdbc(), productId, "SYNTHETIC", 10L, "owner");
        AccessPrincipal other = principal(11L, "other", Set.of("provision.read", "provision.run"));

        ApiException error = assertThrows(ApiException.class,
                () -> AccessContext.callAs(other, null, () -> fixture.service().fulfill(orderId)));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatus());
        assertEquals("Only the requester or an administrator can launch this request", error.getMessage());
        verifyNoInteractions(fixture.synthetic());
    }

    private static void assertRetired(ApiException error) {
        assertEquals(HttpStatus.CONFLICT, error.getStatus());
        assertEquals(RETIRED_MESSAGE, error.getMessage());
    }

    private static EnterpriseSelfServiceService.ProductRequest productRequest(String type, String artifactId,
                                                                                String label) {
        ObjectMapper json = new ObjectMapper();
        return new EnterpriseSelfServiceService.ProductRequest(type, artifactId, 1, label,
                "Legacy managed artifact", "Customer", "legacy", true, "REQUIRED",
                json.createObjectNode(), json.createObjectNode(), List.of("QA"), "Managed for migration only.");
    }

    private static String insertProduct(JdbcTemplate jdbc, String type) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO self_service_products(id,product_type,artifact_id,label,category,owner_user_id,owner_username,enabled,approval_mode,questionnaire_json,guardrails_json,created_at,updated_at) VALUES (?,?,?,?,?,30,'architect',TRUE,'NONE','{}','{}',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                id, type, "artifact-" + id, type + " product", "Legacy");
        return id;
    }

    private static String insertApprovedOrder(JdbcTemplate jdbc, String productId, String type,
                                               long requesterId, String requester) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO self_service_orders(id,product_id,product_type,artifact_id,product_label,requested_by_id,requested_by,purpose,parameters_json,status,decision_by,decision_note,decided_at,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,'APPROVED','PRODUCT_POLICY','Historical approval',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                id, productId, type, "legacy-artifact", type + " product", requesterId, requester,
                "Historical approved request", "{}");
        return id;
    }

    private static AccessPrincipal principal(long id, String username, Set<String> permissions) {
        return new AccessPrincipal(id, username, username, Set.of("TESTER"), permissions);
    }

    private static Fixture fixture(String name) {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:self_service_v2_" + name + "_" + System.nanoTime() +
                        ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", ""));
        schema(jdbc);
        DataScopeJobService dataScope = mock(DataScopeJobService.class);
        SyntheticGenService synthetic = mock(SyntheticGenService.class);
        MappingExecutionService mappings = mock(MappingExecutionService.class);
        ReservationService reservations = mock(ReservationService.class);
        VirtualizationService virtualization = mock(VirtualizationService.class);
        EnterpriseSelfServiceService service = new EnterpriseSelfServiceService(jdbc, new ObjectMapper(), dataScope,
                synthetic, mappings, reservations, virtualization, mock(IntegrationWebhookService.class),
                mock(AuditService.class));
        return new Fixture(jdbc, service, dataScope, synthetic, mappings, reservations, virtualization);
    }

    private record Fixture(JdbcTemplate jdbc, EnterpriseSelfServiceService service,
                           DataScopeJobService dataScope, SyntheticGenService synthetic,
                           MappingExecutionService mappings, ReservationService reservations,
                           VirtualizationService virtualization) {}

    private static void schema(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE forge_users(id BIGINT PRIMARY KEY,username VARCHAR(120))");
        jdbc.execute("CREATE TABLE datascope_saved_jobs(id VARCHAR(36) PRIMARY KEY,name VARCHAR(200),description VARCHAR(2000),owner_user_id BIGINT,owner_username VARCHAR(120),self_service_enabled BOOLEAN,self_service_label VARCHAR(200),updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE self_service_products(id VARCHAR(36) PRIMARY KEY,product_type VARCHAR(40),artifact_id VARCHAR(120),artifact_version INTEGER,label VARCHAR(200),description VARCHAR(2000),category VARCHAR(100),tags VARCHAR(1000),owner_user_id BIGINT,owner_username VARCHAR(120),enabled BOOLEAN,approval_mode VARCHAR(30),questionnaire_json TEXT,guardrails_json TEXT,allowed_environments VARCHAR(1000),delivery_instructions TEXT,created_at TIMESTAMP,updated_at TIMESTAMP,UNIQUE(product_type,artifact_id))");
        jdbc.execute("CREATE TABLE self_service_orders(id VARCHAR(36) PRIMARY KEY,product_id VARCHAR(36),product_type VARCHAR(40),artifact_id VARCHAR(120),product_label VARCHAR(200),requested_by_id BIGINT,requested_by VARCHAR(120),purpose VARCHAR(1000),test_type VARCHAR(80),environment VARCHAR(80),parameters_json TEXT,requested_volume BIGINT,requested_variety VARCHAR(1000),delivery_mode VARCHAR(40),reservation_requested BOOLEAN,reservation_hours INTEGER,schedule_at TIMESTAMP,status VARCHAR(40),decision_by_id BIGINT,decision_by VARCHAR(120),decision_note VARCHAR(1000),decided_at TIMESTAMP,run_type VARCHAR(40),run_ref VARCHAR(120),result_json TEXT,fulfilled_at TIMESTAMP,canceled_at TIMESTAMP,expires_at TIMESTAMP,created_at TIMESTAMP,updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE self_service_order_events(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,order_id VARCHAR(36),event_type VARCHAR(60),actor VARCHAR(120),message VARCHAR(2000),detail_json TEXT,created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE synthetic_saved_jobs(id VARCHAR(36),name VARCHAR(200),description VARCHAR(500),approval_status VARCHAR(40),updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE mapping_definitions(id BIGINT,name VARCHAR(200),description VARCHAR(500),updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE virtual_snapshots(id BIGINT,name VARCHAR(200),note VARCHAR(500),created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE virtual_databases(id BIGINT,name VARCHAR(200),created_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE data_sources(id BIGINT)");
    }
}
