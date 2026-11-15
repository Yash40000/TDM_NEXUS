package io.forgetdm.guidewire;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.forgetdm.businessentity.EntityArchitectureService;
import io.forgetdm.businessentity.EntityArchitectureService.*;
import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Installs a portable, clearly fictional three-application architecture without replacing user designs. */
@Service
public class GuidewireDemoService {
    private static final List<Map<String, String>> CASES = List.of(
            Map.of("code", "DUI_RENEWAL", "label", "GA DUI policy renewal", "focus", "Policy"),
            Map.of("code", "BILLING_DELINQUENCY", "label", "Failed payment and delinquency", "focus", "Billing"),
            Map.of("code", "CLAIM_PARTIAL_CHECK", "label", "FNOL and partial claim check", "focus", "Claims"),
            Map.of("code", "KEMPER_KCC_CHECK", "label", "KCC S3 check data states", "focus", "Claims"));
    private final GuidewireDemoDatabase database;
    private final DataSourceService sources;
    private final EntityArchitectureService architectures;
    private final ObjectMapper json;
    private final AuditService audit;

    public GuidewireDemoService(GuidewireDemoDatabase database, DataSourceService sources,
                                EntityArchitectureService architectures, ObjectMapper json,
                                AuditService audit) {
        this.database = database;
        this.sources = sources;
        this.architectures = architectures;
        this.json = json;
        this.audit = audit;
    }

    public Map<String, Object> manifest() {
        String suffix = suffix();
        DataSourceEntity source = findSource("Insurance demo source" + suffix);
        DataSourceEntity target = findSource("Insurance demo QA target" + suffix);
        WorkspaceResponse workspace = findWorkspace("Insurance demo - Customer Policy Billing Claim" + suffix);
        Map<String, Long> caseEntityIds = new LinkedHashMap<>();
        for (Map<String, String> item : CASES) {
            WorkspaceResponse scoped = findWorkspace(caseArchitectureName(item.get("code"), suffix));
            if (scoped != null && scoped.publishedVersionNo() != null)
                caseEntityIds.put(item.get("code"), scoped.entityId());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("installed", database.installedVersion() >= 2 && source != null && target != null && workspace != null
                && workspace.publishedVersionNo() != null && caseEntityIds.size() == CASES.size());
        result.put("fixtureVersion", database.installedVersion());
        result.put("fixtureOnly", true);
        result.put("description", "Fictional Guidewire-style PC, BC, CC records in an isolated local H2 file. No Guidewire product or client data is connected.");
        result.put("cases", CASES);
        result.put("sourceDataSourceId", source == null ? null : source.getId());
        result.put("targetDataSourceId", target == null ? null : target.getId());
        result.put("entityId", workspace == null ? null : workspace.entityId());
        result.put("caseEntityIds", caseEntityIds);
        result.put("architectureStatus", workspace == null ? null : workspace.status());
        result.put("sourceSchemas", List.of("pc", "bc", "cc"));
        result.put("targetSchemas", List.of("qa_pc", "qa_bc", "qa_cc"));
        return result;
    }

    @Transactional
    public synchronized Map<String, Object> install() {
        var user = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!user.isAdmin() || !user.hasPermission("datascope.manage") || !user.hasPermission("datasource.manage"))
            throw ApiException.forbidden("Administrator data-source and architecture design permissions are required");
        database.install();
        String suffix = suffix();
        DataSourceEntity source = ensureSource("Insurance demo source" + suffix, "SOURCE", GuidewireDemoDatabase.READER);
        ensureSource("Insurance demo QA target" + suffix, "TARGET", "sa");
        String name = "Insurance demo - Customer Policy Billing Claim" + suffix;
        ensureArchitecture(source, name, null);
        for (Map<String, String> item : CASES)
            ensureArchitecture(source, caseArchitectureName(item.get("code"), suffix), item.get("code"));
        return manifest();
    }

    private void ensureArchitecture(DataSourceEntity source, String name, String caseCode) {
        WorkspaceResponse existing = findWorkspace(name);
        if (existing == null) {
            WorkspaceResponse draft = architectures.createDraft(workspace(source, name, caseCode));
            architectures.publish(draft.entityId(), new PublishRequest("PRIVATE"));
        } else if (existing.publishedVersionNo() == null) {
            throw ApiException.conflict("The existing insurance demo architecture '" + name
                    + "' is a draft. Review and publish it; installation preserves edits.");
        }
    }

