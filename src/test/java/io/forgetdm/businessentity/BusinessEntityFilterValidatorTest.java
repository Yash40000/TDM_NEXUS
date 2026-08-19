package io.forgetdm.businessentity;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
}
