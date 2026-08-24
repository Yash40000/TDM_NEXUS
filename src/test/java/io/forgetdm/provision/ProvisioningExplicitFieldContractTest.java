package io.forgetdm.provision;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.mask.MaskingEngine;
import io.forgetdm.dataset.DataSetService;
import io.forgetdm.dataset.SchemaDriftService;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.policy.MaskingRuleEntity;
import io.forgetdm.policy.MaskingRuleRepository;
import io.forgetdm.ri.RiRegistryService;
import io.forgetdm.security.AccessControlService;
import io.forgetdm.security.GovernedReferenceGuard;
import io.forgetdm.security.OwnershipGuard;
import io.forgetdm.subset.SubsetService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class ProvisioningExplicitFieldContractTest {

    @Test
    @SuppressWarnings("unchecked")
    void publishedFieldContractOverridesPolicyAndInstallsAttemptActions() throws Exception {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        ReflectionTestUtils.setField(job, "id", 91L);

        MaskingRuleEntity policyRule = new MaskingRuleEntity();
        policyRule.setTableName("customers");
        policyRule.setColumnName("full_name");
        policyRule.setFunction("FULL_NAME");
        Map<String, List<MaskingRuleEntity>> policyRules = Map.of("customers", List.of(policyRule));

        JsonNode spec = new ObjectMapper().readTree("""
                {
                  "explicitFieldActionContract": true,
                  "fieldRules": [
                    {"table":"customers","column":"full_name","executionAction":"PASSTHROUGH"},
                    {"table":"customers","column":"email","executionAction":"MASK","maskFunction":"EMAIL"},
                    {"table":"customers","column":"legacy_code","executionAction":"SUPPRESS"},
                    {"table":"customers","column":"customer_id","executionAction":"GENERATE","generator":"SEQUENCE","generatorParam1":"C-","dependencyGroup":"customer-key"},
                    {"table":"orders","column":"customer_id","executionAction":"GENERATE","generator":"SEQUENCE","generatorParam1":"C-","dependencyGroup":"customer-key"}
                  ]
                }
                """);

        Map<String, List<MaskingRuleEntity>> resolved = ReflectionTestUtils.invokeMethod(
                service, "fieldRulesForAttempt", job, spec, policyRules);

        assertEquals(1, resolved.get("customers").size());
        assertEquals("email", resolved.get("customers").get(0).getColumnName());
        assertEquals("EMAIL", resolved.get("customers").get(0).getFunction());
        Map<Long, ?> attempts = (Map<Long, ?>) ReflectionTestUtils.getField(service, "entityFieldActions");
        assertTrue(attempts.containsKey(91L));

        Map<?, ?> byTable = (Map<?, ?>) attempts.get(91L);
        Object parent = ((List<?>) ((Map<?, ?>) byTable.get("customers")).get("customer_id")).get(0);
        Object child = ((List<?>) ((Map<?, ?>) byTable.get("orders")).get("customer_id")).get(0);
        String parentValue = ReflectionTestUtils.invokeMethod(service, "generateEntityValue", parent, 1L, "42");
        String reorderedChildValue = ReflectionTestUtils.invokeMethod(service, "generateEntityValue", child, 999L, "42");
        String differentIdentity = ReflectionTestUtils.invokeMethod(service, "generateEntityValue", child, 1L, "43");
        assertEquals(parentValue, reorderedChildValue,
                "linked generation must use the business identity, not each table's row ordinal");
        assertNotEquals(parentValue, differentIdentity);
    }

    @Test
    void legacyJobKeepsItsPolicyRules() throws Exception {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        MaskingRuleEntity policyRule = new MaskingRuleEntity();
        Map<String, List<MaskingRuleEntity>> policyRules = Map.of("customers", List.of(policyRule));

        Map<String, List<MaskingRuleEntity>> resolved = ReflectionTestUtils.invokeMethod(
                service, "fieldRulesForAttempt", job, new ObjectMapper().readTree("{}"), policyRules);

        assertSame(policyRules, resolved);
    }

    @Test
    void lookupConfigurationFailsBeforeWorkerSubmission() {
        ProvisioningService service = service();
        ProvisionJobEntity job = new ProvisionJobEntity();
        job.setSpecJson("""
                {"explicitFieldActionContract":true,"fieldRules":[
                  {"table":"customers","column":"status","executionAction":"LOOKUP","maskFunction":"DIRECT_LOOKUP"}
                ]}
                """);

        ApiException error = assertThrows(ApiException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "validateExplicitFieldContract", job));

        assertTrue(error.getMessage().contains("Invalid LOOKUP configuration"));
    }

    private static ProvisioningService service() {
        AuditService audit = mock(AuditService.class);
        return new ProvisioningService(
                mock(ProvisionJobRepository.class),
                mock(ProvisionChunkRepository.class),
                mock(MaskingRuleRepository.class),
                mock(DataSourceService.class),
                mock(ConnectionFactory.class),
                new MaskingEngine("explicit-contract-test-secret"),
                mock(SubsetService.class),
                mock(DataSetService.class),
                audit,
                new ForgeProps(),
                mock(ExecutorService.class),
                mock(RiRegistryService.class),
                mock(DbMaskPushdown.class),
                mock(AccessControlService.class),
                new OwnershipGuard(audit),
                mock(GovernedReferenceGuard.class),
                mock(io.forgetdm.provision.loader.NativeLoadRegistry.class),
                mock(SchemaDriftService.class));
    }
}
