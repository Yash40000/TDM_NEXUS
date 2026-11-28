package io.forgetdm.discovery;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.config.ForgeProps;
import io.forgetdm.core.util.PiiPatterns;
import io.forgetdm.datasource.*;
import io.forgetdm.policy.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Diagnostic inventory: real JDBC sampling and production discovery, with opaque column names.
 * Findings persistence and datasource registration are mocked; no production rules are changed.
 * The report deliberately records misses rather than asserting every ambiguous category is detectable.
 */
class DiscoveryValueOnlyInventoryTest {
    @Test void postgresInventory() throws Exception {
        String url = System.getenv("SCENARA_DISCOVERY_TEST_PG_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank());
        String user = System.getenv("SCENARA_DISCOVERY_TEST_PG_USER");
        String pass = System.getenv("SCENARA_DISCOVERY_TEST_PG_PASSWORD");
        var fixtures = new ObjectMapper().readValue(
                Files.readString(Path.of("src/test/resources/discovery/value-only-fixtures.json")),
                new TypeReference<LinkedHashMap<String,List<String>>>() {});
        Random random = new Random(319);
        fixtures.put("AADHAAR", List.of(DiscoveryGapCoverageTest.aadhaar(random),
                DiscoveryGapCoverageTest.aadhaar(random), DiscoveryGapCoverageTest.aadhaar(random)));
        fixtures.put("CA_SIN", List.of(DiscoveryGapCoverageTest.sin(random),
                DiscoveryGapCoverageTest.sin(random), DiscoveryGapCoverageTest.sin(random)));
        assertTrue(fixtures.keySet().containsAll(PiiPatterns.SUGGESTED.keySet()),
                () -> "Missing fixture: " + new TreeSet<>(PiiPatterns.SUGGESTED.keySet()).stream().filter(k -> !fixtures.containsKey(k)).toList());
        List<String> types = new ArrayList<>(fixtures.keySet());
        String schema = "disc_inventory_" + UUID.randomUUID().toString().replace("-", "");
        ConnectionFactory connections = new ConnectionFactory();
        try (Connection c = DriverManager.getConnection(url, user, pass); Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA " + schema);
            StringJoiner columns = new StringJoiner(",");
            for (int i=0;i<types.size();i++) columns.add("c" + i + " VARCHAR(500)");
            st.execute("CREATE TABLE " + schema + ".t01 (" + columns + ")");
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + schema + ".t01 VALUES ("
                    + String.join(",", Collections.nCopies(types.size(), "?")) + ")")) {
                for (int row=0;row<6;row++) {
                    for (int col=0;col<types.size();col++) {
                        var values=fixtures.get(types.get(col)); ps.setString(col+1, values.get(row%values.size()));
                    }
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            st.execute("ANALYZE " + schema + ".t01");
            DataSourceEntity ds = new DataSourceEntity();
            ds.setId(9128L); ds.setName("Fictional value-only inventory"); ds.setKind("POSTGRES");
            ds.setJdbcUrl(url); ds.setUsername(user); ds.setPassword(pass); ds.setRole("SOURCE");
            DataSourceService sources = mock(DataSourceService.class);
            when(sources.getSourceCapable(9128L)).thenReturn(ds); when(sources.get(9128L)).thenReturn(ds);
            ClassificationRepository repo = mock(ClassificationRepository.class);
            when(repo.findByDataSourceIdAndSchemaName(any(), anyString())).thenReturn(List.of());
            when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
            PiiPatternService patterns = mock(PiiPatternService.class);
            when(patterns.resolveEffective()).thenReturn(new PiiPatternService.Effective(Map.of(),Map.of(),Map.of()));
            DiscoveryService svc = new DiscoveryService(repo,sources,connections,mock(MaskingPolicyRepository.class),
                    mock(MaskingRuleRepository.class),mock(AuditService.class),new ForgeProps(),patterns);
            List<String> skipped = new ArrayList<>();
            var results = svc.scan(9128L,schema,null,null,new DiscoveryService.ScanProgress() {
                @Override public void columnSkipped(String t,String col,String reason) { skipped.add(col+": "+reason); }
            });
            assertTrue(skipped.isEmpty(), skipped.toString());
            Map<String,ClassificationEntity> found = new HashMap<>();
            results.forEach(e -> found.put(e.getColumnName(),e));
            StringBuilder report = new StringBuilder("# Discovery: value-only PostgreSQL inventory\n\n"
                    + "Production DiscoveryService and JDBC sampler; fictional VARCHAR fixtures, opaque c0... column names, no custom patterns or type filters. "
                    + "Six rows per column. Registration/persistence mocked. Disposable schema removed after scanning. "
                    + "A match means this fixture was recognized, not universal accuracy or validation of an issued identifier.\n\n"
                    + "| Intended type / control | Actual finding | Confidence | Outcome | Evidence |\n|---|---|---|---|---|\n");
            int exact=0,miss=0,other=0;
            for (int i=0;i<types.size();i++) {
                String intended=types.get(i); var hit=found.get("c"+i);
                String actual=hit==null?"NONE":hit.getPiiType();
                boolean registered=PiiPatterns.SUGGESTED.containsKey(intended);
                if(registered) { if(actual.equals(intended)) exact++; else if(hit==null) miss++; else other++; }
                report.append("| ").append(intended).append(" | ").append(actual).append(" | ")
                        .append(hit==null?"—":hit.getConfidence()).append(" | ")
                        .append(actual.equals(intended)?"EXACT":hit==null?"NOT DETECTED":"DIFFERENT TYPE")
                        .append(" | ").append(hit==null?"":hit.getEvidence().replace("|","/").replace("\n"," ")).append(" |\n");
            }
            report.append("\nRegistered types: ").append(PiiPatterns.SUGGESTED.size()).append("; exact: ").append(exact)
                    .append("; no finding: ").append(miss).append("; different type: ").append(other).append(".\n");
            Path dest=Path.of("target-data-spec/discovery-value-only-results.md");
            Files.createDirectories(dest.getParent()); Files.writeString(dest,report);
            assertEquals("EMAIL",found.get("c"+types.indexOf("EMAIL")).getPiiType());
            assertEquals("FULL_NAME",found.get("c"+types.indexOf("FULL_NAME")).getPiiType());
            System.out.println("Inventory: "+exact+" exact, "+miss+" no finding, "+other+" different type; report: "+dest);
        } finally {
            connections.destroy();
            try(Connection c=DriverManager.getConnection(url,user,pass);Statement st=c.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
