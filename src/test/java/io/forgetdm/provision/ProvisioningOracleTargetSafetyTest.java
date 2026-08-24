package io.forgetdm.provision;

import io.forgetdm.common.ApiException;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProvisioningOracleTargetSafetyTest {

    @Test
    void blocksAutoCreateWhenOracleMetadataIsEmptyForAnotherSchema() throws Exception {
        Connection target = connection("Oracle", "BE_CARDS", "BE_CARDS");

        ApiException error = assertThrows(ApiException.class, () ->
                ProvisioningService.assertOracleTargetAutoCreateAllowed(
                        target, "FTDM_BANK_CARDS_TGT", "CARD_CUSTOMERS"));

        assertTrue(error.getMessage().startsWith("[PRIVILEGE]"), error.getMessage());
        assertTrue(error.getMessage().contains("FTDM_BANK_CARDS_TGT.CARD_CUSTOMERS"), error.getMessage());
        assertTrue(error.getMessage().contains("authenticated as schema owner FTDM_BANK_CARDS_TGT"), error.getMessage());
        assertTrue(error.getMessage().contains("per-table SELECT, INSERT, and DELETE"), error.getMessage());
    }

    @Test
    void preservesSameOwnerOracleAutoCreate() throws Exception {
        Connection target = connection("Oracle", "FTDM_BANK_CARDS_TGT", "FTDM_BANK_CARDS_TGT");

        assertDoesNotThrow(() -> ProvisioningService.assertOracleTargetAutoCreateAllowed(
                target, "ftdm_bank_cards_tgt", "CARD_CUSTOMERS"));
    }

    @Test
    void leavesNonOracleAutoCreateBehaviorUnchanged() throws Exception {
        Connection target = connection("PostgreSQL", "forge_target", "public");

        assertDoesNotThrow(() -> ProvisioningService.assertOracleTargetAutoCreateAllowed(
                target, "another_schema", "customers"));
    }

    private static Connection connection(String product, String user, String schema) throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn(product);
        when(metadata.getUserName()).thenReturn(user);
        when(connection.getSchema()).thenReturn(schema);
        return connection;
    }
}
