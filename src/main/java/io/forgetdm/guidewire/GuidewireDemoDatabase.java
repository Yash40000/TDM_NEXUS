package io.forgetdm.guidewire;

import io.forgetdm.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/** Fictional, isolated insurance data. The platform metadata database is never used as a demo source. */
@Component
public class GuidewireDemoDatabase {
    static final String READER = "guidewire_demo_reader";
    static final String PASSWORD = "fictional-guidewire-demo-only";
    private final Path path;
    private final String jdbcUrl;
    private final DriverManagerDataSource dataSource;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public GuidewireDemoDatabase(@Value("${TDM_NEXUS_GUIDEWIRE_DEMO_PATH:./data/guidewire-demo/insurance}") String configuredPath) {
        if (configuredPath == null || configuredPath.isBlank() || configuredPath.contains(";")
                || configuredPath.contains("\n") || configuredPath.contains("\r")) {
            throw new IllegalArgumentException("Invalid Guidewire demo database path");
        }
        this.path = Path.of(configuredPath).toAbsolutePath().normalize();
        this.jdbcUrl = "jdbc:h2:file:" + path.toString().replace('\\', '/')
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_ON_EXIT=FALSE";
        this.dataSource = new DriverManagerDataSource(jdbcUrl, "sa", PASSWORD);
        this.jdbc = new JdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    String jdbcUrl() { return jdbcUrl; }
    JdbcTemplate jdbc() { return jdbc; }
    boolean exists() { return Files.exists(Path.of(path + ".mv.db")); }
    int installedVersion() {
        if (!exists()) return 0;
        try {
            Integer version = jdbc.queryForObject("SELECT MAX(version_no) FROM guidewire_demo_installation", Integer.class);
            return version == null ? 0 : version;
        } catch (Exception ignored) {
            return 0;
        }
    }

    public synchronized void install() {
        try {
            Files.createDirectories(path.getParent());
            new ResourceDatabasePopulator(new ClassPathResource("demo/guidewire-schema.sql")).execute(dataSource);
            new ResourceDatabasePopulator(new ClassPathResource("demo/guidewire-lifecycle-schema.sql")).execute(dataSource);
            if (jdbc.queryForObject("SELECT COUNT(*) FROM guidewire_demo_installation", Integer.class) == 0) {
                transactions.executeWithoutResult(status -> {
                    jdbc.execute((Connection connection) -> {
                        ScriptUtils.executeSqlScript(connection, new ClassPathResource("demo/guidewire-seed.sql"));
                        return null;
                    });
                });
            }
            if (installedVersion() < 2) {
                transactions.executeWithoutResult(status -> {
                    jdbc.execute((Connection connection) -> {
                        ScriptUtils.executeSqlScript(connection, new ClassPathResource("demo/guidewire-kemper-v2.sql"));
                        return null;
                    });
                });
            }
        } catch (Exception error) {
            throw ApiException.conflict("Guidewire-style demo database could not be installed: " + error.getMessage());
        }
    }

    public boolean lifecycleInstalled() {
        if (!exists()) return false;
        try {
            jdbc.queryForObject("SELECT COUNT(*) FROM guidewire_lifecycle_run", Integer.class);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public synchronized Map<String, Integer> resetQa() {
        if (!exists() || jdbc.queryForObject("SELECT COUNT(*) FROM guidewire_demo_installation WHERE version_no=1", Integer.class) != 1)
            throw ApiException.conflict("The isolated fictional demo installation marker is missing");
        return transactions.execute(status -> {
            Map<String, Integer> removed = new LinkedHashMap<>();
            for (String table : List.of(
                    "qa_cc.cc_check_event", "qa_cc.cc_form_request", "qa_cc.cc_financial_escalation",
                    "qa_cc.cc_check", "qa_cc.cc_exposure", "qa_cc.cc_claim",
                    "qa_bc.bc_payment", "qa_bc.bc_invoice", "qa_bc.bc_account",
                    "qa_pc.pc_coverage", "qa_pc.pc_vehicle", "qa_pc.pc_driver",
                    "qa_pc.pc_policy", "qa_pc.pc_customer")) {
                removed.put(table, jdbc.update("DELETE FROM " + table));
            }
            return removed;
        });
    }

    public Map<String, Object> caseData(String code, String scope) {
        if (!List.of("DUI_RENEWAL", "BILLING_DELINQUENCY", "CLAIM_PARTIAL_CHECK", "KEMPER_KCC_CHECK").contains(code))
            throw ApiException.notFound("Demo case not found");
        String prefix = switch (scope) {
            case "SOURCE" -> "";
            case "QA" -> "qa_";
            default -> throw ApiException.bad("Scope must be SOURCE or QA");
        };
        String pc = prefix + "pc", bc = prefix + "bc", cc = prefix + "cc";
        List<Map<String, Object>> policies = jdbc.queryForList(
                "SELECT p.* FROM " + pc + ".pc_policy p WHERE p.scenario_code=?", code);
        if (policies.isEmpty()) return Map.of("caseCode", code, "scope", scope, "present", false);
        String policyNumber = String.valueOf(policies.get(0).get("policy_number"));
        String customerId = String.valueOf(policies.get(0).get("customer_id"));
        return linkedData(code, scope, pc, bc, cc, policyNumber, customerId);
    }

    public List<Map<String, Object>> qaCustomers(String query) {
        if (!exists()) throw ApiException.conflict("The fictional insurance demo is not installed");
        String term = query == null ? "" : query.trim();
        if (term.length() > 80) throw ApiException.bad("Search is limited to 80 characters");
        String pattern = "%" + term.toLowerCase(java.util.Locale.ROOT).replace("%", "\\%")
                .replace("_", "\\_") + "%";
        return jdbc.queryForList("""
                SELECT c.customer_id, c.full_name,
                       (SELECT COUNT(*) FROM qa_pc.pc_policy p WHERE p.customer_id=c.customer_id) AS policy_count,
                       (SELECT COUNT(*) FROM qa_bc.bc_account a JOIN qa_pc.pc_policy p
                          ON p.policy_number=a.policy_number WHERE p.customer_id=c.customer_id) AS account_count,
                       (SELECT COUNT(*) FROM qa_cc.cc_claim k JOIN qa_pc.pc_policy p
                          ON p.policy_number=k.policy_number WHERE p.customer_id=c.customer_id) AS claim_count
                  FROM qa_pc.pc_customer c
                 WHERE LOWER(c.customer_id) LIKE ? ESCAPE '\\' OR LOWER(c.full_name) LIKE ? ESCAPE '\\'
                 ORDER BY CAST(NULLIF(REGEXP_REPLACE(c.customer_id, '[^0-9]', '', 'g'), '')
                               AS DECIMAL(40,0)) DESC NULLS LAST,
                          c.customer_id DESC LIMIT 50
                """, pattern, pattern);
    }

    public Map<String, Object> qaCustomer(String customerId) {
        if (customerId == null || !customerId.matches("[A-Za-z0-9_-]{1,40}"))
            throw ApiException.bad("Choose a valid fictional QA customer ID");
        if (!exists()) throw ApiException.conflict("The fictional insurance demo is not installed");
        List<Map<String, Object>> policies = jdbc.queryForList(
                "SELECT policy_number FROM qa_pc.pc_policy WHERE customer_id=? ORDER BY policy_number LIMIT 1", customerId);
        if (policies.isEmpty()) return Map.of("customerId", customerId, "scope", "QA", "present", false);
        return linkedData(null, "QA", "qa_pc", "qa_bc", "qa_cc",
                String.valueOf(policies.get(0).get("policy_number")), customerId);
    }

    private Map<String, Object> linkedData(String code, String scope, String pc, String bc, String cc,
                                            String policyNumber, String customerId) {
        List<Map<String, Object>> policies = jdbc.queryForList(
                "SELECT * FROM " + pc + ".pc_policy WHERE policy_number=?", policyNumber);
        if (policies.isEmpty()) return Map.of("scope", scope, "present", false);
        List<Map<String, Object>> customers = jdbc.queryForList(
                "SELECT * FROM " + pc + ".pc_customer WHERE customer_id=?", customerId);
        List<Map<String, Object>> drivers = jdbc.queryForList(
                "SELECT * FROM " + pc + ".pc_driver WHERE policy_number=? ORDER BY driver_id", policyNumber);
        List<Map<String, Object>> vehicles = jdbc.queryForList(
                "SELECT * FROM " + pc + ".pc_vehicle WHERE policy_number=? ORDER BY vehicle_id", policyNumber);
        List<Map<String, Object>> coverages = jdbc.queryForList(
                "SELECT * FROM " + pc + ".pc_coverage WHERE policy_number=? ORDER BY coverage_id", policyNumber);
        List<Map<String, Object>> accounts = jdbc.queryForList(
                "SELECT * FROM " + bc + ".bc_account WHERE policy_number=?", policyNumber);
        List<Map<String, Object>> invoices = jdbc.queryForList(
                "SELECT i.* FROM " + bc + ".bc_invoice i JOIN " + bc
                        + ".bc_account a ON a.account_id=i.account_id WHERE a.policy_number=? ORDER BY i.invoice_id", policyNumber);
        List<Map<String, Object>> payments = jdbc.queryForList(
                "SELECT x.* FROM " + bc + ".bc_payment x JOIN " + bc
                        + ".bc_invoice i ON i.invoice_id=x.invoice_id JOIN " + bc
                        + ".bc_account a ON a.account_id=i.account_id WHERE a.policy_number=? ORDER BY x.payment_id", policyNumber);
        List<Map<String, Object>> claims = jdbc.queryForList(
                "SELECT * FROM " + cc + ".cc_claim WHERE policy_number=? ORDER BY claim_number", policyNumber);
        List<Map<String, Object>> exposures = jdbc.queryForList(
                "SELECT e.* FROM " + cc + ".cc_exposure e JOIN " + cc
                        + ".cc_claim c ON c.claim_number=e.claim_number WHERE c.policy_number=? ORDER BY e.exposure_id", policyNumber);
        List<Map<String, Object>> checks = jdbc.queryForList(
                "SELECT k.* FROM " + cc + ".cc_check k JOIN " + cc
                        + ".cc_exposure e ON e.exposure_id=k.exposure_id JOIN " + cc
                        + ".cc_claim c ON c.claim_number=e.claim_number WHERE c.policy_number=? ORDER BY k.check_id", policyNumber);
        List<Map<String, Object>> checkEvents = jdbc.queryForList(
                "SELECT v.* FROM " + cc + ".cc_check_event v JOIN " + cc
                        + ".cc_check k ON k.check_id=v.check_id JOIN " + cc
                        + ".cc_exposure e ON e.exposure_id=k.exposure_id JOIN " + cc
                        + ".cc_claim c ON c.claim_number=e.claim_number WHERE c.policy_number=? ORDER BY v.check_id,v.sequence_no", policyNumber);
        List<Map<String, Object>> formRequests = jdbc.queryForList(
                "SELECT f.* FROM " + cc + ".cc_form_request f JOIN " + cc
                        + ".cc_check k ON k.check_id=f.check_id JOIN " + cc
                        + ".cc_exposure e ON e.exposure_id=k.exposure_id JOIN " + cc
                        + ".cc_claim c ON c.claim_number=e.claim_number WHERE c.policy_number=? ORDER BY f.request_id", policyNumber);
        List<Map<String, Object>> escalations = jdbc.queryForList(
                "SELECT j.* FROM " + cc + ".cc_financial_escalation j JOIN " + cc
                        + ".cc_claim c ON c.claim_number=j.claim_number WHERE c.policy_number=? ORDER BY j.job_id", policyNumber);
        Map<String, Object> result = new LinkedHashMap<>(Map.ofEntries(
                Map.entry("scope", scope), Map.entry("present", true),
                Map.entry("customer", customers.isEmpty() ? Map.of() : customers.get(0)),
                Map.entry("policy", policies.get(0)), Map.entry("drivers", drivers),
                Map.entry("vehicles", vehicles), Map.entry("coverages", coverages),
                Map.entry("billingAccounts", accounts), Map.entry("invoices", invoices),
                Map.entry("payments", payments), Map.entry("claims", claims),
                Map.entry("exposures", exposures), Map.entry("checks", checks),
                Map.entry("checkEvents", checkEvents), Map.entry("formRequests", formRequests),
                Map.entry("escalations", escalations)));
        if (code != null) result.put("caseCode", code);
        return result;
    }
}