    private static String caseArchitectureName(String code, String suffix) {
        return "Insurance demo - " + code.replace('_', ' ') + suffix;
    }

    public Map<String, Object> caseData(String code, String scope) {
        requireInstalled();
        return database.caseData(code, normalizeScope(scope));
    }

    public List<Map<String, Object>> qaCustomers(String query) {
        requireInstalled();
        return database.qaCustomers(query);
    }

    public Map<String, Object> qaCustomer(String customerId) {
        requireInstalled();
        return database.qaCustomer(customerId);
    }

    public Map<String, Object> applicationData(String code, String scope, String application) {
        Map<String, Object> all = caseData(code, scope);
        String app = application == null ? "" : application.trim().toUpperCase(java.util.Locale.ROOT);
        List<String> keys = switch (app) {
            case "POLICY" -> List.of("customer", "policy", "drivers", "vehicles", "coverages");
            case "BILLING" -> List.of("billingAccounts", "invoices", "payments");
            case "CLAIMS" -> List.of("claims", "exposures", "checks", "checkEvents", "formRequests", "escalations");
            default -> throw ApiException.bad("Application must be POLICY, BILLING or CLAIMS");
        };
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("application", app);
        response.put("caseCode", code);
        response.put("scope", all.get("scope"));
        response.put("present", all.get("present"));
        for (String key : keys) response.put(key, all.getOrDefault(key, List.of()));
        return response;
    }

    /** Exact fictional source rows for the selected demo case; never use unrelated member samples. */
    public Map<String, Object> reservationSelection(String code) {
        Map<String, Object> source = caseData(code, "SOURCE");
        if (!Boolean.TRUE.equals(source.get("present")))
            throw ApiException.conflict("The fictional source case is not available for reservation");
        Map<String, Object> policy = object(source.get("policy"));
        String policyNumber = String.valueOf(policy.get("policy_number"));
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("pc_customer", idFilter("customer_id", List.of(object(source.get("customer")))));
        filters.put("pc_policy", idFilter("policy_number", List.of(policy)));
        filters.put("pc_driver", idFilter("driver_id", rows(source.get("drivers"))));
        filters.put("pc_vehicle", idFilter("vehicle_id", rows(source.get("vehicles"))));
        filters.put("pc_coverage", idFilter("coverage_id", rows(source.get("coverages"))));
        filters.put("bc_account", idFilter("account_id", rows(source.get("billingAccounts"))));
        filters.put("bc_invoice", idFilter("invoice_id", rows(source.get("invoices"))));
        filters.put("bc_payment", idFilter("payment_id", rows(source.get("payments"))));
        filters.put("cc_claim", idFilter("claim_number", rows(source.get("claims"))));
        filters.put("cc_exposure", idFilter("exposure_id", rows(source.get("exposures"))));
        filters.put("cc_check", idFilter("check_id", rows(source.get("checks"))));
        if ("KEMPER_KCC_CHECK".equals(code)) {
            filters.put("cc_check_event", idFilter("event_id", rows(source.get("checkEvents"))));
            filters.put("cc_form_request", idFilter("request_id", rows(source.get("formRequests"))));
            filters.put("cc_financial_escalation", idFilter("job_id", rows(source.get("escalations"))));
        }
        return Map.of("caseCode", code, "sourceOnly", true,
                "businessKeys", List.of(Map.of("policy_number", policyNumber)), "memberCriteria", filters);
    }

    private static String idFilter(String column, List<Map<String, Object>> records) {
        if (records.isEmpty()) return "1=0";
        if (records.stream().anyMatch(row -> row.get(column) == null))
            throw ApiException.conflict("Fictional demo record identity is missing");
        List<String> values = records.stream().map(row -> String.valueOf(row.get(column))).distinct().toList();
        if (values.stream().anyMatch(value -> !value.matches("[A-Za-z0-9_-]{1,80}")))
            throw ApiException.conflict("Fictional demo record identity is invalid");
        return column + " IN (" + values.stream().map(value -> "'" + value + "'")
                .reduce((left, right) -> left + "," + right).orElseThrow() + ")";
    }

