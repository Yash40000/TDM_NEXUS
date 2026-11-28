package io.forgetdm.discovery;

import io.forgetdm.audit.AuditService;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.util.PiiPatterns;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.policy.MaskingPolicyEntity;
import io.forgetdm.policy.MaskingPolicyRepository;
import io.forgetdm.policy.MaskingRuleEntity;
import io.forgetdm.policy.MaskingRuleRepository;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * End-to-end discovery scans over a disposable schema: random non-null sampling, columns that cannot be
 * sampled, views, foreign-key inheritance, free text and policy generation. Always runs on in-memory H2.
 * Also runs on PostgreSQL when SCENARA_DISCOVERY_TEST_PG_URL is set (for example
 * jdbc:postgresql://localhost:5432/scratch?user=postgres); the schema it creates is dropped afterwards.
 */
class DiscoveryScanGapIntegrationTest {
    private static final long SOURCE_ID = 9127L;

    @Test void h2() throws Exception {
        String url = "jdbc:h2:mem:discgap_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        runAgainst("H2", url, "sa", "");
    }

    @Test void postgresWhenConfigured() throws Exception {
        String url = System.getenv("SCENARA_DISCOVERY_TEST_PG_URL");
        if (url == null || url.isBlank()) {
            System.out.println("SKIP postgres: SCENARA_DISCOVERY_TEST_PG_URL not set");
            return;
        }
        runAgainst("POSTGRES", url, System.getenv("SCENARA_DISCOVERY_TEST_PG_USER"),
                System.getenv("SCENARA_DISCOVERY_TEST_PG_PASSWORD"));
    }

    private void runAgainst(String kind, String url, String user, String password) throws Exception {
        String schema = "disc_gap_" + Long.toString(System.nanoTime(), 36);
        boolean pg = "POSTGRES".equals(kind);
        try (Connection c = user == null ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password);
             Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA " + schema);
            st.execute("CREATE TABLE " + schema + ".customers (id BIGINT PRIMARY KEY, cust_nm VARCHAR(80), ssn VARCHAR(11) UNIQUE,"
                    + " contact_value VARCHAR(120), notes VARCHAR(400), cust_code VARCHAR(10), photo BYTEA)");
            st.execute("CREATE TABLE " + schema + ".loans (id BIGINT PRIMARY KEY, borrower_key VARCHAR(11) REFERENCES "
                    + schema + ".customers(ssn), amount NUMERIC(10,2))");
            st.execute("CREATE VIEW " + schema + ".v_contacts AS SELECT cust_nm AS who, contact_value AS reach FROM " + schema + ".customers");
            st.execute("CREATE VIEW " + schema + ".v_bad AS SELECT CAST(cust_code AS INT) AS code_number FROM " + schema + ".customers");
            String[] given = {"James", "Priya", "Maria", "Ahmed", "Olivia", "Wei", "Rahul", "Emma"};
            String[] family = {"Smith", "Sharma", "Garcia", "Khan", "Brown", "Zhang", "Patel", "Wilson"};
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + schema
                    + ".customers (id, cust_nm, ssn, contact_value, notes, cust_code) VALUES (?,?,?,?,?,?)")) {
                for (int i = 1; i <= 1000; i++) {
                    ps.setLong(1, i);
                    ps.setString(2, given[i % 8] + " " + family[(i / 8) % 8]);
                    ps.setString(3, String.format("%03d-%02d-%04d", 100 + i % 500, 10 + i % 80, 1000 + i));
                    // The first 150 rows predate the email field: placeholders a first-rows sample would see.
                    ps.setString(4, i <= 150 ? "PENDING" : "user" + i + "@example.com");
                    ps.setString(5, i % 10 == 0 ? "Called from (513) 555-01" + String.format("%02d", i % 100) + " about account" : "No issues reported on this visit");
                    ps.setString(6, "ABC");
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            if (pg) {
                st.execute("ANALYZE " + schema + ".customers");
                // The large-table form (TABLESAMPLE BERNOULLI) must be valid SQL on the engine.
                io.forgetdm.datasource.SqlDialect d = io.forgetdm.datasource.SqlDialect.POSTGRES;
                String sql = DiscoverySampler.randomSql(d, DiscoverySampler.quoteIdent(d, "contact_value"),
                        DiscoverySampler.qualified(d, schema, "customers"), 50, 100_000);
                assertTrue(sql.contains("TABLESAMPLE BERNOULLI"), sql);
                try (java.sql.ResultSet rs = st.executeQuery(sql)) { while (rs.next()) { /* syntax check */ } }
                assertEquals(1000L, DiscoverySampler.estimateRows(c, d, schema, "customers"));
            }
        }

        DataSourceEntity source = new DataSourceEntity();
        source.setId(SOURCE_ID);
        source.setName("discovery gap " + kind);
        source.setKind(kind);
        source.setJdbcUrl(url);
        source.setUsername(user);
        source.setPassword(password);
        source.setRole("SOURCE");
        DataSourceService sources = mock(DataSourceService.class);
        when(sources.getSourceCapable(SOURCE_ID)).thenReturn(source);
        when(sources.get(SOURCE_ID)).thenReturn(source);
        ClassificationRepository repo = mock(ClassificationRepository.class);
        when(repo.findByDataSourceIdAndSchemaName(any(), anyString())).thenReturn(List.of());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        AuditService audit = mock(AuditService.class);
        PiiPatternService patterns = mock(PiiPatternService.class);
        when(patterns.resolveEffective()).thenReturn(new PiiPatternService.Effective(Map.of(), Map.of(), Map.of()));
        MaskingPolicyRepository policies = mock(MaskingPolicyRepository.class);
        when(policies.save(any())).thenAnswer(inv -> inv.getArgument(0));
        MaskingRuleRepository rules = mock(MaskingRuleRepository.class);
        List<MaskingRuleEntity> savedRules = new ArrayList<>();
        when(rules.save(any())).thenAnswer(inv -> { savedRules.add(inv.getArgument(0)); return inv.getArgument(0); });
        ConnectionFactory connections = new ConnectionFactory();
        try {
            DiscoveryService discovery = new DiscoveryService(repo, sources, connections, policies, rules, audit,
                    new ForgeProps(), patterns);

            // ---- tables only (default) ----
            List<String> skipped = new ArrayList<>();
            DiscoveryService.ScanProgress progress = new DiscoveryService.ScanProgress() {
                @Override public void columnSkipped(String table, String column, String reason) { skipped.add(table + "." + column + ": " + reason); }
            };
            Map<String, ClassificationEntity> found = byColumn(discovery.scan(SOURCE_ID, schema, null, null, progress));
            assertEquals("FULL_NAME", found.get("customers.cust_nm").getPiiType(), kind);
            assertEquals("SSN", found.get("customers.ssn").getPiiType(), kind);
            ClassificationEntity contact = found.get("customers.contact_value");
            assertNotNull(contact, kind + ": random non-null sampling reaches past the placeholder rows " + found.keySet());
            assertEquals("EMAIL", contact.getPiiType(), kind);
            assertTrue(contact.getEvidence().contains("random sample"), kind + ": " + contact.getEvidence());
            ClassificationEntity notes = found.get("customers.notes");
            assertNotNull(notes, kind + " free text " + found.keySet());
            assertEquals(PiiPatterns.FREE_TEXT_PII, notes.getPiiType());
            assertEquals("PARTIAL_MASK", notes.getSuggestedFunction());
            assertEquals("CHARACTER_MAP", notes.getSuggestedParam2());
            ClassificationEntity inherited = found.get("loans.borrower_key");
            assertNotNull(inherited, kind + ": FK partner of an SSN column inherits the finding " + found.keySet());
            assertEquals("SSN", inherited.getPiiType());
            assertEquals(found.get("customers.ssn").getSuggestedFunction(), inherited.getSuggestedFunction());
            assertEquals(found.get("customers.ssn").getSuggestedParam1(), inherited.getSuggestedParam1());
            assertTrue(inherited.getEvidence().contains("inherited via foreign key") && inherited.getEvidence().contains("customers.ssn"),
                    inherited.getEvidence());
            assertTrue(skipped.stream().anyMatch(s -> s.startsWith("customers.photo: binary")), kind + " " + skipped);
            assertTrue(found.keySet().stream().noneMatch(k -> k.startsWith("v_")), "views are opt-in");
            assertTrue(found.values().stream().allMatch(ClassificationEntity::isBaseTable));

            // ---- with views ----
            skipped.clear();
            Map<String, ClassificationEntity> withViews = byColumn(discovery.scan(SOURCE_ID, schema, null, null,
                    new DiscoveryService.ScanOptions(true), progress));
            ClassificationEntity who = withViews.get("v_contacts.who");
            assertNotNull(who, kind + " view columns are scanned " + withViews.keySet());
            assertEquals("VIEW", who.getObjectType());
            assertEquals("FULL_NAME", who.getPiiType(), "value evidence on a view with an unhelpful column name");
            assertTrue(who.getEvidence().contains("mask the base table"), who.getEvidence());
            assertTrue(skipped.stream().anyMatch(s -> s.startsWith("v_bad.code_number: ")), kind + " unreadable view column is reported " + skipped);

            // ---- policy generation never writes rules for views ----
            List<ClassificationEntity> approved = new ArrayList<>(withViews.values());
            approved.forEach(e -> e.setStatus("APPROVED"));
            when(repo.findByDataSourceIdAndSchemaName(SOURCE_ID, schema)).thenReturn(approved);
            MaskingPolicyEntity policy = discovery.generatePolicy(SOURCE_ID, schema, "gap-policy-" + kind.toLowerCase(Locale.ROOT));
            assertNotNull(policy);
            assertFalse(savedRules.isEmpty());
            assertTrue(savedRules.stream().noneMatch(r -> r.getTableName().startsWith("v_")), kind);
            assertTrue(savedRules.stream().anyMatch(r -> r.getTableName().equals("loans") && r.getColumnName().equals("borrower_key")),
                    "the inherited key has the same mask as its parent, so the RI check keeps both");
            verify(audit).log(eq("system"), eq("POLICY_VIEW_RULE_SKIPPED"), anyString());

            // ---- sample reveal is audited ----
            when(repo.findById(77L)).thenReturn(Optional.of(contact));
            contact.setDataSourceId(SOURCE_ID);
            Map<String, Object> revealed = discovery.revealSample(77L);
            assertNotNull(revealed.get("sampleValue"));
            assertTrue(String.valueOf(revealed.get("sampleValue")).contains("***"), "stored samples stay redacted");
            verify(audit).log(anyString(), eq("DISCOVERY_SAMPLE_REVEALED"), anyString());
            Map<String, Object> live = discovery.revealColumnSample(SOURCE_ID, schema, "customers", "cust_nm");
            assertTrue(String.valueOf(live.get("sampleValue")).contains("***"));
            assertTrue(discovery.tableColumns(SOURCE_ID, schema, "customers").stream().noneMatch(r -> r.containsKey("sampleValue")),
                    "column review rows carry no sample");
        } finally {
            connections.destroy();
            if (pg) try (Connection c = user == null ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password); Statement st = c.createStatement()) {
                st.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private static Map<String, ClassificationEntity> byColumn(List<ClassificationEntity> rows) {
        Map<String, ClassificationEntity> out = new TreeMap<>();
        for (ClassificationEntity e : rows) out.put(e.getTableName() + "." + e.getColumnName(), e);
        return out;
    }
}
