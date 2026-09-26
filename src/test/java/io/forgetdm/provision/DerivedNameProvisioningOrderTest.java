package io.forgetdm.provision;

import io.forgetdm.policy.MaskingRuleEntity;
import org.junit.jupiter.api.Test;

import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DerivedNameProvisioningOrderTest {

    @Test
    void nameComponentsAreEvaluatedBeforeDerivedColumnsWithoutChangingWriterOrder() {
        List<ProvisioningService.ColumnPlan> plans = List.of(
                plan("full_name"), plan("email"), plan("last_name"), plan("first_name"), plan("status"));
        Map<String, MaskingRuleEntity> rules = new LinkedHashMap<>();
        rules.put("full_name", rule("full_name", "FULL_NAME"));
        rules.put("email", rule("email", "EMAIL"));
        rules.put("last_name", rule("last_name", "LAST_NAME"));
        rules.put("first_name", rule("first_name", "FIRST_NAME"));

        assertEquals(List.of(2, 3, 4, 0, 1), ProvisioningService.maskingEvaluationOrder(plans, rules));
        assertEquals(List.of("full_name", "email", "last_name", "first_name", "status"),
                plans.stream().map(ProvisioningService.ColumnPlan::targetColumn).toList());
    }

    @Test
    void derivedTemplatesRunLastAndAfterTheDerivedColumnsTheyRead() {
        List<ProvisioningService.ColumnPlan> plans = List.of(
                plan("full_address"), plan("street_line"), plan("city"), plan("display_name"), plan("first_name"), plan("id"));
        Map<String, MaskingRuleEntity> rules = new LinkedHashMap<>();
        rules.put("full_address", derived("full_address", "${street_line}, ${city}"));
        rules.put("street_line", derived("street_line", "${id} Main St"));
        rules.put("city", rule("city", "ADDRESS_US"));
        rules.put("display_name", derived("display_name", "${first_name | upper}"));
        rules.put("first_name", rule("first_name", "FIRST_NAME"));

        // first_name (0), then city (1) and the unmasked id (1), then DERIVED: street_line before full_address.
        assertEquals(List.of(4, 2, 5, 1, 0, 3), ProvisioningService.maskingEvaluationOrder(plans, rules));
    }

    @Test
    void derivedCyclesKeepColumnOrderInsteadOfLooping() {
        List<ProvisioningService.ColumnPlan> plans = List.of(plan("a"), plan("b"));
        Map<String, MaskingRuleEntity> rules = new LinkedHashMap<>();
        rules.put("a", derived("a", "${b}"));
        rules.put("b", derived("b", "${a}"));
        assertEquals(List.of(0, 1), ProvisioningService.maskingEvaluationOrder(plans, rules));
    }

    @Test
    void numbersAndDatesAreReadableByDerivedTemplates() {
        assertEquals("42", ProvisioningService.contextText(42));
        assertEquals("2024-02-29", ProvisioningService.contextText(java.sql.Date.valueOf("2024-02-29")));
        assertEquals("12.50", ProvisioningService.contextText(new java.math.BigDecimal("12.50")));
    }

    private static MaskingRuleEntity derived(String column, String template) {
        MaskingRuleEntity rule = rule(column, "DERIVED");
        rule.setParam1(template);
        return rule;
    }

    private static ProvisioningService.ColumnPlan plan(String column) {
        return new ProvisioningService.ColumnPlan(column, column, null, Types.VARCHAR, 100, 0);
    }

    private static MaskingRuleEntity rule(String column, String function) {
        MaskingRuleEntity rule = new MaskingRuleEntity();
        rule.setColumnName(column);
        rule.setFunction(function);
        return rule;
    }
}
