package io.forgetdm.provision;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class SyntheticPairedForeignKeyAlignmentTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void exactOneToOneForeignKeyColumnsStayOnTheSameParentRow() throws Exception {
        SyntheticGenService generator = new SyntheticGenService(
                mock(DataSourceService.class),
                new ConnectionFactory(),
                new JdbcTemplate(new DriverManagerDataSource(
                        "jdbc:h2:mem:synthetic_paired_fk_alignment;DB_CLOSE_DELAY=-1")),
                mock(AuditService.class),
                2,
                2555);

        int rowCount = 40;
        SyntheticGenService.GenTable parent = new SyntheticGenService.GenTable("identity_parent", (long) rowCount, List.of(
                column("core_identity", "PADDED_SEQUENCE", "8", "CORE-", true, null, null, null, null),
                column("card_identity", "TEMPLATE", "CARD-${core_identity}", "", false, null, null, null, null)
        ));
        SyntheticGenService.GenTable child = new SyntheticGenService.GenTable("identity_child", (long) rowCount, List.of(
                column("child_id", "PADDED_SEQUENCE", "8", "CHILD-", true, null, null, null, null),
                column("core_identity", "SEQUENCE", "", "", false,
                        "identity_parent", "core_identity", 1, 1),
                column("card_identity", "SEQUENCE", "", "", false,
                        "identity_parent", "card_identity", 1, 1)
        ));
        SyntheticGenService.GenPlan plan = new SyntheticGenService.GenPlan(
                "paired-one-to-one", List.of(child, parent), 8128L,
                "JSON", null, null, false, false, null,
                "INSERT", "NONE", List.of(), 500, 0, false, 1000, false);

        Map<String, Object> result = generator.generate(plan);
        List<Map<String, String>> parents = rows(result, "identity_parent.json");
        List<Map<String, String>> children = rows(result, "identity_child.json");

        Set<String> parentPairs = parents.stream()
                .map(SyntheticPairedForeignKeyAlignmentTest::identityPair)
                .collect(Collectors.toSet());
        assertEquals(rowCount, parentPairs.size(), "each parent must expose one distinct aligned identity pair");
        assertEquals(rowCount, children.size());
        assertTrue(children.stream().map(SyntheticPairedForeignKeyAlignmentTest::identityPair)
                        .allMatch(parentPairs::contains),
                "each child's two FK values must come from the same parent row");

        assertUsedExactlyOnce(parents, children, "core_identity");
        assertUsedExactlyOnce(parents, children, "card_identity");
    }

    private static SyntheticGenService.GenColumn column(
            String name, String generator, String param1, String param2, boolean primaryKey,
            String fkTable, String fkColumn, Integer fkMin, Integer fkMax) {
        return new SyntheticGenService.GenColumn(name, generator, param1, param2, primaryKey,
                fkTable, fkColumn, "VARCHAR", fkMin, fkMax);
    }

    private static void assertUsedExactlyOnce(List<Map<String, String>> parents,
                                              List<Map<String, String>> children,
                                              String column) {
        Set<String> parentKeys = parents.stream().map(row -> row.get(column)).collect(Collectors.toSet());
        Map<String, Long> childUses = children.stream().map(row -> row.get(column)).collect(Collectors.groupingBy(
                Function.identity(), LinkedHashMap::new, Collectors.counting()));
        assertEquals(parentKeys, childUses.keySet(), "every parent " + column + " must be referenced");
        assertTrue(childUses.values().stream().allMatch(count -> count == 1L),
                "every parent " + column + " must be referenced exactly once: " + childUses);
    }

    private static String identityPair(Map<String, String> row) {
        return row.get("core_identity") + "|" + row.get("card_identity");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> rows(Map<String, Object> result, String fileName) throws Exception {
        List<Map<String, String>> files = (List<Map<String, String>>) result.get("files");
        String content = files.stream()
                .filter(file -> fileName.equals(file.get("name")))
                .map(file -> file.get("content"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing generated file " + fileName + ": " + files));
        return JSON.readValue(content, new TypeReference<>() {});
    }
}
