package io.forgetdm.businessentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.ConnectionFactory;
import io.forgetdm.datasource.DataSourceEntity;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BusinessEntityFilterValidatorTest {
    @Test
    void acceptsPredicateOnlySyntax() {
        assertEquals("status = 'ACTIVE' AND balance >= 100",
                BusinessEntityFilterValidator.validatePredicateText(" status = 'ACTIVE' AND balance >= 100 "));
        assertNull(BusinessEntityFilterValidator.validatePredicateText("  "));
    }

    @Test
    void rejectsStatementsCommentsAndWhereKeyword() {
        assertThrows(ApiException.class,
                () -> BusinessEntityFilterValidator.validatePredicateText("WHERE status = 'ACTIVE'"));
        assertThrows(ApiException.class,
                () -> BusinessEntityFilterValidator.validatePredicateText("status = 'ACTIVE'; DELETE FROM customers"));
        assertThrows(ApiException.class,
                () -> BusinessEntityFilterValidator.validatePredicateText("id IN (SELECT id FROM secret)"));
        assertThrows(ApiException.class,
                () -> BusinessEntityFilterValidator.validatePredicateText("status = 'ACTIVE' -- bypass"));
    }

    @Test
    void compilesStructuredCriteriaIntoExecutableFilter() throws Exception {
        String url = "jdbc:h2:mem:be_filter_" + System.nanoTime()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE";
        try (var connection = DriverManager.getConnection(url)) {
            connection.createStatement().execute("create table public.customer (age integer, display_name varchar(100))");
        }
        DataSourceEntity source = new DataSourceEntity();
        source.setName("filter-source");
        source.setJdbcUrl(url);
        source.setUsername("");
        source.setPassword("");
        BusinessEntityFilterValidator validator =
                new BusinessEntityFilterValidator(new ObjectMapper(), new ConnectionFactory());

        BusinessEntityFilterValidator.ValidationResult result = validator.validate(source, "public", "customer",
                "age < 100", "[{\"id\":\"age\",\"column\":\"age\",\"operator\":\"GTE\",\"value\":\"21\"},"
                        + "{\"id\":\"name\",\"column\":\"display_name\",\"operator\":\"EQ\",\"value\":\"O'Reilly\"}]");

        assertEquals(2, result.criterionCount());
        assertTrue(result.compiledFilterExpr().contains("age < 100"));
        assertTrue(result.compiledFilterExpr().contains("21"));
        assertTrue(result.compiledFilterExpr().contains("O''Reilly"));
        assertThrows(ApiException.class, () -> validator.validate(source, "public", "customer", null,
                "[{\"id\":\"age\",\"column\":\"age\",\"operator\":\"LIKE\",\"value\":\"2%\"}]"));
    }
}
