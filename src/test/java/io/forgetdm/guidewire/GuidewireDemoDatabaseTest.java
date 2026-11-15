package io.forgetdm.guidewire;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.businessentity.BusinessEntityFilterValidator;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GuidewireDemoDatabaseTest {
    @TempDir Path temporary;

    @Test
    void newlyProvisionedQaCustomerIsSearchableWithLinkedPolicyAndBilling() {
        GuidewireDemoDatabase database = new GuidewireDemoDatabase(temporary.resolve("generated").toString());
        database.install();
        database.jdbc().update("INSERT INTO qa_pc.pc_customer VALUES ('C-9001','P-9001','Fictional Quinn',DATE '1990-01-01','900-00-0001','Fictional Street')");
        database.jdbc().update("INSERT INTO qa_pc.pc_policy(policy_number,customer_id,scenario_code,state_code,status,transaction_type,effective_date,expiration_date) VALUES ('POL-9001','C-9001','GEN-9001','NY','ACTIVE','NEW_BUSINESS',DATE '2026-01-01',DATE '2027-01-01')");
        database.jdbc().update("INSERT INTO qa_bc.bc_account VALUES ('A-9001','POL-9001','P-9001','Fictional Quinn','ACTIVE')");
        database.jdbc().update("INSERT INTO qa_pc.pc_customer VALUES ('T999','P-999','Older Fictional',DATE '1990-01-01','900-00-0999','Fictional Street')");
        database.jdbc().update("INSERT INTO qa_pc.pc_customer VALUES ('12001','P-12001','Newest Fictional',DATE '1990-01-01','900-00-1201','Fictional Street')");
        assertEquals("12001", database.qaCustomers("").get(0).get("customer_id"));
        assertEquals(1, database.qaCustomers("quinn").size());
        assertEquals(1, ((Number) database.qaCustomers("C-9001").get(0).get("policy_count")).intValue());
        assertEquals(1, ((Number) database.qaCustomers("C-9001").get(0).get("account_count")).intValue());
        assertEquals(true, database.qaCustomer("C-9001").get("present"));
        assertEquals(1, ((java.util.List<?>) database.qaCustomer("C-9001").get("billingAccounts")).size());
    }

    @Test
    void installIsRepeatableAndCasesAreLinkedAcrossThreeApplications() {
        GuidewireDemoDatabase database = new GuidewireDemoDatabase(temporary.resolve("insurance").toString());
        database.install();
        database.install();
        assertEquals(2, database.installedVersion());

        Map<String, Object> caseData = database.caseData("CLAIM_PARTIAL_CHECK", "SOURCE");
        assertEquals(true, caseData.get("present"));
        Map<?, ?> policy = (Map<?, ?>) caseData.get("policy");
        Map<?, ?> billing = ((java.util.List<Map<?, ?>>) caseData.get("billingAccounts")).get(0);
        Map<?, ?> claim = ((java.util.List<Map<?, ?>>) caseData.get("claims")).get(0);
        assertEquals(policy.get("policy_number"), billing.get("policy_number"));
        assertEquals(policy.get("policy_number"), claim.get("policy_number"));
        assertEquals(false, database.caseData("CLAIM_PARTIAL_CHECK", "QA").get("present"));
        assertThrows(RuntimeException.class, () -> database.caseData("unknown", "SOURCE"));

        assertDoesNotThrow(() -> {
            try (var reader = DriverManager.getConnection(database.jdbcUrl(), GuidewireDemoDatabase.READER,
                    GuidewireDemoDatabase.PASSWORD);
                 var statement = reader.createStatement();
                 var rows = statement.executeQuery("SELECT COUNT(*) FROM pc.pc_policy")) {
                assertTrue(rows.next());
                assertEquals(4, rows.getInt(1));
            }
        });
        assertThrows(Exception.class, () -> {
            try (var reader = DriverManager.getConnection(database.jdbcUrl(), GuidewireDemoDatabase.READER,
                    GuidewireDemoDatabase.PASSWORD);
                 var statement = reader.createStatement()) {
                statement.executeUpdate("INSERT INTO qa_pc.pc_customer VALUES ('x','x','x',DATE '2000-01-01','x','x')");
            }
        });
        assertThrows(Exception.class, () -> database.jdbc().update(
                "INSERT INTO qa_pc.pc_policy(policy_number,customer_id,scenario_code,state_code,status,transaction_type,effective_date,expiration_date) VALUES ('orphan','missing','CASE','GA','ACTIVE','NEW_BUSINESS',DATE '2026-01-01',DATE '2027-01-01')"));
        database.jdbc().update("INSERT INTO qa_pc.pc_customer VALUES ('qa1','qa1','Fictional Person',DATE '2000-01-01','900-00-0000','Fictional Street')");
        assertEquals(1, database.resetQa().get("qa_pc.pc_customer"));
        assertEquals(0, database.jdbc().queryForObject("SELECT COUNT(*) FROM qa_pc.pc_customer", Integer.class));
        assertEquals(4, database.jdbc().queryForObject("SELECT COUNT(*) FROM pc.pc_customer", Integer.class));

        DataSourceEntity source = new DataSourceEntity();
        source.setName("fictional source"); source.setKind("H2"); source.setJdbcUrl(database.jdbcUrl());
        source.setUsername(GuidewireDemoDatabase.READER); source.setPassword(GuidewireDemoDatabase.PASSWORD);
        BusinessEntityFilterValidator filters = new BusinessEntityFilterValidator(new ObjectMapper(), new ConnectionFactory());
        assertTrue(filters.inspectTable(source, "pc", "pc_policy").columns().contains("scenario_code"));
        var criterion = "[{\"id\":\"demo-scenario\",\"column\":\"scenario_code\",\"operator\":\"EQ\",\"value\":\"CLAIM_PARTIAL_CHECK\"}]";
        assertTrue(filters.validate(source, "pc", "pc_policy", null, criterion).valid());
    }

    @Test
    void kemperScenarioContainsAllProvisionableStatesAndRepeatInstallKeepsQaData() {
        GuidewireDemoDatabase database = new GuidewireDemoDatabase(temporary.resolve("kemper").toString());
        database.install();
        Map<String, Object> fixture = database.caseData("KEMPER_KCC_CHECK", "SOURCE");
        assertEquals(true, fixture.get("present"));
        Map<?, ?> policy = (Map<?, ?>) fixture.get("policy");
        assertEquals("Kemper Financial Indemnity Company", policy.get("insurer_name"));
        assertEquals("Essential", policy.get("program_name"));
        assertEquals("Basic", policy.get("offering_name"));
        assertEquals(9, ((java.util.List<?>) fixture.get("coverages")).size());
        assertEquals(17, String.valueOf(((java.util.List<Map<String, Object>>) fixture.get("vehicles")).get(0).get("vin")).length());
        assertEquals("VEHICLE_DAMAGE", ((java.util.List<Map<String, Object>>) fixture.get("exposures")).get(0).get("exposure_type"));
        assertEquals(2, ((java.util.List<?>) fixture.get("checks")).size());
        assertEquals(3, ((java.util.List<?>) fixture.get("checkEvents")).size());
        assertEquals("REQUESTED", ((java.util.List<Map<String, Object>>) fixture.get("formRequests")).get(0).get("status"));
        assertEquals("COMPLETED", ((java.util.List<Map<String, Object>>) fixture.get("escalations")).get(0).get("status"));
        assertEquals(false, database.caseData("KEMPER_KCC_CHECK", "QA").get("present"));
        database.jdbc().update("INSERT INTO qa_pc.pc_customer VALUES ('keep-qa','keep-qa','Preserved Demo',DATE '2000-01-01','900-00-0000','Fictional Street')");
        database.install();
        assertEquals(1, database.jdbc().queryForObject("SELECT COUNT(*) FROM qa_pc.pc_customer WHERE customer_id='keep-qa'", Integer.class));
        assertEquals(1, database.jdbc().queryForObject("SELECT COUNT(*) FROM pc.pc_policy WHERE scenario_code='KEMPER_KCC_CHECK'", Integer.class));
    }
}