    public Map<String, Object> resetQa() {
        var user = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        if (!user.isAdmin() || !user.hasPermission("datascope.manage"))
            throw ApiException.forbidden("Administrator delivery permissions are required to reset demo QA data");
        requireInstalled();
        Map<String, Integer> removed = database.resetQa();
        audit.log(user.username(), "GUIDEWIRE_DEMO_QA_RESET", "fictional QA schemas; rows="
                + removed.values().stream().mapToInt(Integer::intValue).sum());
        return Map.of("scope", "QA", "sourceUnchanged", true, "removedRowsByTable", removed);
    }

    public Map<String, Object> compare(String code) {
        requireInstalled();
        Map<String, Object> source = database.caseData(code, "SOURCE");
        Map<String, Object> target = database.caseData(code, "QA");
        if (!Boolean.TRUE.equals(target.get("present")))
            return Map.of("caseCode", code, "status", "NOT_PROVISIONED", "checks", List.of(), "source", source, "qa", target);
        Map<String, Object> sourcePolicy = object(source.get("policy"));
        Map<String, Object> targetPolicy = object(target.get("policy"));
        Map<String, Object> sourceCustomer = object(source.get("customer"));
        Map<String, Object> targetCustomer = object(target.get("customer"));
        List<Map<String, Object>> checks = new ArrayList<>();
        check(checks, "Policy and customer are present", !targetPolicy.isEmpty() && !targetCustomer.isEmpty());
        check(checks, "Policy number survives delivery", Objects.equals(sourcePolicy.get("policy_number"), targetPolicy.get("policy_number")));
        check(checks, "Customer key survives delivery", Objects.equals(sourceCustomer.get("customer_id"), targetCustomer.get("customer_id")));
        check(checks, "Customer name is masked", targetCustomer.get("full_name") != null
                && !Objects.equals(sourceCustomer.get("full_name"), targetCustomer.get("full_name")));
        check(checks, "SSN is masked", targetCustomer.get("ssn") != null
                && !Objects.equals(sourceCustomer.get("ssn"), targetCustomer.get("ssn")));
        check(checks, "Birth date is masked", targetCustomer.get("date_of_birth") != null
                && !Objects.equals(sourceCustomer.get("date_of_birth"), targetCustomer.get("date_of_birth")));
        check(checks, "Street address is masked", targetCustomer.get("street_address") != null
                && !Objects.equals(sourceCustomer.get("street_address"), targetCustomer.get("street_address")));
        for (String key : List.of("drivers", "vehicles", "coverages", "billingAccounts", "invoices", "payments", "claims", "exposures", "checks", "checkEvents", "formRequests", "escalations"))
            check(checks, key + " count reconciles", rows(source.get(key)).size() == rows(target.get(key)).size());
        Object maskedName = targetCustomer.get("full_name");
        Object policyNumber = targetPolicy.get("policy_number");
        for (String key : List.of("drivers", "vehicles", "coverages", "billingAccounts", "claims"))
            for (Map<String, Object> row : rows(target.get(key)))
                check(checks, key + " belongs to the selected policy", Objects.equals(policyNumber, row.get("policy_number")));
        for (Map<String, Object> account : rows(target.get("billingAccounts")))
            check(checks, "Billing identity matches Policy", Objects.equals(maskedName, account.get("customer_name")));
        for (Map<String, Object> claim : rows(target.get("claims")))
            check(checks, "Claims identity matches Policy", Objects.equals(maskedName, claim.get("claimant_name")));
        for (Map<String, Object> driver : rows(target.get("drivers")))
            check(checks, "Driver name matches masked customer", Objects.equals(maskedName, driver.get("full_name")));
        for (Map<String, Object> sourceInvoice : rows(source.get("invoices"))) {
            Map<String, Object> targetInvoice = rows(target.get("invoices")).stream()
                    .filter(row -> Objects.equals(sourceInvoice.get("invoice_id"), row.get("invoice_id")))
                    .findFirst().orElse(Map.of());
            check(checks, "Invoice amount and status preserved", Objects.equals(sourceInvoice.get("amount"), targetInvoice.get("amount"))
                    && Objects.equals(sourceInvoice.get("status"), targetInvoice.get("status")));
        }
        if ("KEMPER_KCC_CHECK".equals(code)) verifyKemperData(checks, target);
        boolean pass = checks.stream().allMatch(item -> Boolean.TRUE.equals(item.get("passed")));
        return Map.of("caseCode", code, "status", pass ? "PASS" : "FAIL", "checks", checks,
                "source", source, "qa", target);
    }

    private DataSourceEntity ensureSource(String name, String role, String username) {
        DataSourceEntity existing = findSource(name);
        if (existing != null) {
            if (!database.jdbcUrl().equals(existing.getJdbcUrl()) || !role.equals(existing.getRole())
                    || !username.equals(existing.getUsername()))
                throw ApiException.conflict("Demo connection '" + name + "' was edited. Installation preserves it; review the connection before proceeding.");
            return existing;
        }
        DataSourceEntity source = new DataSourceEntity();
        source.setName(name); source.setKind("H2"); source.setJdbcUrl(database.jdbcUrl());
        source.setUsername(username); source.setPassword(GuidewireDemoDatabase.PASSWORD);
        source.setRole(role); source.setEnvironment("QA");
        source.setTags("fictional,insurance,guidewire-style,demo"); source.setVisibility("PRIVATE");
        return sources.create(source);
    }

    private WorkspaceRequest workspace(DataSourceEntity source, String name, String caseCode) {
        boolean kemper = "KEMPER_KCC_CHECK".equals(caseCode);
        List<String> claimTables = kemper
                ? List.of("cc_claim", "cc_exposure", "cc_check", "cc_check_event", "cc_form_request", "cc_financial_escalation")
                : List.of("cc_claim", "cc_exposure", "cc_check");
        List<ApplicationSlice> applications = List.of(
                new ApplicationSlice("policy", "PolicyCenter style", source.getId(), source.getName(), "pc",
                        List.of("pc_customer", "pc_policy", "pc_driver", "pc_vehicle", "pc_coverage")),
                new ApplicationSlice("billing", "BillingCenter style", source.getId(), source.getName(), "bc",
                        List.of("bc_account", "bc_invoice", "bc_payment")),
                new ApplicationSlice("claims", "ClaimCenter style", source.getId(), source.getName(), "cc",
                        claimTables));
        List<Relationship> relationships = new ArrayList<>(List.of(
                link("customer-policy", "policy", "pc_customer", "customer_id", "policy", "pc_policy", "customer_id"),
                link("policy-driver", "policy", "pc_policy", "policy_number", "policy", "pc_driver", "policy_number"),
                link("policy-vehicle", "policy", "pc_policy", "policy_number", "policy", "pc_vehicle", "policy_number"),
                link("policy-coverage", "policy", "pc_policy", "policy_number", "policy", "pc_coverage", "policy_number"),
                link("policy-billing", "policy", "pc_policy", "policy_number", "billing", "bc_account", "policy_number"),
                link("account-invoice", "billing", "bc_account", "account_id", "billing", "bc_invoice", "account_id"),
                link("invoice-payment", "billing", "bc_invoice", "invoice_id", "billing", "bc_payment", "invoice_id"),
                link("policy-claim", "policy", "pc_policy", "policy_number", "claims", "cc_claim", "policy_number"),
                link("claim-exposure", "claims", "cc_claim", "claim_number", "claims", "cc_exposure", "claim_number"),
                link("exposure-check", "claims", "cc_exposure", "exposure_id", "claims", "cc_check", "exposure_id")));
        if (kemper) {
            relationships.add(link("check-event", "claims", "cc_check", "check_id", "claims", "cc_check_event", "check_id"));
            relationships.add(link("check-form", "claims", "cc_check", "check_id", "claims", "cc_form_request", "check_id"));
            relationships.add(link("claim-escalation", "claims", "cc_claim", "claim_number", "claims", "cc_financial_escalation", "claim_number"));
        }
        List<FieldRule> rules = List.of(
                mask("policy", "pc_customer", "full_name", "PII_NAME", "FULL_NAME", "party.name"),
                mask("policy", "pc_customer", "date_of_birth", "PII_DOB", "DOB_AGE_BAND", "party.dob"),
                mask("policy", "pc_customer", "ssn", "PII_SSN", "SSN", "party.ssn"),
                mask("policy", "pc_customer", "street_address", "PII_ADDRESS", "ADDRESS_US", "party.address"),
                mask("policy", "pc_driver", "full_name", "PII_NAME", "FULL_NAME", "party.name"),
                mask("policy", "pc_driver", "license_number", "PII_DRIVER_LICENSE", "FORMAT_PRESERVE", "driver.license"),
                mask("billing", "bc_account", "customer_name", "PII_NAME", "FULL_NAME", "party.name"),
                mask("claims", "cc_claim", "claimant_name", "PII_NAME", "FULL_NAME", "party.name"));
        ObjectNode layout = json.createObjectNode(); layout.putObject("nodes"); layout.putObject("groups");
        List<TablePlan> tablePlans = caseCode == null ? List.of() : List.of(new TablePlan(
                "policy", "pc_policy", null,
                List.of(new io.forgetdm.businessentity.BusinessEntityFilterValidator.Criterion(
                        "demo-scenario", "scenario_code", "EQ", caseCode, null)),
                true, true, "INHERIT", null));
        RootAnchor root = caseCode == null
                ? new RootAnchor("policy", "pc_customer", "customer_id")
                : new RootAnchor("policy", "pc_policy", "policy_number");
        return new WorkspaceRequest(name,
                "Fictional, linked insurance customer → policy → billing and claim. Review the rules before any QA delivery.",
                "Insurance", root,
                applications, relationships, rules, tablePlans, layout, List.of(), "MASK",
                "Install portable Guidewire-style fictional demo");
    }

    private Relationship link(String id, String parentSlice, String parentTable, String parentColumn,
                              String childSlice, String childTable, String childColumn) {
        return new Relationship(id, parentSlice, parentTable, parentColumn, childSlice, childTable,
                childColumn, "PARENT_CHILD", "TOOL_DEFINED", "TOOL", true, true, true);
    }

    private FieldRule mask(String slice, String table, String column, String pii, String function, String domain) {
        return new FieldRule(slice + "-" + table + "-" + column, slice, table, column, null,
                null, null, pii, "APPROVED", "MASK", function, null, null,
                null, null, null, 1.0, "DEMO_CURATED", domain, null, null);
    }

    private void requireInstalled() {
        if (!Boolean.TRUE.equals(manifest().get("installed")))
            throw ApiException.conflict("Install the fictional Guidewire-style demo before reading case data");
    }
    private DataSourceEntity findSource(String name) {
        return sources.list().stream().filter(item -> name.equals(item.getName())).findFirst().orElse(null);
    }
    private WorkspaceResponse findWorkspace(String name) {
        return architectures.listArchitectures().stream().filter(item -> name.equals(item.name()))
                .findFirst().map(item -> architectures.getWorkspace(item.entityId())).orElse(null);
    }
    private String suffix() {
        var user = AccessContext.current().orElseThrow(() -> ApiException.forbidden("Authentication required"));
        return " - demo " + user.userId();
    }
    private static String normalizeScope(String value) {
        return value == null || value.isBlank() ? "SOURCE" : value.trim().toUpperCase(java.util.Locale.ROOT);
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) { return (Map<String, Object>) value; }
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object value) { return (List<Map<String, Object>>) value; }
    private static void verifyKemperData(List<Map<String, Object>> checks, Map<String, Object> target) {
        Map<String, Object> policy = object(target.get("policy"));
        check(checks, "Kemper policy, Essential program and Basic offering are present",
                "Kemper Financial Indemnity Company".equals(policy.get("insurer_name"))
                        && "Essential".equals(policy.get("program_name"))
                        && "Basic".equals(policy.get("offering_name")));
        var coverageCodes = rows(target.get("coverages")).stream()
                .map(row -> String.valueOf(row.get("coverage_code"))).collect(java.util.stream.Collectors.toSet());
        check(checks, "All nine required coverages are present", coverageCodes.containsAll(java.util.Set.of(
                "BI", "PD", "COMPREHENSIVE", "COLLISION", "CUSTOM_EQUIPMENT",
                "MEDICAL_PAYMENTS", "UMBI", "RENTAL", "UIMBI")));
        List<Map<String, Object>> vehicles = rows(target.get("vehicles"));
        check(checks, "Insured vehicle has a full-length VIN",
                !vehicles.isEmpty() && String.valueOf(vehicles.get(0).get("vin")).matches("[A-Z0-9]{17}"));
        List<Map<String, Object>> claims = rows(target.get("claims"));
        List<Map<String, Object>> exposures = rows(target.get("exposures"));
        Map<String, Object> exposure = exposures.isEmpty() ? Map.of() : exposures.get(0);
        check(checks, "Vehicle-damage exposure and reserve are present",
                !claims.isEmpty() && "VEHICLE_DAMAGE".equals(exposure.get("exposure_type"))
                        && exposure.get("reserve_amount") instanceof Number reserve && reserve.doubleValue() > 0
                        && vehicles.stream().anyMatch(vehicle -> Objects.equals(vehicle.get("vehicle_id"), exposure.get("vehicle_id"))));
        List<Map<String, Object>> issuedChecks = rows(target.get("checks"));
        Map<String, Object> partial = issuedChecks.stream().filter(row -> "PARTIAL".equals(row.get("payment_stage")))
                .findFirst().orElse(Map.of());
        Map<String, Object> automatic = issuedChecks.stream().filter(row -> "FINAL".equals(row.get("payment_stage")))
                .findFirst().orElse(Map.of());
        check(checks, "Partial check is smaller than the exposure reserve",
                partial.get("amount") instanceof Number amount && exposure.get("reserve_amount") instanceof Number reserve
                        && amount.doubleValue() > 0 && amount.doubleValue() < reserve.doubleValue());
        check(checks, "Partial check has Awaiting submission then Issued data states",
                "ISSUED".equals(partial.get("status")) && rows(target.get("checkEvents")).stream()
                        .anyMatch(row -> Objects.equals(row.get("check_id"), partial.get("check_id"))
                                && "AWAITING_SUBMISSION".equals(row.get("status")) && Integer.valueOf(1).equals(row.get("sequence_no")))
                        && rows(target.get("checkEvents")).stream()
                        .anyMatch(row -> Objects.equals(row.get("check_id"), partial.get("check_id"))
                                && "ISSUED".equals(row.get("status")) && Integer.valueOf(2).equals(row.get("sequence_no"))));
        check(checks, "Step 3 check form is requested", rows(target.get("formRequests")).stream()
                .anyMatch(row -> Objects.equals(row.get("check_id"), partial.get("check_id"))
                        && Integer.valueOf(3).equals(row.get("step_number")) && "REQUESTED".equals(row.get("status"))));
        check(checks, "Financial escalation result is completed", rows(target.get("escalations")).stream()
                .anyMatch(row -> !claims.isEmpty() && Objects.equals(row.get("claim_number"), claims.get(0).get("claim_number"))
                        && "COMPLETED".equals(row.get("status"))));
        check(checks, "Automatic final check is issued", "AUTOMATIC".equals(automatic.get("check_type"))
                && "ISSUED".equals(automatic.get("status")));
        check(checks, "Partial and final checks reconcile to the reserve",
                partial.get("amount") instanceof Number partialAmount
                        && automatic.get("amount") instanceof Number finalAmount
                        && exposure.get("reserve_amount") instanceof Number reserve
                        && java.math.BigDecimal.valueOf(partialAmount.doubleValue())
                        .add(java.math.BigDecimal.valueOf(finalAmount.doubleValue()))
                        .compareTo(java.math.BigDecimal.valueOf(reserve.doubleValue())) == 0);
        check(checks, "Check details include requested bank routing and FRN",
                "071923284".equals(partial.get("routing_number"))
                        && "70-2328/719 IL".equals(partial.get("frn"))
                        && partial.get("bank_name") != null && partial.get("bank_account_label") != null);
    }
    private static void check(List<Map<String, Object>> checks, String label, boolean passed) {
        checks.add(Map.of("label", label, "passed", passed));
    }
}
